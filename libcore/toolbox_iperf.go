package libcore

import (
	"bytes"
	"context"
	"crypto/rand"
	"encoding/binary"
	"encoding/json"
	"errors"
	"io"
	"net"
	"runtime/debug"
	"slices"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"
)

const (
	iperfDefaultPort      = 5201
	iperfCookieSize       = 37
	iperfTCPBlockSize     = 128 * 1024
	iperfUDPBlockSize     = 1460
	iperfUDPConnectMsg    = 0x36373839
	iperfUDPConnectReply  = 0x39383736
	iperfUDPLegacyReply   = 987654321
	iperfSampleInterval   = 250 * time.Millisecond
	iperfMaxDurationSec   = 3600
	iperfMaxStreams       = 16

	iperfStateTestStart       int8 = 1
	iperfStateTestRunning     int8 = 2
	iperfStateTestEnd         int8 = 4
	iperfStateParamExchange   int8 = 9
	iperfStateCreateStreams   int8 = 10
	iperfStateExchangeResults int8 = 13
	iperfStateDisplayResults  int8 = 14
	iperfStateDone            int8 = 16
	iperfStateAccessDenied    int8 = -1
	iperfStateServerError     int8 = -2

	iperfPhaseConnecting = "connecting"
	iperfPhaseRunning    = "running"
	iperfPhaseDone       = "done"

	iperfErrBusy        = "busy"
	iperfErrRefused     = "refused"
	iperfErrTimeout     = "timeout"
	iperfErrUnreachable = "unreachable"
	iperfErrProtocol    = "protocol"
	iperfErrCancelled   = "cancelled"
	iperfErrPortInUse   = "port-in-use"
)

type IperfClientParams struct {
	Host      string  `json:"host"`
	Port      int     `json:"port"`
	Protocol  string  `json:"protocol"`
	Direction string  `json:"direction"`
	Parallel  int     `json:"parallel"`
	Duration  int     `json:"duration"`
	Bandwidth float64 `json:"bandwidth"` // Mbps for UDP; 0 = unlimited / default 100Mbps
}

type IperfServerParams struct {
	Port int `json:"port"`
}

type IperfServerInfo struct {
	Port    int    `json:"port"`
	Running bool   `json:"running"`
	UDP     bool   `json:"udp"`
	Error   string `json:"error"`
}

type IperfInterval struct {
	Sec         int     `json:"sec"`
	Speed       float64 `json:"speed"` // Mbps
	Bytes       int64   `json:"bytes"`
	JitterMs    float64 `json:"jitter"`
	LostPackets int64   `json:"lost-packets"`
	Packets     int64   `json:"packets"`
}

type IperfState struct {
	Role          string          `json:"role"` // client / server
	Phase         string          `json:"phase"`
	Peer          string          `json:"peer"`
	Protocol      string          `json:"protocol"`
	Direction     string          `json:"direction"`
	Parallel      int             `json:"parallel"`
	Duration      float64         `json:"duration"`
	Elapsed       float64         `json:"elapsed"`
	Speed         float64         `json:"speed"`    // live Mbps
	AvgSpeed      float64         `json:"avgSpeed"` // average Mbps
	UploadSpeed   float64         `json:"uploadSpeed"`
	DownloadSpeed float64         `json:"downloadSpeed"`
	Bytes         int64           `json:"bytes"`
	UploadBytes   int64           `json:"uploadBytes"`
	DownloadBytes int64           `json:"downloadBytes"`
	JitterMs      float64         `json:"jitter"`
	LostPackets   int64           `json:"lost-packets"`
	Packets       int64           `json:"packets"`
	Samples       []float64       `json:"samples,omitempty"`
	Intervals     []IperfInterval `json:"intervals,omitempty"`
	Error         string          `json:"error"`
}

type iperfWireParams struct {
	TCP           bool    `json:"tcp,omitempty"`
	UDP           bool    `json:"udp,omitempty"`
	Omit          float64 `json:"omit"`
	Time          float64 `json:"time"`
	Parallel      int     `json:"parallel"`
	Reverse       bool    `json:"reverse,omitempty"`
	Bidirectional bool    `json:"bidirectional,omitempty"`
	Len           float64 `json:"len,omitempty"`
	Bandwidth     float64 `json:"bandwidth,omitempty"`
	UDPCounters64 int     `json:"udp_counters_64bit,omitempty"`
	ClientVersion string  `json:"client_version,omitempty"`
}

type iperfWireStreamResult struct {
	ID             int     `json:"id"`
	Bytes          float64 `json:"bytes"`
	Retransmits    int64   `json:"retransmits"`
	Jitter         float64 `json:"jitter"` // seconds in official iperf3 JSON
	Errors         int64   `json:"errors"`
	OmittedErrors  int64   `json:"omitted_errors"`
	Packets        int64   `json:"packets"`
	OmittedPackets int64   `json:"omitted_packets"`
	StartTime      float64 `json:"start_time"`
	EndTime        float64 `json:"end_time"`
}

type iperfWireResults struct {
	CPUUtilTotal         float64                 `json:"cpu_util_total"`
	SenderHasRetransmits int                     `json:"sender_has_retransmits"`
	Streams              []iperfWireStreamResult `json:"streams"`
}

var (
	iperfClientLock   sync.Mutex
	iperfClientCancel context.CancelFunc

	iperfServerLock    sync.Mutex
	iperfServerCurrent *iperfServer
	iperfServerLast    atomic.Pointer[IperfState]
)

func iperfNewCookie() []byte {
	const alphabet = "abcdefghijklmnopqrstuvwxyz234567"
	cookie := make([]byte, iperfCookieSize)
	rnd := make([]byte, iperfCookieSize-1)
	_, _ = rand.Read(rnd)
	for i, b := range rnd {
		cookie[i] = alphabet[int(b)%len(alphabet)]
	}
	return cookie
}

func iperfWriteState(w io.Writer, st int8) error {
	_, err := w.Write([]byte{byte(st)})
	return err
}

func iperfReadState(r io.Reader) (int8, error) {
	var b [1]byte
	if _, err := io.ReadFull(r, b[:]); err != nil {
		return 0, err
	}
	return int8(b[0]), nil
}

func iperfWriteJSON(w io.Writer, v any) error {
	data, err := json.Marshal(v)
	if err != nil {
		return err
	}
	buf := make([]byte, 4+len(data))
	binary.BigEndian.PutUint32(buf[:4], uint32(len(data)))
	copy(buf[4:], data)
	_, err = w.Write(buf)
	return err
}

func iperfReadJSON(r io.Reader, v any) error {
	var hdr [4]byte
	if _, err := io.ReadFull(r, hdr[:]); err != nil {
		return err
	}
	sz := binary.BigEndian.Uint32(hdr[:])
	if sz == 0 || sz > 2<<20 {
		return errors.New(iperfErrProtocol)
	}
	data := make([]byte, sz)
	if _, err := io.ReadFull(r, data); err != nil {
		return err
	}
	return json.Unmarshal(data, v)
}

func iperfStreamID(idx int) int {
	if idx == 0 {
		return 1
	}
	return idx + 2
}

func iperfClassifyNetErr(err error) string {
	if err == nil {
		return ""
	}
	if errors.Is(err, context.Canceled) {
		return iperfErrCancelled
	}
	var netErr net.Error
	if errors.Is(err, context.DeadlineExceeded) || (errors.As(err, &netErr) && netErr.Timeout()) {
		return iperfErrTimeout
	}
	switch localPingErrno(err) {
	case syscall.ECONNREFUSED, 10061:
		return iperfErrRefused
	case syscall.EHOSTUNREACH, syscall.ENETUNREACH, 10051, 10065:
		return iperfErrUnreachable
	}
	if strings.Contains(err.Error(), iperfErrBusy) {
		return iperfErrBusy
	}
	return iperfErrUnreachable
}

type iperfUDPTracker struct {
	mu      sync.Mutex
	bytes   int64
	packets int64
	lost    int64
	transit int64
	seen    bool
	jitter  float64
}

func (u *iperfUDPTracker) observe(pkt []byte, nowNano int64, counter64 bool) {
	u.mu.Lock()
	defer u.mu.Unlock()
	u.bytes += int64(len(pkt))
	if len(pkt) < 12 {
		return
	}
	sentNano := int64(binary.BigEndian.Uint32(pkt[0:4]))*1e9 + int64(binary.BigEndian.Uint32(pkt[4:8]))*1e3
	var seq int64
	if counter64 && len(pkt) >= 16 {
		seq = int64(binary.BigEndian.Uint64(pkt[8:16]))
	} else {
		seq = int64(binary.BigEndian.Uint32(pkt[8:12]))
	}
	if seq >= u.packets+1 {
		if seq > u.packets+1 {
			u.lost += seq - 1 - u.packets
		}
		u.packets = seq
	} else if u.lost > 0 {
		u.lost--
	}
	transit := nowNano - sentNano
	if !u.seen {
		u.transit = transit
		u.seen = true
	}
	delta := float64(transit-u.transit) / 1e9
	if delta < 0 {
		delta = -delta
	}
	u.transit = transit
	u.jitter += (delta - u.jitter) / 16.0
}

func iperfRunUDPStreamSend(ctx context.Context, conn net.Conn, blkSize int, bps float64, counter64 bool, bytesCtr, extraCtr, pktCtr *atomic.Int64) {
	if blkSize < 16 {
		blkSize = iperfUDPBlockSize
	}
	pkt := make([]byte, blkSize)
	_, _ = rand.Read(pkt[16:])
	var seq uint64
	var interval time.Duration
	if bps > 0 {
		interval = time.Duration(float64(blkSize*8) / bps * float64(time.Second))
	}
	nextSend := time.Now()
	for ctx.Err() == nil {
		if interval > 0 {
			if wait := time.Until(nextSend); wait > 200*time.Microsecond {
				timer := time.NewTimer(wait)
				select {
				case <-ctx.Done():
					timer.Stop()
					return
				case <-timer.C:
				}
			}
			nextSend = nextSend.Add(interval)
		}
		seq++
		now := time.Now()
		binary.BigEndian.PutUint32(pkt[0:4], uint32(now.Unix()))
		binary.BigEndian.PutUint32(pkt[4:8], uint32(now.Nanosecond()/1000))
		if counter64 {
			binary.BigEndian.PutUint64(pkt[8:16], seq)
		} else {
			binary.BigEndian.PutUint32(pkt[8:12], uint32(seq))
		}
		n, err := conn.Write(pkt)
		if err != nil {
			if ctx.Err() != nil {
				return
			}
			time.Sleep(5 * time.Millisecond)
			continue
		}
		if bytesCtr != nil {
			bytesCtr.Add(int64(n))
		}
		if extraCtr != nil {
			extraCtr.Add(int64(n))
		}
		if pktCtr != nil {
			pktCtr.Store(int64(seq))
		}
	}
}

func runIperfClient(ctx context.Context, params IperfClientParams, notify func(IperfState)) IperfState {
	host := strings.Trim(strings.TrimSpace(params.Host), "[]")
	port := params.Port
	if port <= 0 || port > 65535 {
		port = iperfDefaultPort
	}
	proto := strings.ToLower(strings.TrimSpace(params.Protocol))
	if proto != "udp" {
		proto = "tcp"
	}
	dir := strings.ToLower(strings.TrimSpace(params.Direction))
	switch dir {
	case "download", "bidirectional":
	case "bidir":
		dir = "bidirectional"
	default:
		dir = "upload"
	}
	isBidir := dir == "bidirectional"
	streamTotal := parallel
	if isBidir {
		streamTotal = parallel * 2
	}
	parallel := min(max(params.Parallel, 1), iperfMaxStreams)
	if params.Parallel <= 0 {
		parallel = 4
	}
	durSec := min(max(params.Duration, 1), iperfMaxDurationSec)
	if params.Duration <= 0 {
		durSec = 10
	}
	bps := params.Bandwidth * 1e6
	if proto == "udp" && bps <= 0 {
		bps = 100e6
	}

	state := IperfState{
		Role:      "client",
		Phase:     iperfPhaseConnecting,
		Peer:      net.JoinHostPort(host, strconv.Itoa(port)),
		Protocol:  proto,
		Direction: dir,
		Parallel:  parallel,
		Duration:  float64(durSec),
	}
	emit := func() {
		if notify != nil {
			cp := state
			cp.Samples = slices.Clone(state.Samples)
			cp.Intervals = slices.Clone(state.Intervals)
			notify(cp)
		}
	}
	emit()

	if host == "" {
		state.Phase = iperfPhaseDone
		state.Error = iperfErrUnreachable
		emit()
		return state
	}

	addr := net.JoinHostPort(host, strconv.Itoa(port))
	dialer := newProtectedDirectDialer(5 * time.Second)
	ctrl, err := dialer.DialContext(ctx, "tcp", addr)
	if err != nil {
		state.Phase = iperfPhaseDone
		state.Error = iperfClassifyNetErr(err)
		emit()
		return state
	}
	defer ctrl.Close()

	ctrlDone := make(chan struct{})
	defer close(ctrlDone)
	go func() {
		select {
		case <-ctx.Done():
			_ = ctrl.SetDeadline(time.Now())
		case <-ctrlDone:
		}
	}()

	cookie := iperfNewCookie()
	_ = ctrl.SetDeadline(time.Now().Add(8 * time.Second))
	if _, err := ctrl.Write(cookie); err != nil {
		state.Phase = iperfPhaseDone
		state.Error = iperfClassifyNetErr(err)
		emit()
		return state
	}

	st, err := iperfReadState(ctrl)
	if err != nil {
		state.Phase = iperfPhaseDone
		state.Error = iperfClassifyNetErr(err)
		emit()
		return state
	}
	if st == iperfStateAccessDenied {
		state.Phase = iperfPhaseDone
		state.Error = iperfErrBusy
		emit()
		return state
	}
	if st != iperfStateParamExchange {
		state.Phase = iperfPhaseDone
		state.Error = iperfErrProtocol
		emit()
		return state
	}

	wireParams := iperfWireParams{
		TCP:           proto == "tcp",
		UDP:           proto == "udp",
		Time:          float64(durSec),
		Parallel:      parallel,
		Reverse:       dir == "download",
		Bidirectional: isBidir,
		UDPCounters64: 1,
		ClientVersion: "3.16",
	}
	if proto == "tcp" {
		wireParams.Len = iperfTCPBlockSize
	} else {
		wireParams.Len = iperfUDPBlockSize
		wireParams.Bandwidth = bps
	}
	if err := iperfWriteJSON(ctrl, wireParams); err != nil {
		state.Phase = iperfPhaseDone
		state.Error = iperfClassifyNetErr(err)
		emit()
		return state
	}

	st, err = iperfReadState(ctrl)
	if err != nil {
		state.Phase = iperfPhaseDone
		state.Error = iperfClassifyNetErr(err)
		emit()
		return state
	}
	if st == iperfStateAccessDenied {
		state.Phase = iperfPhaseDone
		state.Error = iperfErrBusy
		emit()
		return state
	}
	if st != iperfStateCreateStreams {
		state.Phase = iperfPhaseDone
		state.Error = iperfErrProtocol
		emit()
		return state
	}

	dataConns := make([]net.Conn, 0, streamTotal)
	closeData := func() {
		for _, c := range dataConns {
			_ = c.Close()
		}
	}
	defer closeData()

	for range streamTotal {
		if proto == "tcp" {
			dc, dErr := dialer.DialContext(ctx, "tcp", addr)
			if dErr != nil {
				state.Phase = iperfPhaseDone
				state.Error = iperfClassifyNetErr(dErr)
				emit()
				return state
			}
			_ = dc.SetDeadline(time.Now().Add(5 * time.Second))
			if _, wErr := dc.Write(cookie); wErr != nil {
				_ = dc.Close()
				state.Phase = iperfPhaseDone
				state.Error = iperfClassifyNetErr(wErr)
				emit()
				return state
			}
			_ = dc.SetDeadline(time.Time{})
			dataConns = append(dataConns, dc)
		} else {
			dc, dErr := dialer.DialContext(ctx, "udp", addr)
			if dErr != nil {
				state.Phase = iperfPhaseDone
				state.Error = iperfClassifyNetErr(dErr)
				emit()
				return state
			}
			var pingMsg [4]byte
			binary.BigEndian.PutUint32(pingMsg[:], iperfUDPConnectMsg)
			_ = dc.SetDeadline(time.Now().Add(3 * time.Second))
			if _, wErr := dc.Write(pingMsg[:]); wErr != nil {
				_ = dc.Close()
				state.Phase = iperfPhaseDone
				state.Error = "udp"
				emit()
				return state
			}
			var ack [4]byte
			if _, rErr := io.ReadFull(dc, ack[:]); rErr != nil {
				_ = dc.Close()
				state.Phase = iperfPhaseDone
				state.Error = "udp"
				emit()
				return state
			}
			_ = dc.SetDeadline(time.Time{})
			dataConns = append(dataConns, dc)
		}
	}

	// Read TEST_START and TEST_RUNNING
	for {
		st, err = iperfReadState(ctrl)
		if err != nil {
			state.Phase = iperfPhaseDone
			state.Error = iperfClassifyNetErr(err)
			emit()
			return state
		}
		if st == iperfStateTestRunning {
			break
		}
		if st == iperfStateAccessDenied || st == iperfStateServerError {
			state.Phase = iperfPhaseDone
			state.Error = iperfErrProtocol
			emit()
			return state
		}
	}

	_ = ctrl.SetDeadline(time.Time{})
	testDur := time.Duration(durSec) * time.Second
	runCtx, cancelRun := context.WithTimeout(ctx, testDur)
	defer cancelRun()

	var totalBytes atomic.Int64
	var uploadBytes atomic.Int64
	var downloadBytes atomic.Int64
	var sentPkts atomic.Int64
	trackers := make([]*iperfUDPTracker, streamTotal)
	for i := range trackers {
		trackers[i] = &iperfUDPTracker{}
	}

	var wg sync.WaitGroup
	perStreamBps := bps / float64(parallel)
	for idx, conn := range dataConns {
		wg.Add(1)
		isRecvStream := dir == "download" || (isBidir && idx >= parallel)
		go func(i int, c net.Conn, recv bool) {
			defer wg.Done()
			if proto == "tcp" {
				if recv {
					buf := make([]byte, iperfTCPBlockSize)
					for runCtx.Err() == nil {
						_ = c.SetReadDeadline(time.Now().Add(500 * time.Millisecond))
						n, rErr := c.Read(buf)
						if n > 0 {
							totalBytes.Add(int64(n))
							downloadBytes.Add(int64(n))
						}
						if rErr != nil && !osIsTimeout(rErr) {
							break
						}
					}
				} else {
					blk := make([]byte, iperfTCPBlockSize)
					_, _ = rand.Read(blk[:1024])
					for runCtx.Err() == nil {
						_ = c.SetWriteDeadline(time.Now().Add(500 * time.Millisecond))
						n, wErr := c.Write(blk)
						if n > 0 {
							totalBytes.Add(int64(n))
							uploadBytes.Add(int64(n))
						}
						if wErr != nil && !osIsTimeout(wErr) {
							break
						}
					}
				}
			} else {
				if recv {
					buf := make([]byte, 4096)
					for runCtx.Err() == nil {
						_ = c.SetReadDeadline(time.Now().Add(500 * time.Millisecond))
						n, rErr := c.Read(buf)
						if n > 0 {
							totalBytes.Add(int64(n))
							downloadBytes.Add(int64(n))
							trackers[i].observe(buf[:n], time.Now().UnixNano(), true)
						}
						if rErr != nil && !osIsTimeout(rErr) {
							break
						}
					}
				} else {
					iperfRunUDPStreamSend(runCtx, c, iperfUDPBlockSize, perStreamBps, true, &totalBytes, &uploadBytes, &sentPkts)
				}
			}
		}(idx, conn, isRecvStream)
	}

	state.Phase = iperfPhaseRunning
	start := time.Now()
	emit()

	ticker := time.NewTicker(iperfSampleInterval)
	defer ticker.Stop()
	var prevTickBytes int64
	var prevSecBytes int64
	lastTickTime := start
	lastSec := 0

loop:
	for {
		select {
		case <-runCtx.Done():
			break loop
		case <-ticker.C:
			now := time.Now()
			curBytes := totalBytes.Load()
			dt := now.Sub(lastTickTime).Seconds()
			instMbps := 0.0
			if dt > 0 {
				instMbps = float64(curBytes-prevTickBytes) * 8.0 / dt / 1e6
			}
			prevTickBytes = curBytes
			lastTickTime = now

			elapsed := now.Sub(start).Seconds()
			curUp := uploadBytes.Load()
			curDown := downloadBytes.Load()
			if !isBidir {
				if dir == "download" {
					curDown = curBytes
				} else {
					curUp = curBytes
				}
			}
			state.Elapsed = min(elapsed, float64(durSec))
			state.Bytes = curBytes
			state.UploadBytes = curUp
			state.DownloadBytes = curDown
			state.Speed = instMbps
			if elapsed > 0 {
				state.AvgSpeed = float64(curBytes) * 8.0 / elapsed / 1e6
				state.UploadSpeed = float64(curUp) * 8.0 / elapsed / 1e6
				state.DownloadSpeed = float64(curDown) * 8.0 / elapsed / 1e6
			}
			state.Samples = append(state.Samples, instMbps)
			if len(state.Samples) > 40 {
				state.Samples = state.Samples[len(state.Samples)-40:]
			}

			secNow := int(elapsed)
			if secNow > lastSec && secNow <= durSec {
				secBytes := curBytes - prevSecBytes
				prevSecBytes = curBytes
				lastSec = secNow
				state.Intervals = append(state.Intervals, IperfInterval{
					Sec:   secNow,
					Speed: float64(secBytes) * 8.0 / 1e6,
					Bytes: secBytes,
				})
			}
			emit()
		}
	}

	cancelRun()
	closeData()
	wg.Wait()

	elapsedTotal := max(0.05, time.Since(start).Seconds())
	curBytes := totalBytes.Load()

	// Exchange TEST_END & results with server cleanly if not cancelled
	if ctx.Err() == nil {
		_ = ctrl.SetDeadline(time.Now().Add(4 * time.Second))
		_ = iperfWriteState(ctrl, iperfStateTestEnd)
		for range 4 {
			st, err = iperfReadState(ctrl)
			if err != nil {
				break
			}
			if st == iperfStateExchangeResults {
				res := iperfWireResults{
					Streams: make([]iperfWireStreamResult, parallel),
				}
				perStream := float64(curBytes) / float64(parallel)
				for i := range parallel {
					res.Streams[i] = iperfWireStreamResult{
						ID:        iperfStreamID(i),
						Bytes:     perStream,
						Packets:   sentPkts.Load() / int64(parallel),
						StartTime: 0,
						EndTime:   elapsedTotal,
					}
				}
				_ = iperfWriteJSON(ctrl, res)
				var peerRes iperfWireResults
				if iperfReadJSON(ctrl, &peerRes) == nil && len(peerRes.Streams) > 0 {
					var lostSum, pktSum int64
					var jitSum float64
					for _, ps := range peerRes.Streams {
						lostSum += ps.Errors
						pktSum += ps.Packets
						jitSum += ps.Jitter * 1000.0 // s -> ms
					}
					if dir == "upload" && proto == "udp" && pktSum > 0 {
						state.LostPackets = lostSum
						state.Packets = pktSum
						state.JitterMs = jitSum / float64(len(peerRes.Streams))
					}
				}
			} else if st == iperfStateDisplayResults {
				_ = iperfWriteState(ctrl, iperfStateDone)
				break
			} else if st == iperfStateDone {
				break
			}
		}
	}

	if proto == "udp" && dir == "download" {
		var lostSum, pktSum int64
		var jitSum float64
		for _, tr := range trackers {
			tr.mu.Lock()
			lostSum += tr.lost
			pktSum += tr.packets
			jitSum += tr.jitter * 1000.0
			tr.mu.Unlock()
		}
		state.LostPackets = lostSum
		state.Packets = pktSum
		if len(trackers) > 0 {
			state.JitterMs = jitSum / float64(len(trackers))
		}
	}

	if ctx.Err() != nil {
		state.Error = iperfErrCancelled
	}
	state.Phase = iperfPhaseDone
	state.Elapsed = elapsedTotal
	state.Bytes = curBytes
	finalUp := uploadBytes.Load()
	finalDown := downloadBytes.Load()
	if !isBidir {
		if dir == "download" {
			finalDown = curBytes
		} else {
			finalUp = curBytes
		}
	}
	state.UploadBytes = finalUp
	state.DownloadBytes = finalDown
	state.Speed = 0
	state.AvgSpeed = float64(curBytes) * 8.0 / elapsedTotal / 1e6
	state.UploadSpeed = float64(finalUp) * 8.0 / elapsedTotal / 1e6
	state.DownloadSpeed = float64(finalDown) * 8.0 / elapsedTotal / 1e6
	emit()
	return state
}

func osIsTimeout(err error) bool {
	var netErr net.Error
	return errors.As(err, &netErr) && netErr.Timeout()
}

// StartIperfClient connects to an iPerf3 server via protected direct socket and streams live state.
func StartIperfClient(paramsJson string, cb ToolboxCallback) string {
	var params IperfClientParams
	_ = json.Unmarshal([]byte(paramsJson), &params)
	ctx, cancel := context.WithCancel(context.Background())

	iperfClientLock.Lock()
	if iperfClientCancel != nil {
		iperfClientCancel()
	}
	iperfClientCancel = cancel
	iperfClientLock.Unlock()
	defer func() {
		iperfClientLock.Lock()
		iperfClientCancel = nil
		iperfClientLock.Unlock()
		cancel()
		debug.FreeOSMemory()
	}()

	state := runIperfClient(ctx, params, func(s IperfState) {
		toolboxEmit(cb, s)
	})
	data, _ := json.Marshal(state)
	return string(data)
}

// CancelIperfClient stops any running iPerf3 client test.
func CancelIperfClient() bool {
	iperfClientLock.Lock()
	defer iperfClientLock.Unlock()
	if iperfClientCancel != nil {
		iperfClientCancel()
		iperfClientCancel = nil
	}
	return true
}

// --- Server implementation ---

type iperfServer struct {
	listener net.Listener
	udp      *net.UDPConn
	port     int
	ctx      context.Context
	cancel   context.CancelFunc
	notify   func(IperfState)
	busy     atomic.Bool
	mu       sync.Mutex
	waiting  chan net.Conn
	udpMu    sync.Mutex
	udpPeers map[string]*iperfUDPPeer
}

type iperfUDPPeer struct {
	addr    *net.UDPAddr
	tracker *iperfUDPTracker
}

func startIperfServerInstance(port int, notify func(IperfState)) (*iperfServer, error) {
	addr := net.JoinHostPort("", strconv.Itoa(port))
	ln, err := toolboxNewProtectedListenConfig().Listen(context.Background(), "tcp", addr)
	if err != nil {
		return nil, err
	}
	actualPort := ln.Addr().(*net.TCPAddr).Port
	ctx, cancel := context.WithCancel(context.Background())
	srv := &iperfServer{
		listener: ln,
		port:     actualPort,
		ctx:      ctx,
		cancel:   cancel,
		notify:   notify,
		udpPeers: map[string]*iperfUDPPeer{},
	}
	if pc, uErr := toolboxNewProtectedListenConfig().ListenPacket(ctx, "udp", net.JoinHostPort("", strconv.Itoa(actualPort))); uErr == nil {
		if uc, ok := pc.(*net.UDPConn); ok {
			srv.udp = uc
			go srv.udpLoop()
		} else {
			_ = pc.Close()
		}
	}
	go srv.acceptLoop()
	return srv, nil
}

func (s *iperfServer) close() {
	s.cancel()
	_ = s.listener.Close()
	if s.udp != nil {
		_ = s.udp.Close()
	}
}

func (s *iperfServer) acceptLoop() {
	for {
		conn, err := s.listener.Accept()
		if err != nil {
			return
		}
		var cookie [iperfCookieSize]byte
		_ = conn.SetReadDeadline(time.Now().Add(5 * time.Second))
		if _, err := io.ReadFull(conn, cookie[:]); err != nil {
			_ = conn.Close()
			continue
		}
		_ = conn.SetReadDeadline(time.Time{})

		// Check if an active test is waiting for its data streams
		s.mu.Lock()
		waitCh := s.waiting
		s.mu.Unlock()
		if waitCh != nil {
			select {
			case waitCh <- conn:
				continue
			default:
			}
		}

		if !s.busy.CompareAndSwap(false, true) {
			_ = iperfWriteState(conn, iperfStateAccessDenied)
			_ = conn.Close()
			continue
		}
		go s.serveControl(conn, cookie[:])
	}
}

func (s *iperfServer) udpLoop() {
	buf := make([]byte, 8192)
	for s.ctx.Err() == nil {
		n, remote, err := s.udp.ReadFromUDP(buf)
		if err != nil {
			return
		}
		if n == 4 {
			magic := binary.BigEndian.Uint32(buf[:4])
			if magic == iperfUDPConnectMsg {
				var reply [4]byte
				binary.BigEndian.PutUint32(reply[:], iperfUDPConnectReply)
				_, _ = s.udp.WriteToUDP(reply[:], remote)
				s.udpMu.Lock()
				s.udpPeers[remote.String()] = &iperfUDPPeer{addr: remote, tracker: &iperfUDPTracker{}}
				s.udpMu.Unlock()
				continue
			}
		}
		s.udpMu.Lock()
		peer := s.udpPeers[remote.String()]
		s.udpMu.Unlock()
		if peer != nil {
			peer.tracker.observe(buf[:n], time.Now().UnixNano(), true)
		}
	}
}

func (s *iperfServer) serveControl(ctrl net.Conn, cookie []byte) {
	defer func() {
		_ = ctrl.Close()
		s.mu.Lock()
		s.waiting = nil
		s.mu.Unlock()
		s.udpMu.Lock()
		s.udpPeers = map[string]*iperfUDPPeer{}
		s.udpMu.Unlock()
		s.busy.Store(false)
		debug.FreeOSMemory()
	}()

	if err := iperfWriteState(ctrl, iperfStateParamExchange); err != nil {
		return
	}
	var wp iperfWireParams
	if err := iperfReadJSON(ctrl, &wp); err != nil {
		return
	}
	proto := "tcp"
	if wp.UDP {
		proto = "udp"
	}
	dir := "upload"
	if wp.Bidirectional {
		dir = "bidirectional"
	} else if wp.Reverse {
		dir = "download"
	}
	parallel := min(max(wp.Parallel, 1), iperfMaxStreams)
	expectedStreams := parallel
	if wp.Bidirectional {
		expectedStreams = parallel * 2
	}
	durSec := int(wp.Time)
	if durSec <= 0 {
		durSec = 10
	}

	waitCh := make(chan net.Conn, expectedStreams)
	s.mu.Lock()
	s.waiting = waitCh
	s.mu.Unlock()

	if err := iperfWriteState(ctrl, iperfStateCreateStreams); err != nil {
		return
	}

	var dataConns []net.Conn
	if proto == "tcp" {
		deadline := time.After(8 * time.Second)
		for len(dataConns) < expectedStreams {
			select {
			case <-s.ctx.Done():
				return
			case <-deadline:
				for _, c := range dataConns {
					_ = c.Close()
				}
				return
			case dc := <-waitCh:
				dataConns = append(dataConns, dc)
			}
		}
	} else {
		// Wait briefly for UDP peer(s) to send connect packet
		deadline := time.Now().Add(4 * time.Second)
		for time.Now().Before(deadline) {
			s.udpMu.Lock()
			cnt := len(s.udpPeers)
			s.udpMu.Unlock()
			if cnt >= expectedStreams || cnt >= 1 && time.Since(deadline.Add(-4*time.Second)) > 300*time.Millisecond {
				break
			}
			time.Sleep(30 * time.Millisecond)
		}
	}
	s.mu.Lock()
	s.waiting = nil
	s.mu.Unlock()

	if err := iperfWriteState(ctrl, iperfStateTestStart); err != nil {
		return
	}
	if err := iperfWriteState(ctrl, iperfStateTestRunning); err != nil {
		return
	}

	peerAddr, _, _ := net.SplitHostPort(ctrl.RemoteAddr().String())
	state := IperfState{
		Role:      "server",
		Phase:     iperfPhaseRunning,
		Peer:      peerAddr,
		Protocol:  proto,
		Direction: dir,
		Parallel:  parallel,
		Duration:  float64(durSec),
	}
	emit := func() {
		cp := state
		cp.Samples = slices.Clone(state.Samples)
		cp.Intervals = slices.Clone(state.Intervals)
		iperfServerLast.Store(&cp)
		if s.notify != nil {
			s.notify(cp)
		}
	}
	emit()

	sessCtx, cancelSess := context.WithCancel(s.ctx)
	defer cancelSess()

	var tcpBytes atomic.Int64
	var udpBytesSent atomic.Int64
	var udpPktsSent atomic.Int64

	// Watch control channel for TEST_END from client
	testEnded := make(chan struct{})
	go func() {
		defer close(testEnded)
		for {
			st, err := iperfReadState(ctrl)
			if err != nil || st == iperfStateTestEnd || st == iperfStateDone {
				cancelSess()
				return
			}
		}
	}()

	var wg sync.WaitGroup
	if proto == "tcp" {
		for idx, c := range dataConns {
			wg.Add(1)
			sendMode := wp.Reverse || (wp.Bidirectional && idx >= parallel)
			go func(conn net.Conn, shouldSend bool) {
				defer wg.Done()
				defer conn.Close()
				if shouldSend {
					blk := make([]byte, iperfTCPBlockSize)
					for sessCtx.Err() == nil {
						_ = conn.SetWriteDeadline(time.Now().Add(400 * time.Millisecond))
						n, wErr := conn.Write(blk)
						if n > 0 {
							tcpBytes.Add(int64(n))
						}
						if wErr != nil && !osIsTimeout(wErr) {
							return
						}
					}
				} else {
					buf := make([]byte, iperfTCPBlockSize)
					for sessCtx.Err() == nil {
						_ = conn.SetReadDeadline(time.Now().Add(400 * time.Millisecond))
						n, rErr := conn.Read(buf)
						if n > 0 {
							tcpBytes.Add(int64(n))
						}
						if rErr != nil && !osIsTimeout(rErr) {
							return
						}
					}
				}
			}(c, sendMode)
		}
	} else if (wp.Reverse || wp.Bidirectional) && s.udp != nil {
		s.udpMu.Lock()
		peers := make([]*iperfUDPPeer, 0, len(s.udpPeers))
		for _, p := range s.udpPeers {
			peers = append(peers, p)
		}
		s.udpMu.Unlock()
		perBps := wp.Bandwidth
		if len(peers) > 1 {
			perBps /= float64(len(peers))
		}
		for _, p := range peers {
			wg.Add(1)
			go func(peerAddr *net.UDPAddr) {
				defer wg.Done()
				pkt := make([]byte, iperfUDPBlockSize)
				var seq uint64
				var interval time.Duration
				if perBps > 0 {
					interval = time.Duration(float64(iperfUDPBlockSize*8) / perBps * float64(time.Second))
				}
				nextSend := time.Now()
				for sessCtx.Err() == nil {
					if interval > 0 {
						if wait := time.Until(nextSend); wait > 200*time.Microsecond {
							time.Sleep(wait)
						}
						nextSend = nextSend.Add(interval)
					}
					seq++
					now := time.Now()
					binary.BigEndian.PutUint32(pkt[0:4], uint32(now.Unix()))
					binary.BigEndian.PutUint32(pkt[4:8], uint32(now.Nanosecond()/1000))
					binary.BigEndian.PutUint64(pkt[8:16], seq)
					n, err := s.udp.WriteToUDP(pkt, peerAddr)
					if err != nil {
						return
					}
					udpBytesSent.Add(int64(n))
					udpPktsSent.Store(int64(seq))
				}
			}(p.addr)
		}
	}

	readTotalBytes := func() (int64, int64, int64, float64) {
		if proto == "tcp" {
			return tcpBytes.Load(), 0, 0, 0
		}
		if wp.Reverse {
			return udpBytesSent.Load(), 0, udpPktsSent.Load(), 0
		}
		s.udpMu.Lock()
		defer s.udpMu.Unlock()
		var b, lost, pkts int64
		var jit float64
		for _, p := range s.udpPeers {
			p.tracker.mu.Lock()
			b += p.tracker.bytes
			lost += p.tracker.lost
			pkts += p.tracker.packets
			jit += p.tracker.jitter * 1000.0
			p.tracker.mu.Unlock()
		}
		if len(s.udpPeers) > 0 {
			jit /= float64(len(s.udpPeers))
		}
		return b, lost, pkts, jit
	}

	start := time.Now()
	ticker := time.NewTicker(iperfSampleInterval)
	defer ticker.Stop()
	var prevBytes int64
	lastTime := start

srvLoop:
	for {
		select {
		case <-testEnded:
			break srvLoop
		case <-s.ctx.Done():
			break srvLoop
		case <-ticker.C:
			now := time.Now()
			curB, lost, pkts, jit := readTotalBytes()
			dt := now.Sub(lastTime).Seconds()
			instMbps := 0.0
			if dt > 0 {
				instMbps = float64(curB-prevBytes) * 8.0 / dt / 1e6
			}
			prevBytes = curB
			lastTime = now
			elapsed := now.Sub(start).Seconds()
			state.Elapsed = elapsed
			state.Bytes = curB
			state.Speed = instMbps
			state.LostPackets = lost
			state.Packets = pkts
			state.JitterMs = jit
			if elapsed > 0 {
				state.AvgSpeed = float64(curB) * 8.0 / elapsed / 1e6
			}
			state.Samples = append(state.Samples, instMbps)
			if len(state.Samples) > 40 {
				state.Samples = state.Samples[len(state.Samples)-40:]
			}
			emit()
		}
	}

	cancelSess()
	wg.Wait()

	finalB, finalLost, finalPkts, finalJit := readTotalBytes()
	elapsedTotal := max(0.05, time.Since(start).Seconds())

	if s.ctx.Err() == nil {
		_ = ctrl.SetDeadline(time.Now().Add(3 * time.Second))
		_ = iperfWriteState(ctrl, iperfStateExchangeResults)
		var clientRes iperfWireResults
		_ = iperfReadJSON(ctrl, &clientRes)

		srvRes := iperfWireResults{
			Streams: []iperfWireStreamResult{{
				ID:          1,
				Bytes:       float64(finalB),
				Retransmits: -1,
				Jitter:      finalJit / 1000.0,
				Errors:      finalLost,
				Packets:     finalPkts,
				EndTime:     elapsedTotal,
			}},
		}
		_ = iperfWriteJSON(ctrl, srvRes)
		_ = iperfWriteState(ctrl, iperfStateDisplayResults)
		_, _ = iperfReadState(ctrl)
		_ = iperfWriteState(ctrl, iperfStateDone)
	}

	state.Phase = iperfPhaseDone
	state.Elapsed = elapsedTotal
	state.Bytes = finalB
	state.Speed = 0
	state.AvgSpeed = float64(finalB) * 8.0 / elapsedTotal / 1e6
	state.LostPackets = finalLost
	state.Packets = finalPkts
	state.JitterMs = finalJit
	emit()
}

// StartIperfServer starts an iPerf3-compatible server on the specified port (0 = ephemeral).
func StartIperfServer(paramsJson string, cb ToolboxCallback) string {
	var params IperfServerParams
	_ = json.Unmarshal([]byte(paramsJson), &params)
	port := params.Port
	if port < 0 || port > 65535 {
		port = iperfDefaultPort
	}

	iperfServerLock.Lock()
	defer iperfServerLock.Unlock()
	if iperfServerCurrent != nil {
		iperfServerCurrent.close()
		iperfServerCurrent = nil
	}
	iperfServerLast.Store(nil)

	srv, err := startIperfServerInstance(port, func(s IperfState) {
		toolboxEmit(cb, s)
	})
	info := IperfServerInfo{Port: port}
	if err != nil {
		if strings.Contains(strings.ToLower(err.Error()), "address already in use") || bytes.Contains([]byte(err.Error()), []byte("in use")) {
			info.Error = iperfErrPortInUse
		} else {
			info.Error = err.Error()
		}
	} else {
		iperfServerCurrent = srv
		info.Port = srv.port
		info.Running = true
		info.UDP = srv.udp != nil
	}
	data, _ := json.Marshal(info)
	return string(data)
}

// StopIperfServer stops any running local iPerf3 server.
func StopIperfServer() bool {
	iperfServerLock.Lock()
	defer iperfServerLock.Unlock()
	if iperfServerCurrent != nil {
		iperfServerCurrent.close()
		iperfServerCurrent = nil
	}
	debug.FreeOSMemory()
	return true
}

// GetIperfServerStateJSON returns the latest server session state JSON.
func GetIperfServerStateJSON() string {
	st := iperfServerLast.Load()
	if st == nil {
		return "{}"
	}
	data, _ := json.Marshal(st)
	return string(data)
}
