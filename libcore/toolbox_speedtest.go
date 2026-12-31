package libcore

import (
	"cmp"
	"context"
	"crypto/rand"
	"crypto/tls"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"math"
	"mime"
	"net"
	"net/http"
	"net/http/httptrace"
	"net/netip"
	"net/url"
	"runtime/debug"
	"slices"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/sagernet/quic-go"
	"github.com/sagernet/quic-go/http3"
	"github.com/sagernet/sing-box/adapter"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
)

const (
	tbSpeedPhaseConnecting = "connecting"
	tbSpeedPhaseLatency    = "latency"
	tbSpeedPhaseDownload   = "download"
	tbSpeedPhaseUpload     = "upload"
	tbSpeedPhaseDone       = "done"

	tbSpeedProtoH1 = "h1"
	tbSpeedProtoH2 = "h2"
	tbSpeedProtoH3 = "h3"

	tbSpeedErrorUnavailable = "unavailable"
	tbSpeedErrorBlocked     = "blocked"
	tbSpeedErrorRateLimited = "ratelimited"
	tbSpeedErrorTimeout     = "timeout"
	tbSpeedErrorCancelled   = "cancelled"
	tbSpeedErrorNoMainland  = "no-mainland-server"
	tbSpeedErrorRoute       = "route-lost"
	tbSpeedUploadIncomplete = "upload-incomplete"

	tbSpeedMainlandCountry = "CN"
	tbSpeedAutoCountry     = "auto"
	tbSpeedNearbyLimitKm   = 500

	tbSpeedDownloadBytes = 25_000_000
	tbSpeedUploadBytes   = 10_000_000
	tbUploadInitialBytes = 64_000
	tbUploadMinimumBytes = 16_000
	tbSpeedLatencyCount  = 20
	tbSpeedSampleTick    = 100 * time.Millisecond
	tbSpeedPushTick      = 200 * time.Millisecond
	tbSpeedLoadedTick    = 400 * time.Millisecond
	tbSpeedLiveWindow    = 3 * time.Second
	tbSpeedRampUp        = 0.3
)

var (
	tbCfDownloadSizes = []int{25_000_000, 5_000_000, 2_000_000, 1_000_000}

	tbSpeedBufPool = sync.Pool{
		New: func() any {
			buf := make([]byte, 128*1024)
			return &buf
		},
	}

	tbSpeedUploadOnce  sync.Once
	tbSpeedUploadChunk []byte

	tbSpeedLock         sync.Mutex
	tbSpeedCancel       context.CancelFunc
	tbSpeedSerial       uint64
	tbSpeedActiveSerial atomic.Uint64
	tbSpeedState        atomic.Pointer[ToolboxSpeedTestState]
)

func getTbSpeedUploadChunk() []byte {
	tbSpeedUploadOnce.Do(func() {
		tbSpeedUploadChunk = make([]byte, 64*1024)
		_, _ = rand.Read(tbSpeedUploadChunk)
	})
	return tbSpeedUploadChunk
}

type toolboxSpeedtestNetServer struct {
	Host        string          `json:"host"`
	Name        string          `json:"name"`
	Cc          string          `json:"cc"`
	Sponsor     string          `json:"sponsor"`
	Latency     float64         `json:"latency"`
	Distance    *float64        `json:"distance,omitempty"`
	Latitude    json.RawMessage `json:"lat,omitempty"`
	Longitude   json.RawMessage `json:"lon,omitempty"`
	Ready       *bool           `json:"ready,omitempty"`
	sameCarrier bool
}

type ToolboxSpeedTestParams struct {
	Provider      string              `json:"provider"`
	Direct        *bool               `json:"direct,omitempty"`
	Streams       int                 `json:"streams"`
	Duration      int                 `json:"duration"`
	Protocol      string              `json:"protocol"`
	UseSystemDns  bool                `json:"use-system-dns"`
	ServerCountry string              `json:"server-country,omitempty"`
	ServerCity    string              `json:"server-city,omitempty"`
	RequestID     string              `json:"request-id,omitempty"`
	Server        *ToolboxSpeedServer `json:"server,omitempty"`
}

type ToolboxSpeedServer struct {
	Host     string   `json:"host"`
	Name     string   `json:"name,omitempty"`
	Cc       string   `json:"cc,omitempty"`
	Country  string   `json:"country"`
	City     string   `json:"city"`
	Colo     string   `json:"colo"`
	Sponsor  string   `json:"sponsor"`
	Distance *float64 `json:"distance,omitempty"`
}

type ToolboxSpeedTestState struct {
	Serial          uint64              `json:"serial,omitempty"`
	RequestID       string              `json:"request-id,omitempty"`
	Phase           string              `json:"phase"`
	Progress        float64             `json:"progress"`
	Provider        string              `json:"provider"`
	Protocol        string              `json:"protocol"`
	Fallback        bool                `json:"fallback"`
	Streams         int                 `json:"streams"`
	Duration        int                 `json:"duration"`
	Direct          bool                `json:"direct"`
	Outbound        string              `json:"outbound"`
	ExitIP          string              `json:"exit-ip"`
	Server          *ToolboxSpeedServer `json:"server,omitempty"`
	Speed           float64             `json:"speed"`
	Latency         float64             `json:"latency"`
	Jitter          float64             `json:"jitter"`
	Download        float64             `json:"download"`
	Upload          float64             `json:"upload"`
	DownloadPeak    float64             `json:"download-peak,omitempty"`
	UploadPeak      float64             `json:"upload-peak,omitempty"`
	DownloadLatency float64             `json:"download-latency"`
	UploadLatency   float64             `json:"upload-latency"`
	Rpm             int                 `json:"rpm"`
	Bytes           int64               `json:"bytes"`
	Samples         []float64           `json:"samples,omitempty"`
	DownloadSamples []float64           `json:"download-samples,omitempty"`
	UploadSamples   []float64           `json:"upload-samples,omitempty"`
	Error           string              `json:"error"`
}

type tbSpeedTarget struct {
	latencyURL          string
	downloadURL         string
	downloadFallbackURL string
	uploadURL           string
	server              *ToolboxSpeedServer
	exitIP              string
}

type tbSpeedSample struct {
	at    time.Duration
	bytes int64
}

type tbSpeedUploadReader struct {
	payload   []byte
	offset    int
	remaining int64
	exhausted atomic.Bool
	total     *atomic.Int64
}

func (r *tbSpeedUploadReader) Read(p []byte) (int, error) {
	if r.remaining <= 0 {
		return 0, io.EOF
	}
	toRead := len(p)
	if toRead > 32*1024 {
		toRead = 32 * 1024
	}
	if int64(toRead) > r.remaining {
		toRead = int(r.remaining)
	}
	n := 0
	for n < toRead {
		chunk := copy(p[n:toRead], r.payload[r.offset:])
		r.offset += chunk
		if r.offset >= len(r.payload) {
			r.offset = 0
		}
		n += chunk
	}
	r.remaining -= int64(n)
	if r.remaining == 0 {
		r.exhausted.Store(true)
	}
	if r.total != nil {
		r.total.Add(int64(n))
	}
	return n, nil
}

func (r *tbSpeedUploadReader) Close() error {
	return nil
}

type toolboxSpeedTester struct {
	params        ToolboxSpeedTestParams
	direct        bool
	box           *BoxInstance
	client        *http.Client
	latency       *http.Client
	probe         *http.Client
	load          []*http.Client
	closers       []func()
	mu            sync.Mutex
	state         ToolboxSpeedTestState
	bytes         atomic.Int64
	notify        func(ToolboxSpeedTestState)
	serial        uint64
	publishGlobal bool
	baseURL       string // optional loopback override for unit tests
	cfDownBaseURL string // optional Cloudflare base URL override for unit tests
}

func normalizeToolboxSpeedParams(params ToolboxSpeedTestParams) ToolboxSpeedTestParams {
	switch strings.ToLower(strings.TrimSpace(params.Provider)) {
	case "apple", "speedtest":
		params.Provider = strings.ToLower(strings.TrimSpace(params.Provider))
	default:
		params.Provider = "cloudflare"
	}
	if params.Streams <= 0 {
		params.Streams = 8
	}
	params.Streams = min(max(params.Streams, 1), 16)
	if params.Duration <= 0 {
		params.Duration = 10
	}
	params.Duration = min(max(params.Duration, 3), 30)
	switch strings.ToLower(strings.TrimSpace(params.Protocol)) {
	case tbSpeedProtoH2, "http/2", "h2c":
		params.Protocol = tbSpeedProtoH2
	case tbSpeedProtoH3, "quic", "http/3":
		params.Protocol = tbSpeedProtoH3
	default:
		params.Protocol = tbSpeedProtoH1
	}
	return params
}

func parseAppleEndpoint(host string) (string, string) {
	label, _, _ := strings.Cut(host, "-")
	if len(label) < 5 {
		return "", ""
	}
	for _, r := range label[:5] {
		if r < 'a' || r > 'z' {
			return "", ""
		}
	}
	return strings.ToUpper(label[:2]), strings.ToUpper(label[2:5])
}

func parseServerTiming(header string) float64 {
	rem := header
	for len(rem) > 0 {
		var part string
		part, rem, _ = strings.Cut(rem, ";")
		key, value, ok := strings.Cut(strings.TrimSpace(part), "=")
		if ok && key == "dur" {
			if dur, err := strconv.ParseFloat(value, 64); err == nil {
				return dur
			}
		}
	}
	return 0
}

func resolveBoxOutboundDisplay(direct bool, box *BoxInstance) string {
	if direct {
		return "DIRECT"
	}
	if box == nil || box.Box == nil {
		return "PROXY"
	}
	outboundMgr := box.Outbound()
	if box.selector != nil {
		if resolved := strings.TrimSpace(resolveRealTag(outboundMgr, box.selector, N.NetworkTCP)); resolved != "" {
			return resolved
		}
	}
	if ob := outboundMgr.Default(); ob != nil {
		if resolved := strings.TrimSpace(resolveRealTag(outboundMgr, ob, N.NetworkTCP)); resolved != "" {
			return resolved
		}
		return ob.Tag()
	}
	return "PROXY"
}

func newToolboxSpeedTester(params ToolboxSpeedTestParams, direct bool, box *BoxInstance) *toolboxSpeedTester {
	params = normalizeToolboxSpeedParams(params)
	if params.Direct != nil {
		direct = *params.Direct
	}
	if direct && strings.EqualFold(params.ServerCountry, tbSpeedMainlandCountry) {
		params.ServerCountry = tbSpeedMainlandCountry
		params.Provider = "speedtest"
	} else if direct && strings.EqualFold(params.ServerCountry, tbSpeedAutoCountry) {
		params.ServerCountry = tbSpeedAutoCountry
	} else {
		params.ServerCountry = ""
	}
	outboundName := resolveBoxOutboundDisplay(direct, box)
	t := &toolboxSpeedTester{
		params: params,
		direct: direct,
		box:    box,
		state: ToolboxSpeedTestState{
			Phase:           tbSpeedPhaseConnecting,
			RequestID:       params.RequestID,
			Provider:        params.Provider,
			Protocol:        params.Protocol,
			Streams:         params.Streams,
			Duration:        params.Duration,
			Direct:          direct,
			Outbound:        outboundName,
			Latency:         -1,
			Jitter:          -1,
			DownloadLatency: -1,
			UploadLatency:   -1,
		},
	}
	ctrl := t.newH1H2Client(8*time.Second, false, 8)
	t.client = ctrl
	t.latency = ctrl
	t.probe = t.newH1H2Client(8*time.Second, false, 2)
	return t
}

func sortIPv4First(addrs []netip.Addr) []netip.Addr {
	if len(addrs) <= 1 {
		return addrs
	}
	v4 := make([]netip.Addr, 0, len(addrs))
	v6 := make([]netip.Addr, 0, len(addrs))
	for _, a := range addrs {
		a = a.Unmap()
		if a.Is4() {
			v4 = append(v4, a)
		} else {
			v6 = append(v6, a)
		}
	}
	return append(v4, v6...)
}

func (t *toolboxSpeedTester) resolveHostAddrs(ctx context.Context, host string) ([]netip.Addr, error) {
	if t.params.UseSystemDns && gLocalDNSTransport != nil {
		sysCtx, cancel := context.WithTimeout(ctx, 3*time.Second)
		addrs := make([]netip.Addr, 0, 4)
		for _, qt := range []uint16{1, 28} { // A, AAAA
			msg, err := exchangeSystemDns(sysCtx, host, qt)
			if err == nil && msg != nil {
				for _, rr := range msg.Answer {
					data := dnsRecordData(rr)
					if ip, pErr := netip.ParseAddr(strings.TrimSpace(data)); pErr == nil && ip.IsValid() && !isFakeIPAddr(ip) {
						addrs = append(addrs, ip.Unmap())
					}
				}
			}
		}
		cancel()
		if len(addrs) > 0 {
			return sortIPv4First(addrs), nil
		}
	}
	if !t.direct && t.box != nil && t.box.Box != nil && t.box.dnsRouter != nil {
		if addrs, lErr := t.box.dnsRouter.Lookup(ctx, host, adapter.DNSQueryOptions{}); lErr == nil && len(addrs) > 0 {
			filtered := make([]netip.Addr, 0, len(addrs))
			for _, ip := range addrs {
				if ip.IsValid() && !isFakeIPAddr(ip) {
					filtered = append(filtered, ip.Unmap())
				}
			}
			if len(filtered) > 0 {
				return sortIPv4First(filtered), nil
			}
		}
	}
	dialer := newProtectedDirectDialer(8 * time.Second)
	addrs, err := resolveProtectedDirectAddrs(ctx, host, dialer)
	if err != nil {
		return nil, err
	}
	return sortIPv4First(addrs), nil
}

func (t *toolboxSpeedTester) dialContext(ctx context.Context, network, addr string) (net.Conn, error) {
	host, portText, err := net.SplitHostPort(addr)
	if err != nil {
		return nil, err
	}
	port, err := strconv.Atoi(portText)
	if err != nil || port <= 0 || port > 65535 {
		return nil, fmt.Errorf("invalid port %q", portText)
	}

	if !t.direct {
		if t.box == nil || t.box.Box == nil {
			return nil, errors.New(tbSpeedErrorRoute)
		}
		outbound := t.box.Outbound().Default()
		if outbound == nil {
			return nil, errors.New("no default outbound")
		}
		if ip, pErr := netip.ParseAddr(host); pErr == nil {
			return outbound.DialContext(ctx, N.NetworkTCP, M.SocksaddrFrom(ip.Unmap(), uint16(port)))
		}
		// Let the remote proxy exit resolve domains by default to preserve geo/CDN affinity.
		// Only pre-resolve locally when the user explicitly opts into System DNS.
		if t.params.UseSystemDns {
			if addrs, rErr := t.resolveHostAddrs(ctx, host); rErr == nil {
				for _, ip := range addrs {
					if conn, dErr := outbound.DialContext(ctx, N.NetworkTCP, M.SocksaddrFrom(ip.Unmap(), uint16(port))); dErr == nil {
						return conn, nil
					}
				}
			}
		}
		return outbound.DialContext(ctx, N.NetworkTCP, M.ParseSocksaddrHostPort(host, uint16(port)))
	}

	dialer := newProtectedDirectDialer(8 * time.Second)
	if ip, pErr := netip.ParseAddr(host); pErr == nil {
		return dialer.DialContext(ctx, network, net.JoinHostPort(ip.Unmap().String(), portText))
	}
	addrs, rErr := t.resolveHostAddrs(ctx, host)
	if rErr != nil {
		return nil, rErr
	}
	var lastErr error
	for _, ip := range addrs {
		conn, dErr := dialer.DialContext(ctx, network, net.JoinHostPort(ip.Unmap().String(), portText))
		if dErr == nil {
			return conn, nil
		}
		lastErr = dErr
	}
	if lastErr != nil {
		return nil, lastErr
	}
	return nil, errors.New("dial failed")
}

func (t *toolboxSpeedTester) newH1H2Client(timeout time.Duration, forceH2 bool, maxConns int) *http.Client {
	if maxConns <= 0 {
		maxConns = 1
	}
	connsPerHost := max(maxConns*2, 16)
	tr := &http.Transport{
		DialContext:           t.dialContext,
		TLSClientConfig:       &tls.Config{MinVersion: tls.VersionTLS12},
		ForceAttemptHTTP2:     forceH2,
		DisableCompression:    true,
		ReadBufferSize:        128 * 1024,
		WriteBufferSize:       128 * 1024,
		MaxIdleConns:          max(64, connsPerHost*2),
		MaxConnsPerHost:       connsPerHost,
		MaxIdleConnsPerHost:   connsPerHost,
		IdleConnTimeout:       30 * time.Second,
		TLSHandshakeTimeout:   8 * time.Second,
		ExpectContinueTimeout: 0,
	}
	if !forceH2 {
		tr.TLSNextProto = map[string]func(string, *tls.Conn) http.RoundTripper{}
	}
	t.closers = append(t.closers, tr.CloseIdleConnections)
	return t.httpClient(tr, timeout)
}

func (t *toolboxSpeedTester) newH3Client(timeout time.Duration) *http.Client {
	tr := &http3.Transport{
		TLSClientConfig: &tls.Config{MinVersion: tls.VersionTLS12},
		QUICConfig: &quic.Config{
			MaxIdleTimeout:     10 * time.Second,
			MaxIncomingStreams: -1,
		},
		Dial: func(ctx context.Context, addr string, tlsCfg *tls.Config, cfg *quic.Config) (*quic.Conn, error) {
			if !t.direct && (t.box == nil || t.box.Box == nil) {
				return nil, errors.New(tbSpeedErrorRoute)
			}
			host, portStr, err := net.SplitHostPort(addr)
			if err != nil {
				return nil, err
			}
			port, err := strconv.ParseUint(portStr, 10, 16)
			if err != nil {
				return nil, err
			}
			addrs, err := t.resolveHostAddrs(ctx, host)
			if err != nil || len(addrs) == 0 {
				return nil, errors.New("resolve failed for h3")
			}
			targetAddr := netip.AddrPortFrom(addrs[0].Unmap(), uint16(port))
			var pc net.PacketConn
			if !t.direct {
				ob := t.box.Outbound().Default()
				if ob == nil {
					return nil, errors.New("no default outbound")
				}
				pc, err = ob.ListenPacket(ctx, M.SocksaddrFromNetIP(targetAddr))
			} else {
				pc, err = toolboxNewProtectedListenConfig().ListenPacket(ctx, "udp", ":0")
			}
			if err != nil {
				return nil, err
			}
			qTr := &quic.Transport{Conn: pc}
			qConn, qErr := qTr.Dial(ctx, net.UDPAddrFromAddrPort(targetAddr), tlsCfg, cfg)
			if qErr != nil {
				_ = qTr.Close()
				_ = pc.Close()
				return nil, qErr
			}
			go func() {
				<-qConn.Context().Done()
				_ = qTr.Close()
				_ = pc.Close()
			}()
			return qConn, nil
		},
	}
	t.closers = append(t.closers, func() { _ = tr.Close() })
	return t.httpClient(tr, timeout)
}

func (t *toolboxSpeedTester) httpClient(transport http.RoundTripper, timeout time.Duration) *http.Client {
	client := &http.Client{Transport: transport, Timeout: timeout}
	if t.params.ServerCountry == tbSpeedMainlandCountry {
		// A redirect would no longer measure the selected mainland server.
		client.CheckRedirect = func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }
	}
	return client
}

func (t *toolboxSpeedTester) close() {
	for _, fn := range t.closers {
		fn()
	}
}

func (t *toolboxSpeedTester) update(fn func(s *ToolboxSpeedTestState)) {
	t.mu.Lock()
	fn(&t.state)
	t.state.Bytes = t.bytes.Load()
	t.state.Serial = t.serial
	snap := t.state
	snap.Samples = slices.Clone(t.state.Samples)
	snap.DownloadSamples = slices.Clone(t.state.DownloadSamples)
	snap.UploadSamples = slices.Clone(t.state.UploadSamples)
	t.mu.Unlock()
	if t.publishGlobal && t.serial > 0 && tbSpeedActiveSerial.Load() == t.serial {
		tbSpeedState.Store(&snap)
	}
}

func (t *toolboxSpeedTester) snapshot() ToolboxSpeedTestState {
	t.mu.Lock()
	defer t.mu.Unlock()
	t.state.Bytes = t.bytes.Load()
	t.state.Serial = t.serial
	snap := t.state
	snap.Samples = slices.Clone(t.state.Samples)
	snap.DownloadSamples = slices.Clone(t.state.DownloadSamples)
	snap.UploadSamples = slices.Clone(t.state.UploadSamples)
	return snap
}

func (t *toolboxSpeedTester) probeLatencyWithClient(ctx context.Context, client *http.Client, probeURL string) (float64, http.Header, int, error) {
	reqCtx, cancel := context.WithTimeout(ctx, 4*time.Second)
	defer cancel()
	var wrote, first time.Time
	trace := &httptrace.ClientTrace{
		WroteRequest:         func(httptrace.WroteRequestInfo) { wrote = time.Now() },
		GotFirstResponseByte: func() { first = time.Now() },
	}
	req, err := http.NewRequestWithContext(httptrace.WithClientTrace(reqCtx, trace), http.MethodGet, probeURL, nil)
	if err != nil {
		return 0, nil, 0, err
	}
	req.Header.Set("Cache-Control", "no-store")
	start := time.Now()
	resp, err := client.Do(req)
	if err != nil {
		return 0, nil, 0, err
	}
	headersTime := time.Now()
	n, _ := io.Copy(io.Discard, io.LimitReader(resp.Body, 4096))
	_ = resp.Body.Close()
	t.bytes.Add(n)
	if wrote.IsZero() {
		wrote = start
	}
	if first.IsZero() {
		first = headersTime
	}
	rtt := float64(first.Sub(wrote).Microseconds())/1000.0 - parseServerTiming(resp.Header.Get("server-timing"))
	if rtt <= 0 {
		rtt = float64(first.Sub(wrote).Microseconds()) / 1000.0
	}
	return rtt, resp.Header, resp.StatusCode, nil
}

func (t *toolboxSpeedTester) fetchSpeedtestNetServers(ctx context.Context, search string) ([]toolboxSpeedtestNetServer, error) {
	limit := "10"
	if t.direct {
		limit = "20"
	}
	listURL := "https://www.speedtest.net/api/js/servers?engine=js&limit=" + limit + "&https_functional=true"
	if s := strings.TrimSpace(search); s != "" {
		listURL += "&search=" + url.QueryEscape(s)
	}
	reqCtx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	req, _ := http.NewRequestWithContext(reqCtx, http.MethodGet, listURL, nil)
	resp, err := t.client.Do(req)
	if err != nil {
		return nil, err
	}
	body, _ := io.ReadAll(io.LimitReader(resp.Body, 256*1024))
	_ = resp.Body.Close()
	var servers []toolboxSpeedtestNetServer
	if resp.StatusCode != http.StatusOK || json.Unmarshal(body, &servers) != nil {
		return nil, errors.New(tbSpeedErrorBlocked)
	}
	servers = slices.DeleteFunc(servers, func(s toolboxSpeedtestNetServer) bool {
		return strings.TrimSpace(s.Host) == ""
	})
	if len(servers) == 0 && strings.TrimSpace(search) == "" {
		return nil, errors.New(tbSpeedErrorBlocked)
	}
	return servers, nil
}

func compareSpeedtestDistance(a, b toolboxSpeedtestNetServer) int {
	aKnown := a.Distance != nil && *a.Distance >= 0
	bKnown := b.Distance != nil && *b.Distance >= 0
	switch {
	case aKnown && bKnown:
		return cmp.Compare(*a.Distance, *b.Distance)
	case aKnown:
		return -1
	case bKnown:
		return 1
	default:
		return 0
	}
}

type speedtestOrigin struct {
	country string
	city    string
	region  string
	carrier string
	lat     float64
	lon     float64
	located bool
}

func (t *toolboxSpeedTester) directSpeedtestOrigin(ctx context.Context) speedtestOrigin {
	origin := speedtestOrigin{city: normalizeSpeedtestCitySearch(t.params.ServerCity)}
	origin.lat, origin.lon, origin.located = speedtestCityCenter(origin.city)
	if !t.direct {
		return origin
	}
	ctx, cancel := context.WithTimeout(ctx, 2500*time.Millisecond)
	defer cancel()
	ip, err := queryIpSbDirect(ctx, t.client, "")
	if err != nil || (t.params.ServerCountry == tbSpeedMainlandCountry && ip.CountryCode != tbSpeedMainlandCountry) {
		return origin
	}
	origin.country = ip.CountryCode
	origin.carrier = speedtestCarrier(ip.ISP + " " + ip.Org)
	if origin.located {
		return origin
	}
	origin.city = normalizeSpeedtestCitySearch(ip.City)
	origin.region = normalizeSpeedtestCitySearch(ip.Region)
	if ip.latitude != nil && ip.longitude != nil && validSpeedtestCoordinates(*ip.latitude, *ip.longitude) {
		origin.lat, origin.lon, origin.located = *ip.latitude, *ip.longitude, true
	} else {
		origin.lat, origin.lon, origin.located = speedtestCityCenter(origin.city)
	}
	return origin
}

func speedtestCarrier(name string) string {
	name = strings.ToLower(name)
	switch {
	case strings.Contains(name, "unicom"), strings.Contains(name, "联通"), strings.Contains(name, "聯通"):
		return "unicom"
	case strings.Contains(name, "china mobile"), strings.Contains(name, "cmcc"), strings.Contains(name, "移动"), strings.Contains(name, "移動"):
		return "mobile"
	case strings.Contains(name, "china telecom"), strings.Contains(name, "电信"), strings.Contains(name, "電信"):
		return "telecom"
	default:
		return ""
	}
}

func (t *toolboxSpeedTester) speedtestNetCandidates(ctx context.Context, search string) ([]toolboxSpeedtestNetServer, error) {
	search = normalizeSpeedtestCitySearch(search)
	if !t.direct {
		return t.fetchSpeedtestNetServers(ctx, search)
	}
	mainland := t.params.ServerCountry == tbSpeedMainlandCountry

	// Start directory discovery while estimating the local network's location.
	ctx, cancel := context.WithTimeout(ctx, 7*time.Second)
	defer cancel()
	type response struct {
		servers []toolboxSpeedtestNetServer
		err     error
	}
	fetch := func(queries ...string) []response {
		results := make([]response, len(queries))
		var wg sync.WaitGroup
		for i, query := range queries {
			wg.Go(func() {
				results[i].servers, results[i].err = t.fetchSpeedtestNetServers(ctx, query)
			})
		}
		wg.Wait()
		return results
	}
	base := make(chan []response, 1)
	go func() {
		if search == "" && t.params.ServerCountry == tbSpeedMainlandCountry {
			base <- fetch("", "China")
		} else {
			base <- fetch(search)
		}
	}()
	origin := t.directSpeedtestOrigin(ctx)
	autoMainland := t.params.ServerCountry == tbSpeedAutoCountry && origin.country == tbSpeedMainlandCountry
	mainland = mainland || autoMainland
	var nearby []response
	if search == "" {
		queries := make([]string, 0, 4)
		for _, query := range []string{origin.city, origin.region} {
			if query != "" && !strings.EqualFold(query, "China") && !slices.Contains(queries, query) {
				queries = append(queries, query)
			}
		}
		if strings.EqualFold(origin.city, "Changji") || strings.EqualFold(origin.city, "Urumqi") ||
			strings.EqualFold(origin.region, "Xinjiang") {
			for _, query := range []string{"Urumqi", "Xinjiang"} {
				if !slices.Contains(queries, query) {
					queries = append(queries, query)
				}
			}
		}
		if autoMainland {
			queries = append(queries, "China")
		}
		nearby = fetch(queries...)
	}

	var servers []toolboxSpeedtestNetServer
	var firstErr error
	anyResponse := false
	seen := make(map[string]bool)
	for _, result := range append(nearby, <-base...) {
		if result.err != nil {
			if firstErr == nil {
				firstErr = result.err
			}
			continue
		}
		anyResponse = true
		for _, server := range result.servers {
			if mainland && !strings.EqualFold(server.Cc, tbSpeedMainlandCountry) {
				continue
			}
			baseURL := speedtestBaseURL(server.Host)
			if (mainland && !strings.HasPrefix(baseURL, "https://")) || seen[baseURL] {
				continue
			}
			server.Cc = strings.ToUpper(server.Cc)
			server.Distance = nil
			if lat, lon, known := speedtestCoordinates(server); origin.located && known {
				distance := speedtestDistanceKm(origin.lat, origin.lon, lat, lon)
				server.Distance = &distance
			} else if origin.city != "" && strings.EqualFold(origin.city, normalizeSpeedtestCitySearch(server.Name)) {
				distance := 0.0
				server.Distance = &distance
			}
			server.sameCarrier = origin.carrier != "" && speedtestCarrier(server.Sponsor) == origin.carrier
			seen[baseURL] = true
			servers = append(servers, server)
		}
	}
	if !anyResponse && firstErr != nil {
		return nil, firstErr
	}
	if mainland && len(servers) == 0 && search == "" {
		return nil, errors.New(tbSpeedErrorNoMainland)
	}
	sortSpeedtestDirectCandidates(servers)
	return servers[:min(len(servers), 10)], nil
}

// Give the user's carrier preference among nearby servers without letting a
// distant server take precedence over a reachable local server.
func sortSpeedtestDirectCandidates(servers []toolboxSpeedtestNetServer) {
	nearest := math.Inf(1)
	for _, server := range servers {
		if server.Distance != nil {
			nearest = min(nearest, *server.Distance)
		}
	}
	preferred := func(server toolboxSpeedtestNetServer) bool {
		return server.sameCarrier && server.Distance != nil && *server.Distance <= nearest+40
	}
	slices.SortStableFunc(servers, func(a, b toolboxSpeedtestNetServer) int {
		if preferred(a) != preferred(b) {
			if preferred(a) {
				return -1
			}
			return 1
		}
		if distance := compareSpeedtestDistance(a, b); distance != 0 {
			return distance
		}
		if (a.Latency > 0) != (b.Latency > 0) {
			if a.Latency > 0 {
				return -1
			}
			return 1
		}
		return cmp.Compare(a.Latency, b.Latency)
	})
}

// nearbySpeedtestSearch is only used after a known city has no exact search
// results. Rank relative to the searched city, not the device's IP.
func (t *toolboxSpeedTester) nearbySpeedtestSearch(ctx context.Context, search string) []toolboxSpeedtestNetServer {
	city := normalizeSpeedtestCitySearch(search)
	lat, lon, located := speedtestCityCenter(city)
	if !t.direct || !located {
		return nil
	}

	queries := []string{"China"}
	switch strings.ToLower(city) {
	case "changji", "urumqi", "shihezi", "turpan":
		for _, query := range []string{"Urumqi", "Xinjiang", "Changji", "Shihezi", "Turpan"} {
			if !strings.EqualFold(query, city) {
				queries = append(queries, query)
			}
		}
	}
	ctx, cancel := context.WithTimeout(ctx, 4*time.Second)
	defer cancel()
	groups := make([][]toolboxSpeedtestNetServer, len(queries))
	var wg sync.WaitGroup
	for i, query := range queries {
		wg.Go(func() {
			groups[i], _ = t.fetchSpeedtestNetServers(ctx, query)
		})
	}
	wg.Wait()

	var nearby []toolboxSpeedtestNetServer
	seen := make(map[string]bool)
	for _, group := range groups {
		for _, server := range group {
			base := speedtestBaseURL(server.Host)
			if !strings.EqualFold(server.Cc, tbSpeedMainlandCountry) || !strings.HasPrefix(base, "https://") || seen[base] {
				continue
			}
			slat, slon, known := speedtestCoordinates(server)
			if !known {
				continue
			}
			distance := speedtestDistanceKm(lat, lon, slat, slon)
			if distance > tbSpeedNearbyLimitKm {
				continue
			}
			server.Cc = tbSpeedMainlandCountry
			server.Distance = &distance
			nearby = append(nearby, server)
			seen[base] = true
		}
	}
	slices.SortStableFunc(nearby, compareSpeedtestDistance)
	return nearby[:min(len(nearby), 10)]
}

func normalizeSpeedtestCitySearch(search string) string {
	switch strings.TrimSpace(search) {
	case "乌鲁木齐", "乌鲁木齐市", "烏魯木齊", "烏魯木齊市", "Ürümqi", "Urumchi":
		return "Urumqi"
	case "北京", "北京市":
		return "Beijing"
	case "昌吉", "昌吉市", "昌吉州", "Changji City", "Changji Hui Autonomous Prefecture":
		return "Changji"
	case "新疆", "新疆维吾尔自治区", "Xinjiang Uygur Autonomous Region":
		return "Xinjiang"
	case "石河子", "石河子市":
		return "Shihezi"
	case "吐鲁番", "吐鲁番市":
		return "Turpan"
	default:
		return strings.TrimSpace(search)
	}
}

func speedtestCityCenter(name string) (float64, float64, bool) {
	switch strings.ToLower(normalizeSpeedtestCitySearch(name)) {
	case "beijing":
		return 39.9042, 116.4074, true
	case "changji":
		return 44.0159, 87.3041, true
	case "urumqi", "urumchi", "ürümqi", "wulumuqi":
		return 43.8256, 87.6168, true
	case "shihezi":
		return 44.3023, 86.0369, true
	case "turpan":
		return 42.9513, 89.1895, true
	default:
		return 0, 0, false
	}
}

func speedtestCoordinates(server toolboxSpeedtestNetServer) (float64, float64, bool) {
	lat, latErr := strconv.ParseFloat(strings.Trim(string(server.Latitude), `"`), 64)
	lon, lonErr := strconv.ParseFloat(strings.Trim(string(server.Longitude), `"`), 64)
	if latErr == nil && lonErr == nil && validSpeedtestCoordinates(lat, lon) {
		return lat, lon, true
	}
	return speedtestCityCenter(server.Name)
}

func validSpeedtestCoordinates(lat, lon float64) bool {
	return math.Abs(lat) <= 90 && math.Abs(lon) <= 180 && (lat != 0 || lon != 0)
}

func speedtestDistanceKm(lat1, lon1, lat2, lon2 float64) float64 {
	const rad = math.Pi / 180
	a := math.Pow(math.Sin((lat2-lat1)*rad/2), 2) +
		math.Cos(lat1*rad)*math.Cos(lat2*rad)*math.Pow(math.Sin((lon2-lon1)*rad/2), 2)
	return 6371 * 2 * math.Asin(math.Sqrt(min(1, a)))
}

func speedtestBaseURL(host string) string {
	trimmed := strings.TrimSpace(host)
	if strings.HasPrefix(trimmed, "http://") || strings.HasPrefix(trimmed, "https://") {
		return strings.TrimRight(trimmed, "/")
	}
	return "https://" + strings.TrimRight(trimmed, "/")
}

func cloudflareDownloadURL(base string, size int) string {
	return strings.TrimRight(base, "/") + "/__down?bytes=" + strconv.Itoa(size)
}

// A proxy login page may return HTTP 200 even after a successful server probe.
// Upload endpoints may legitimately return JSON acknowledgements.
func tbInvalidSpeedPayload(header http.Header, data []byte, upload bool) bool {
	if len(data) == 0 {
		return !upload // Empty POST acknowledgements, including 204, are valid.
	}
	contentType, _, _ := mime.ParseMediaType(header.Get("Content-Type"))
	detected := http.DetectContentType(data)
	if contentType == "text/html" || contentType == "application/xhtml+xml" || strings.HasPrefix(detected, "text/html") {
		return true
	}
	return !upload && (strings.Contains(contentType, "json") ||
		strings.Contains(contentType, "xml") || strings.HasPrefix(detected, "text/xml"))
}

// Peek at enough bytes to identify HTML even if the first read ends mid-tag.
// Include this prefix in the measured transfer exactly once.
func tbReadDownloadPrefix(resp *http.Response, buf []byte) (int, bool) {
	if resp.StatusCode != http.StatusOK {
		return 0, false
	}
	n, _ := io.ReadFull(resp.Body, buf[:512])
	return n, !tbInvalidSpeedPayload(resp.Header, buf[:n], false)
}

func (t *toolboxSpeedTester) probeSpeedtestDownloadURL(ctx context.Context, base string) bool {
	for _, pathSuffix := range []string{"/download?size=65536", "/random1000x1000.jpg"} {
		reqCtx, cancel := context.WithTimeout(ctx, 3*time.Second)
		req, err := http.NewRequestWithContext(reqCtx, http.MethodGet, base+pathSuffix, nil)
		if err != nil {
			cancel()
			continue
		}
		req.Header.Set("Cache-Control", "no-store")
		resp, err := t.client.Do(req)
		if err != nil {
			cancel()
			continue
		}
		statusOK := resp.StatusCode == http.StatusOK
		if statusOK {
			body := make([]byte, 4096)
			_, readErr := io.ReadFull(resp.Body, body)
			statusOK = readErr == nil && !tbInvalidSpeedPayload(resp.Header, body, false)
		}
		_ = resp.Body.Close()
		cancel()
		if statusOK {
			return true
		}
	}
	return false
}

func (t *toolboxSpeedTester) selectHealthySpeedtestServer(ctx context.Context, servers []toolboxSpeedtestNetServer) (toolboxSpeedtestNetServer, bool) {
	candidates := make([]toolboxSpeedtestNetServer, 0, len(servers))
	for _, s := range servers {
		if s.Latency > 0 && strings.TrimSpace(s.Host) != "" {
			candidates = append(candidates, s)
		}
	}
	if len(candidates) == 0 {
		return toolboxSpeedtestNetServer{}, false
	}
	if t.direct {
		sortSpeedtestDirectCandidates(candidates)
	} else {
		slices.SortStableFunc(candidates, func(a, b toolboxSpeedtestNetServer) int {
			return cmp.Compare(a.Latency, b.Latency)
		})
	}
	t.probeSpeedtestServerDownloads(ctx, candidates[:min(len(candidates), 10)])
	for _, candidate := range candidates {
		if candidate.Ready != nil && *candidate.Ready {
			return candidate, true
		}
	}
	if t.direct {
		return toolboxSpeedtestNetServer{}, false
	}
	return candidates[0], true
}

func (t *toolboxSpeedTester) probeSpeedtestServerDownloads(ctx context.Context, servers []toolboxSpeedtestNetServer) {
	var wg sync.WaitGroup
	for i := range servers {
		wg.Add(1)
		go func(server *toolboxSpeedtestNetServer) {
			defer wg.Done()
			ready := server.Latency > 0 && ctx.Err() == nil &&
				t.probeSpeedtestDownloadURL(ctx, speedtestBaseURL(server.Host))
			server.Ready = &ready
		}(&servers[i])
	}
	wg.Wait()
}

func (t *toolboxSpeedTester) probeSpeedtestNetServers(ctx context.Context, servers []toolboxSpeedtestNetServer) {
	var wg sync.WaitGroup
	limit := min(len(servers), 10)
	for i := 0; i < limit; i++ {
		servers[i].Latency = 0
		wg.Add(1)
		go func(srv *toolboxSpeedtestNetServer) {
			defer wg.Done()
			rtt, _, code, err := t.probeLatencyWithClient(ctx, t.client, speedtestBaseURL(srv.Host)+"/latency.txt")
			if err == nil && code == http.StatusOK && rtt > 0 {
				srv.Latency = rtt
			}
		}(&servers[i])
	}
	wg.Wait()
}

func parseCloudflareTraceMap(body string) map[string]string {
	res := make(map[string]string, 16)
	for _, line := range strings.Split(body, "\n") {
		if k, v, ok := strings.Cut(strings.TrimSpace(line), "="); ok {
			res[k] = v
		}
	}
	return res
}

func (t *toolboxSpeedTester) prepareTarget(ctx context.Context) (*tbSpeedTarget, error) {
	// Only the UI can authorize a direct run when the proxy is offline.
	if !t.direct && (t.box == nil || t.box.Box == nil) {
		return nil, errors.New(tbSpeedErrorRoute)
	}
	if t.baseURL != "" {
		return &tbSpeedTarget{
			latencyURL:  t.baseURL + "/latency",
			downloadURL: t.baseURL + "/download",
			uploadURL:   t.baseURL + "/upload",
			server:      &ToolboxSpeedServer{Host: t.baseURL, Sponsor: "Local Test"},
		}, nil
	}

	switch t.params.Provider {
	case "apple":
		reqCtx, cancel := context.WithTimeout(ctx, 8*time.Second)
		defer cancel()
		req, _ := http.NewRequestWithContext(reqCtx, http.MethodGet, "https://mensura.cdn-apple.com/api/v1/gm/config", nil)
		resp, err := t.client.Do(req)
		if err != nil {
			return nil, err
		}
		body, _ := io.ReadAll(io.LimitReader(resp.Body, 64*1024))
		_ = resp.Body.Close()
		var cfg struct {
			TestEndpoint string `json:"test_endpoint"`
			Urls         struct {
				Small  string `json:"small_https_download_url"`
				Large  string `json:"large_https_download_url"`
				Upload string `json:"https_upload_url"`
			} `json:"urls"`
		}
		if resp.StatusCode != http.StatusOK || json.Unmarshal(body, &cfg) != nil || cfg.Urls.Large == "" || cfg.Urls.Upload == "" {
			return nil, errors.New(tbSpeedErrorBlocked)
		}
		latURL := cfg.Urls.Small
		if latURL == "" {
			latURL = cfg.Urls.Large
		}
		country, colo := parseAppleEndpoint(cfg.TestEndpoint)
		return &tbSpeedTarget{
			latencyURL:  latURL,
			downloadURL: cfg.Urls.Large,
			uploadURL:   cfg.Urls.Upload,
			server: &ToolboxSpeedServer{
				Host:    cfg.TestEndpoint,
				Country: country,
				Colo:    colo,
				Sponsor: "Apple CDN",
			},
		}, nil

	case "speedtest":
		if sel := t.params.Server; sel != nil && strings.TrimSpace(sel.Host) != "" {
			country := strings.TrimSpace(sel.Country)
			if country == "" {
				country = strings.TrimSpace(sel.Cc)
			}
			base := speedtestBaseURL(sel.Host)
			if t.params.ServerCountry == tbSpeedMainlandCountry &&
				(!strings.EqualFold(country, tbSpeedMainlandCountry) || !strings.HasPrefix(base, "https://")) {
				return nil, errors.New(tbSpeedErrorNoMainland)
			}
			_, _, code, err := t.probeLatencyWithClient(ctx, t.client, base+"/latency.txt")
			if err != nil {
				return nil, err
			}
			if code != http.StatusOK || (t.direct && !t.probeSpeedtestDownloadURL(ctx, base)) {
				return nil, errors.New(tbSpeedErrorBlocked)
			}
			city := strings.TrimSpace(sel.City)
			if city == "" {
				city = strings.TrimSpace(sel.Name)
			}
			return &tbSpeedTarget{
				latencyURL:          base + "/latency.txt",
				downloadURL:         base + "/download?size=" + strconv.Itoa(tbSpeedDownloadBytes),
				downloadFallbackURL: base + "/random4000x4000.jpg",
				uploadURL:           base + "/upload",
				server: &ToolboxSpeedServer{
					Host:     sel.Host,
					Country:  strings.ToUpper(country),
					City:     city,
					Sponsor:  sel.Sponsor,
					Distance: sel.Distance,
				},
			}, nil
		}

		servers, err := t.speedtestNetCandidates(ctx, "")
		if err != nil {
			return nil, err
		}
		t.probeSpeedtestNetServers(ctx, servers)
		s, ok := t.selectHealthySpeedtestServer(ctx, servers)
		if !ok {
			if t.params.ServerCountry == tbSpeedMainlandCountry {
				return nil, errors.New(tbSpeedErrorNoMainland)
			}
			return nil, errors.New(tbSpeedErrorUnavailable)
		}
		base := speedtestBaseURL(s.Host)
		return &tbSpeedTarget{
			latencyURL:          base + "/latency.txt",
			downloadURL:         base + "/download?size=" + strconv.Itoa(tbSpeedDownloadBytes),
			downloadFallbackURL: base + "/random4000x4000.jpg",
			uploadURL:           base + "/upload",
			server: &ToolboxSpeedServer{
				Host:     s.Host,
				Country:  strings.ToUpper(s.Cc),
				City:     s.Name,
				Sponsor:  s.Sponsor,
				Distance: s.Distance,
			},
		}, nil

	default:
		cfBase := "https://speed.cloudflare.com"
		if t.cfDownBaseURL != "" {
			cfBase = strings.TrimRight(t.cfDownBaseURL, "/")
		}
		reqCtx, cancel := context.WithTimeout(ctx, 8*time.Second)
		defer cancel()
		req, _ := http.NewRequestWithContext(reqCtx, http.MethodGet, cfBase+"/cdn-cgi/trace", nil)
		resp, err := t.client.Do(req)
		if err != nil {
			return nil, err
		}
		body, _ := io.ReadAll(io.LimitReader(resp.Body, 8192))
		_ = resp.Body.Close()
		t.bytes.Add(int64(len(body)))
		trace := parseCloudflareTraceMap(string(body))
		if resp.StatusCode != http.StatusOK || resp.Header.Get("cf-ray") == "" || trace["ip"] == "" {
			return nil, errors.New(tbSpeedErrorBlocked)
		}
		colo := strings.ToUpper(trace["colo"])
		country := cloudflareColoCountry[colo]
		if country == "" {
			country = strings.ToUpper(trace["loc"])
		}
		srv := &ToolboxSpeedServer{
			Host:    "speed.cloudflare.com",
			Country: country,
			Colo:    colo,
			Sponsor: "Cloudflare",
		}
		return &tbSpeedTarget{
			latencyURL:  cfBase + "/__down?bytes=0",
			downloadURL: cloudflareDownloadURL(cfBase, tbSpeedDownloadBytes),
			uploadURL:   cfBase + "/__up",
			server:      srv,
			exitIP:      trace["ip"],
		}, nil
	}
}

func (t *toolboxSpeedTester) setupProtocolClients(ctx context.Context, target *tbSpeedTarget) {
	if t.baseURL != "" {
		t.latency = t.newH1H2Client(4*time.Second, false, t.params.Streams)
		t.load = []*http.Client{t.httpClient(t.latency.Transport, 0)}
		t.probe = t.newH1H2Client(4*time.Second, false, 2)
		t.update(func(s *ToolboxSpeedTestState) {
			s.Protocol = tbSpeedProtoH1
			s.Fallback = false
		})
		return
	}

	desired := t.params.Protocol
	actual := tbSpeedProtoH1

	if desired == tbSpeedProtoH3 {
		h3Lat := t.newH3Client(4 * time.Second)
		if _, _, code, err := t.probeLatencyWithClient(ctx, h3Lat, target.latencyURL); err == nil && code < 400 {
			actual = tbSpeedProtoH3
			t.latency = h3Lat
			t.probe = t.newH3Client(4 * time.Second)
			load := make([]*http.Client, t.params.Streams)
			load[0] = t.httpClient(t.latency.Transport, 0)
			for i := 1; i < len(load); i++ {
				load[i] = t.newH3Client(0)
			}
			t.load = load
		} else if ctx.Err() == nil {
			// Fall back to H2, then H1
			h2Lat := t.newH1H2Client(4*time.Second, true, 1)
			if _, hdrErr := func() (any, error) {
				reqCtx, cancel := context.WithTimeout(ctx, 4*time.Second)
				defer cancel()
				req, _ := http.NewRequestWithContext(reqCtx, http.MethodGet, target.latencyURL, nil)
				resp, e := h2Lat.Do(req)
				if e == nil {
					_, _ = io.Copy(io.Discard, io.LimitReader(resp.Body, 4096))
					_ = resp.Body.Close()
					if resp.ProtoMajor == 2 {
						return resp, nil
					}
					return nil, errors.New("not h2")
				}
				return nil, e
			}(); hdrErr == nil {
				actual = tbSpeedProtoH2
				t.latency = h2Lat
				t.probe = t.newH1H2Client(4*time.Second, true, 1)
				load := make([]*http.Client, t.params.Streams)
				load[0] = t.httpClient(t.latency.Transport, 0)
				for i := 1; i < len(load); i++ {
					load[i] = t.newH1H2Client(0, true, 1)
				}
				t.load = load
			}
		}
	} else if desired == tbSpeedProtoH2 {
		h2Lat := t.newH1H2Client(4*time.Second, true, 1)
		reqCtx, cancel := context.WithTimeout(ctx, 4*time.Second)
		req, _ := http.NewRequestWithContext(reqCtx, http.MethodGet, target.latencyURL, nil)
		resp, err := h2Lat.Do(req)
		cancel()
		if err == nil {
			_, _ = io.Copy(io.Discard, io.LimitReader(resp.Body, 4096))
			_ = resp.Body.Close()
			if resp.ProtoMajor == 2 {
				actual = tbSpeedProtoH2
				t.latency = h2Lat
				t.probe = t.newH1H2Client(4*time.Second, true, 1)
				load := make([]*http.Client, t.params.Streams)
				load[0] = t.httpClient(t.latency.Transport, 0)
				for i := 1; i < len(load); i++ {
					load[i] = t.newH1H2Client(0, true, 1)
				}
				t.load = load
			}
		}
	}

	if actual == tbSpeedProtoH1 {
		t.latency = t.newH1H2Client(4*time.Second, false, t.params.Streams)
		t.probe = t.newH1H2Client(4*time.Second, false, 2)
		// Share the warm transport, not the latency timeout or loaded probe.
		h1Load := t.httpClient(t.latency.Transport, 0)
		t.load = []*http.Client{h1Load}
	}

	t.update(func(s *ToolboxSpeedTestState) {
		s.Protocol = actual
		s.Fallback = (actual != desired)
	})
}

func (t *toolboxSpeedTester) fetchExitIP(ctx context.Context) string {
	for _, u := range []string{"https://cloudflare.com/cdn-cgi/trace", "https://api.ip.sb/cdn-cgi/trace"} {
		reqCtx, cancel := context.WithTimeout(ctx, 4*time.Second)
		req, _ := http.NewRequestWithContext(reqCtx, http.MethodGet, u, nil)
		resp, err := t.client.Do(req)
		if err != nil {
			cancel()
			continue
		}
		body, _ := io.ReadAll(io.LimitReader(resp.Body, 8192))
		_ = resp.Body.Close()
		cancel()
		if k, ok := parseCloudflareTraceMap(string(body))["ip"]; ok && net.ParseIP(k) != nil {
			return k
		}
	}
	return ""
}

// tbWindowSpeedMbps computes sliding-window throughput in Mbps over window.
func tbWindowSpeedMbps(samples []tbSpeedSample, window time.Duration) float64 {
	if len(samples) < 2 {
		return 0
	}
	last := samples[len(samples)-1]
	first := samples[0]
	for i := len(samples) - 2; i >= 0; i-- {
		first = samples[i]
		if last.at-samples[i].at >= window {
			break
		}
	}
	dt := (last.at - first.at).Seconds()
	if dt <= 0 {
		return 0
	}
	return float64(last.bytes-first.bytes) * 8.0 / dt / 1e6
}

// tbStableSpeedMbps computes steady-state throughput in Mbps after discarding the initial 30% ramp-up.
func tbStableSpeedMbps(samples []tbSpeedSample) float64 {
	if len(samples) < 2 {
		return 0
	}
	last := samples[len(samples)-1]
	cut := time.Duration(float64(last.at) * tbSpeedRampUp)
	first := samples[0]
	for _, s := range samples {
		if s.at >= cut {
			first = s
			break
		}
	}
	dt := (last.at - first.at).Seconds()
	if dt <= 0 {
		return 0
	}
	return float64(last.bytes-first.bytes) * 8.0 / dt / 1e6
}

// tbSmoothWindowMbps computes sliding-window throughput in Mbps with a 500ms floor during ramp-up.
func tbSmoothWindowMbps(samples []tbSpeedSample, window time.Duration) float64 {
	if len(samples) < 2 {
		return 0
	}
	last := samples[len(samples)-1]
	first := samples[0]
	for i := len(samples) - 2; i >= 0; i-- {
		first = samples[i]
		if last.at-samples[i].at >= window {
			break
		}
	}
	dt := (last.at - first.at).Seconds()
	if dt <= 0 {
		return 0
	}
	// Prevent initial 100-400ms burst from causing an artificial speed spike followed by a crash.
	if first.at == 0 && dt < 0.5 {
		dt = 0.5
	}
	return float64(last.bytes-first.bytes) * 8.0 / dt / 1e6
}

type tbSpeedSmoother struct {
	value       float64
	initialized bool
}

func (s *tbSpeedSmoother) Update(rawMbps float64, bytesGrowing bool) float64 {
	if rawMbps <= 0 {
		if !s.initialized {
			return 0
		}
		if bytesGrowing {
			return s.value
		}
		s.value *= 0.94
		return s.value
	}
	if !s.initialized {
		s.initialized = true
		s.value = rawMbps * 0.40
		return s.value
	}
	if rawMbps >= s.value {
		s.value += 0.24 * (rawMbps - s.value)
	} else {
		// Strong downward damping prevents jarring drops on transient packet dips.
		s.value += 0.08 * (rawMbps - s.value)
	}
	return s.value
}

// Legacy alias kept for compatibility with Stage 2 contract tests.
func computeSteadyMbps(samples []tbSpeedSample) float64 {
	return tbStableSpeedMbps(samples)
}

func sleepPhaseCtx(ctx context.Context, d time.Duration) bool {
	t := time.NewTimer(d)
	defer t.Stop()
	select {
	case <-ctx.Done():
		return false
	case <-t.C:
		return true
	}
}

// Start each stream with a short POST, then target about two seconds per
// acknowledgement. Leave time for the last response without extending a run.
func tbNextUploadBytes(sent, limit int64, elapsed, remaining time.Duration) int64 {
	window := min(2*time.Second, remaining*4/5)
	if window < 100*time.Millisecond {
		return 0
	}
	next := sent * int64(window) / int64(max(elapsed, time.Millisecond))
	return min(limit, sent*8, max(tbUploadMinimumBytes, next))
}

// Only complete, successful POSTs contribute to the live and final readings.
// Bytes read into a local socket buffer still count towards data consumption.
type tbUploadTotals struct {
	mu              sync.Mutex
	start, deadline time.Time
	intervals       []float64
}

// Spread an acknowledged request over its transfer interval. Counting the
// entire chunk at ACK time would create spikes in the one-second peak.
func (m *tbUploadTotals) accept(start, end time.Time, n int64) {
	if n <= 0 || start.Before(m.start) || !end.After(start) || end.After(m.deadline) {
		return
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	from, to := start.Sub(m.start), end.Sub(m.start)
	for i := int(from / tbSpeedSampleTick); i < len(m.intervals); i++ {
		left := time.Duration(i) * tbSpeedSampleTick
		if left >= to {
			break
		}
		overlap := min(to, left+tbSpeedSampleTick) - max(from, left)
		m.intervals[i] += float64(n) * float64(overlap) / float64(to-from)
	}
}

func (m *tbUploadTotals) uploadSamples(elapsed time.Duration) []tbSpeedSample {
	samples := []tbSpeedSample{{}}
	var bytes float64
	for i, n := range m.intervals {
		bytes += n
		at := min(time.Duration(i+1)*tbSpeedSampleTick, elapsed)
		samples = append(samples, tbSpeedSample{at: at, bytes: int64(math.Round(bytes))})
		if at >= elapsed {
			break
		}
	}
	return samples
}

func tbPeakMbps(samples []tbSpeedSample) float64 {
	var peak float64
	for i, s := range samples {
		if s.at >= time.Second {
			peak = max(peak, tbWindowSpeedMbps(samples[:i+1], time.Second))
		}
	}
	return peak
}

func (t *toolboxSpeedTester) measurePhase(ctx context.Context, phase string, target *tbSpeedTarget, isUpload bool) ([]float64, int64, bool) {
	targetURL := target.downloadURL
	fallbackDownloadURL := target.downloadFallbackURL
	if isUpload {
		targetURL = target.uploadURL
		fallbackDownloadURL = ""
	}
	latURL := target.latencyURL

	// Pre-warm probe connection before saturated traffic starts.
	_, _, _, _ = t.probeLatencyWithClient(ctx, t.probe, latURL)

	loadClients := t.load
	if len(loadClients) == 0 {
		loadClients = []*http.Client{t.client}
	}

	cfBase := "https://speed.cloudflare.com"
	if t.cfDownBaseURL != "" {
		cfBase = strings.TrimRight(t.cfDownBaseURL, "/")
	}
	useCFAdaptive := !isUpload && t.params.Provider == "cloudflare" && t.baseURL == ""

	var cfChunkIdx atomic.Int32
	var useFallbackDownload atomic.Bool
	var rateLimitedHit atomic.Bool

	if useCFAdaptive {
		probeClient := loadClients[0]
		// Closing the size probe early discards an HTTP/1 connection. Keep the warm load connection.
		if t.params.Protocol == tbSpeedProtoH1 {
			probeClient = t.client
		}
		sawRateLimit := false
		allRateLimited := true
		for idx, sz := range tbCfDownloadSizes {
			if ctx.Err() != nil {
				return nil, 0, false
			}
			reqCtx, pCancel := context.WithTimeout(ctx, 4*time.Second)
			req, _ := http.NewRequestWithContext(reqCtx, http.MethodGet, cloudflareDownloadURL(cfBase, sz), nil)
			req.Header.Set("Cache-Control", "no-store")
			resp, pErr := probeClient.Do(req)
			if pErr != nil {
				pCancel()
				allRateLimited = false
				break
			}
			_ = resp.Body.Close()
			pCancel()
			if resp.StatusCode == http.StatusOK {
				cfChunkIdx.Store(int32(idx))
				allRateLimited = false
				break
			}
			if resp.StatusCode == http.StatusTooManyRequests || resp.StatusCode == http.StatusForbidden {
				sawRateLimit = true
				continue
			}
			allRateLimited = false
			break
		}
		if sawRateLimit && allRateLimited {
			return nil, 0, true
		}
	}

	dur := time.Duration(t.params.Duration) * time.Second
	start := time.Now()
	phaseCtx, cancel := context.WithDeadline(ctx, start.Add(dur))
	defer cancel()

	var phaseBytes atomic.Int64
	var failures atomic.Int32
	var uploads tbUploadTotals
	if isUpload {
		uploads.start = start
		uploads.deadline = start.Add(dur)
		uploads.intervals = make([]float64, int(dur/tbSpeedSampleTick))
	}
	var wg sync.WaitGroup
	payload := getTbSpeedUploadChunk()

	for i := 0; i < t.params.Streams; i++ {
		client := loadClients[i%len(loadClients)]
		wg.Add(1)
		go func() {
			defer wg.Done()
			bufPtr := tbSpeedBufPool.Get().(*[]byte)
			defer tbSpeedBufPool.Put(bufPtr)
			chunkBytes, uploadLimit := int64(tbUploadInitialBytes), int64(tbSpeedUploadBytes)
			for phaseCtx.Err() == nil {
				var err error
				var downgraded bool
				if isUpload {
					body := &tbSpeedUploadReader{
						payload:   payload,
						remaining: chunkBytes,
						total:     &t.bytes,
					}
					req, rErr := http.NewRequestWithContext(phaseCtx, http.MethodPost, targetURL, body)
					if rErr == nil {
						req.ContentLength = chunkBytes
						req.Header.Set("Content-Type", "application/octet-stream")
						requestStart := time.Now()
						resp, doErr := client.Do(req)
						if doErr != nil {
							err = doErr
						} else {
							reply, readErr := io.ReadAll(io.LimitReader(resp.Body, 4096))
							_ = resp.Body.Close()
							end := time.Now()
							if resp.StatusCode >= http.StatusOK && resp.StatusCode < http.StatusMultipleChoices &&
								resp.Request != nil && resp.Request.Method == http.MethodPost &&
								body.exhausted.Load() && readErr == nil && !tbInvalidSpeedPayload(resp.Header, reply, true) &&
								phaseCtx.Err() == nil && !end.After(uploads.deadline) {
								uploads.accept(requestStart, end, chunkBytes)
								phaseBytes.Add(chunkBytes)
								chunkBytes = tbNextUploadBytes(chunkBytes, uploadLimit, end.Sub(requestStart), uploads.deadline.Sub(end))
								if chunkBytes == 0 {
									return
								}
							} else {
								if (resp.StatusCode == http.StatusRequestEntityTooLarge ||
									resp.StatusCode == http.StatusTooManyRequests ||
									resp.StatusCode == http.StatusBadRequest ||
									resp.StatusCode >= http.StatusInternalServerError) &&
									chunkBytes > tbUploadMinimumBytes {
									uploadLimit = max(tbUploadMinimumBytes, chunkBytes/2)
									chunkBytes = uploadLimit
									downgraded = true
								} else {
									if resp.StatusCode == http.StatusTooManyRequests {
										rateLimitedHit.Store(true)
									}
									err = errors.New(tbSpeedErrorBlocked)
								}
							}
						}
					} else {
						err = rErr
					}
				} else {
					cIdx := int(cfChunkIdx.Load())
					reqURL := targetURL
					if useCFAdaptive {
						if cIdx >= len(tbCfDownloadSizes) {
							rateLimitedHit.Store(true)
							return
						}
						reqURL = cloudflareDownloadURL(cfBase, tbCfDownloadSizes[cIdx])
					} else if useFallbackDownload.Load() && fallbackDownloadURL != "" {
						reqURL = fallbackDownloadURL
					}
					req, rErr := http.NewRequestWithContext(phaseCtx, http.MethodGet, reqURL, nil)
					if rErr == nil {
						req.Header.Set("Cache-Control", "no-store")
						resp, doErr := client.Do(req)
						if doErr != nil {
							err = doErr
						} else if resp.StatusCode == http.StatusTooManyRequests || resp.StatusCode == http.StatusForbidden {
							_ = resp.Body.Close()
							if useCFAdaptive && cIdx+1 < len(tbCfDownloadSizes) {
								cfChunkIdx.CompareAndSwap(int32(cIdx), int32(cIdx+1))
								downgraded = true
							} else {
								if useCFAdaptive {
									rateLimitedHit.Store(true)
								}
								err = errors.New(tbSpeedErrorBlocked)
							}
						} else if prefix, valid := tbReadDownloadPrefix(resp, *bufPtr); !valid {
							_ = resp.Body.Close()
							if fallbackDownloadURL != "" && !useFallbackDownload.Swap(true) {
								downgraded = true
							} else {
								err = errors.New(tbSpeedErrorBlocked)
							}
						} else {
							phaseBytes.Add(int64(prefix))
							t.bytes.Add(int64(prefix))
							for phaseCtx.Err() == nil {
								n, readErr := resp.Body.Read(*bufPtr)
								if n > 0 {
									phaseBytes.Add(int64(n))
									t.bytes.Add(int64(n))
								}
								if readErr != nil {
									if !errors.Is(readErr, io.EOF) && phaseCtx.Err() == nil {
										err = readErr
									}
									break
								}
							}
							_ = resp.Body.Close()
						}
					} else {
						err = rErr
					}
				}
				if downgraded {
					if !sleepPhaseCtx(phaseCtx, 250*time.Millisecond) {
						return
					}
					continue
				}
				if err != nil && phaseCtx.Err() == nil {
					if failures.Add(1) > int32(t.params.Streams*3) {
						return
					}
					if !sleepPhaseCtx(phaseCtx, 200*time.Millisecond) {
						return
					}
				}
			}
		}()
	}

	var loadedMu sync.Mutex
	var loadedLatencies []float64
	wg.Add(1)
	go func() {
		defer wg.Done()
		ticker := time.NewTicker(tbSpeedLoadedTick)
		defer ticker.Stop()
		for {
			select {
			case <-phaseCtx.Done():
				return
			case <-ticker.C:
				rtt, _, status, pErr := t.probeLatencyWithClient(phaseCtx, t.probe, latURL)
				if pErr == nil && status >= 200 && status < 300 && rtt > 0 {
					loadedMu.Lock()
					loadedLatencies = append(loadedLatencies, rtt)
					loadedMu.Unlock()
				}
			}
		}
	}()

	samples := make([]tbSpeedSample, 0, int(dur/tbSpeedSampleTick)+4)
	samples = append(samples, tbSpeedSample{at: 0, bytes: 0})
	chartSamples := make([]float64, 0, 64)
	var smoother tbSpeedSmoother
	var prevBytes int64
	ticker := time.NewTicker(tbSpeedSampleTick)
	defer ticker.Stop()

loop:
	for {
		select {
		case <-ctx.Done():
			break loop
		case <-phaseCtx.Done():
			break loop
		case <-ticker.C:
			nowBytes := phaseBytes.Load()
			elapsed := time.Since(start)
			samples = append(samples, tbSpeedSample{at: elapsed, bytes: nowBytes})

			rawMbps := tbSmoothWindowMbps(samples, tbSpeedLiveWindow)
			smoothMbps := smoother.Update(rawMbps, nowBytes > prevBytes)
			prevBytes = nowBytes

			chartSamples = append(chartSamples, smoothMbps)
			if len(chartSamples) > 48 {
				chartSamples = chartSamples[len(chartSamples)-48:]
			}

			frac := min(1.0, elapsed.Seconds()/dur.Seconds())
			baseProgress := 0.2
			if isUpload {
				baseProgress = 0.6
			}
			t.update(func(s *ToolboxSpeedTestState) {
				s.Phase = phase
				s.Progress = baseProgress + 0.4*frac
				s.Speed = smoothMbps
				s.Samples = slices.Clone(chartSamples)
				if isUpload {
					s.UploadSamples = slices.Clone(chartSamples)
					if smoothMbps > 0 {
						s.Upload = smoothMbps
					}
				} else {
					s.DownloadSamples = slices.Clone(chartSamples)
					if smoothMbps > 0 {
						s.Download = smoothMbps
					}
				}
			})
		}
	}

	// Freeze exact end timestamp and transferred bytes BEFORE tearing down workers,
	// so socket shutdown delay never deflates the measured throughput.
	endAt := time.Since(start)
	endBytes := phaseBytes.Load()
	samples = append(samples, tbSpeedSample{at: endAt, bytes: endBytes})

	cancel()
	wg.Wait()

	if isUpload {
		samples = uploads.uploadSamples(endAt)
		endBytes = samples[len(samples)-1].bytes
	}
	peak := tbPeakMbps(samples)
	finalMbps := tbStableSpeedMbps(samples)
	if finalMbps == 0 && endBytes > 0 && endAt > 0 {
		finalMbps = float64(endBytes) * 8.0 / endAt.Seconds() / 1e6
	}
	loadedMu.Lock()
	loadedCopy := slices.Clone(loadedLatencies)
	loadedMu.Unlock()

	loadedMed := -1.0
	if len(loadedCopy) > 0 {
		loadedMed = toolboxMedian(loadedCopy)
	}
	t.update(func(s *ToolboxSpeedTestState) {
		if isUpload {
			s.UploadPeak = peak
			s.Upload = finalMbps
			if loadedMed >= 0 {
				s.UploadLatency = loadedMed
			}
		} else {
			s.DownloadPeak = peak
			s.Download = finalMbps
			if loadedMed >= 0 {
				s.DownloadLatency = loadedMed
			}
		}
	})
	return loadedCopy, endBytes, rateLimitedHit.Load()
}

func (t *toolboxSpeedTester) run(ctx context.Context) {
	defer t.close()

	// Dedicated 200ms UI push goroutine decoupled from 100ms sampling.
	if t.notify != nil {
		pushCtx, stopPush := context.WithCancel(ctx)
		pushDone := make(chan struct{})
		go func() {
			defer close(pushDone)
			ticker := time.NewTicker(tbSpeedPushTick)
			defer ticker.Stop()
			for {
				select {
				case <-pushCtx.Done():
					return
				case <-ticker.C:
					t.notify(t.snapshot())
				}
			}
		}()
		defer func() {
			stopPush()
			<-pushDone
		}()
	}

	t.update(func(s *ToolboxSpeedTestState) {
		s.Phase = tbSpeedPhaseConnecting
		s.Progress = 0.05
	})

	target, err := t.prepareTarget(ctx)
	if err != nil {
		code := tbSpeedErrorUnavailable
		if errors.Is(ctx.Err(), context.Canceled) {
			code = tbSpeedErrorCancelled
		} else if err.Error() == tbSpeedErrorBlocked || err.Error() == tbSpeedErrorNoMainland || err.Error() == tbSpeedErrorRoute {
			code = err.Error()
		}
		t.update(func(s *ToolboxSpeedTestState) {
			s.Phase = tbSpeedPhaseDone
			s.Error = code
		})
		return
	}

	t.setupProtocolClients(ctx, target)
	if ctx.Err() != nil {
		t.update(func(s *ToolboxSpeedTestState) {
			s.Phase = tbSpeedPhaseDone
			s.Error = tbSpeedErrorCancelled
		})
		return
	}

	exitIP := target.exitIP
	if exitIP == "" && t.baseURL == "" && t.cfDownBaseURL == "" && t.params.ServerCountry != tbSpeedMainlandCountry {
		exitIP = t.fetchExitIP(ctx)
	}
	t.update(func(s *ToolboxSpeedTestState) {
		s.Server = target.server
		s.ExitIP = exitIP
		s.Phase = tbSpeedPhaseLatency
		s.Progress = 0.08
	})

	// Idle latency (20 probes)
	rtts := make([]float64, 0, tbSpeedLatencyCount)
	latencyCtx, stopLatency := context.WithTimeout(ctx, 15*time.Second)
	defer stopLatency()
	for i := range tbSpeedLatencyCount {
		if ctx.Err() != nil {
			t.update(func(s *ToolboxSpeedTestState) {
				s.Phase = tbSpeedPhaseDone
				s.Error = tbSpeedErrorCancelled
			})
			return
		}
		if latencyCtx.Err() != nil {
			break
		}
		rtt, hdr, status, lErr := t.probeLatencyWithClient(latencyCtx, t.latency, target.latencyURL)
		if lErr == nil && status >= 200 && status < 300 && rtt > 0 {
			rtts = append(rtts, rtt)
			if hdr != nil && target.server != nil && target.server.City == "" {
				if city := hdr.Get("cf-meta-city"); city != "" {
					srvCopy := *target.server
					srvCopy.City = city
					target.server = &srvCopy
					t.update(func(s *ToolboxSpeedTestState) {
						s.Server = &srvCopy
					})
				}
			}
		}
		t.update(func(s *ToolboxSpeedTestState) {
			s.Progress = 0.08 + 0.12*float64(i+1)/float64(tbSpeedLatencyCount)
		})
	}
	latencyTimedOut := errors.Is(latencyCtx.Err(), context.DeadlineExceeded)
	stopLatency()
	if len(rtts) == 0 {
		t.update(func(s *ToolboxSpeedTestState) {
			s.Phase = tbSpeedPhaseDone
			switch {
			case ctx.Err() != nil:
				s.Error = tbSpeedErrorCancelled
			case latencyTimedOut:
				s.Error = tbSpeedErrorTimeout
			default:
				s.Error = tbSpeedErrorBlocked
			}
		})
		return
	}
	jitter := -1.0
	if len(rtts) > 1 {
		jitter = 0
	}
	for i := 1; i < len(rtts); i++ {
		d := rtts[i] - rtts[i-1]
		if d < 0 {
			d = -d
		}
		jitter += d
	}
	if len(rtts) > 1 {
		jitter /= float64(len(rtts) - 1)
	}
	t.update(func(s *ToolboxSpeedTestState) {
		s.Latency = toolboxMedian(rtts)
		s.Jitter = jitter
	})

	// Download phase
	dlLoaded, dlBytes, dlRateLimited := t.measurePhase(ctx, tbSpeedPhaseDownload, target, false)
	if ctx.Err() != nil {
		t.update(func(s *ToolboxSpeedTestState) {
			s.Phase = tbSpeedPhaseDone
			s.Speed = 0
			s.Error = tbSpeedErrorCancelled
		})
		return
	}
	if dlBytes <= 0 || t.snapshot().Download <= 0 {
		errCode := tbSpeedErrorBlocked
		if dlRateLimited {
			errCode = tbSpeedErrorRateLimited
		}
		t.update(func(s *ToolboxSpeedTestState) {
			s.Phase = tbSpeedPhaseDone
			s.Progress = 1.0
			s.Speed = 0
			s.Error = errCode
		})
		return
	}

	// Upload phase
	ulLoaded, _, _ := t.measurePhase(ctx, tbSpeedPhaseUpload, target, true)
	if ctx.Err() != nil {
		t.update(func(s *ToolboxSpeedTestState) {
			s.Phase = tbSpeedPhaseDone
			s.Speed = 0
			s.Error = tbSpeedErrorCancelled
		})
		return
	}

	allLoaded := make([]float64, 0, len(dlLoaded)+len(ulLoaded))
	allLoaded = append(allLoaded, dlLoaded...)
	allLoaded = append(allLoaded, ulLoaded...)
	rpm := 0
	if len(allLoaded) > 0 {
		if med := toolboxMedian(allLoaded); med > 0 {
			rpm = int(60000.0 / med)
		}
	}

	t.update(func(s *ToolboxSpeedTestState) {
		s.Phase = tbSpeedPhaseDone
		s.Progress = 1.0
		s.Speed = 0
		s.Rpm = rpm
		if s.Upload <= 0 {
			s.Error = tbSpeedUploadIncomplete
		}
	})
}

func (t *toolboxSpeedTester) probeOnly(ctx context.Context) {
	defer t.close()
	target, err := t.prepareTarget(ctx)
	if err != nil {
		code := tbSpeedErrorUnavailable
		if err.Error() == tbSpeedErrorBlocked || err.Error() == tbSpeedErrorNoMainland || err.Error() == tbSpeedErrorRoute {
			code = err.Error()
		}
		t.update(func(s *ToolboxSpeedTestState) {
			s.Phase = tbSpeedPhaseDone
			s.Error = code
		})
		return
	}
	exitIP := target.exitIP
	if exitIP == "" && t.baseURL == "" && t.cfDownBaseURL == "" && t.params.ServerCountry != tbSpeedMainlandCountry {
		exitIP = t.fetchExitIP(ctx)
	}
	if target.server != nil && target.server.City == "" && t.params.Provider == "cloudflare" && target.latencyURL != "" {
		if _, hdr, _, lErr := t.probeLatencyWithClient(ctx, t.client, target.latencyURL); lErr == nil && hdr != nil {
			if city := hdr.Get("cf-meta-city"); city != "" {
				srvCopy := *target.server
				srvCopy.City = city
				target.server = &srvCopy
			}
		}
	}
	t.update(func(s *ToolboxSpeedTestState) {
		s.Server = target.server
		s.ExitIP = exitIP
		s.Phase = tbSpeedPhaseDone
	})
}

func beginToolboxSpeedTest() (context.Context, uint64, func()) {
	ctx, cancel := context.WithCancel(context.Background())
	tbSpeedLock.Lock()
	if tbSpeedCancel != nil {
		tbSpeedCancel()
	}
	tbSpeedCancel = cancel
	tbSpeedSerial++
	serial := tbSpeedSerial
	tbSpeedActiveSerial.Store(serial)
	tbSpeedLock.Unlock()
	return ctx, serial, func() {
		tbSpeedLock.Lock()
		if tbSpeedSerial == serial {
			tbSpeedCancel = nil
		}
		tbSpeedLock.Unlock()
		cancel()
		debug.FreeOSMemory()
	}
}

// StartToolboxSpeedTest runs a direct speed test bypassing VPN and streams updates via cb.
func StartToolboxSpeedTest(paramsJson string, cb ToolboxCallback) string {
	var params ToolboxSpeedTestParams
	_ = json.Unmarshal([]byte(paramsJson), &params)
	ctx, serial, finish := beginToolboxSpeedTest()
	defer finish()

	tester := newToolboxSpeedTester(params, true, nil)
	tester.serial = serial
	tester.notify = func(state ToolboxSpeedTestState) {
		toolboxEmit(cb, state)
	}
	tester.run(ctx)
	finalState := tester.snapshot()
	toolboxEmit(cb, finalState)
	data, _ := json.Marshal(finalState)
	return string(data)
}

// CancelToolboxSpeedTest cancels any active toolbox speed test session and invalidates its serial.
func CancelToolboxSpeedTest() bool {
	tbSpeedLock.Lock()
	defer tbSpeedLock.Unlock()
	if tbSpeedCancel != nil {
		tbSpeedCancel()
		tbSpeedCancel = nil
	}
	tbSpeedSerial++
	tbSpeedActiveSerial.Store(tbSpeedSerial)
	return true
}

// StartToolboxSpeedTestAsync runs a proxy-routed speed test in the :bg process.
func (b *BoxInstance) StartToolboxSpeedTestAsync(paramsJson string) bool {
	var params ToolboxSpeedTestParams
	_ = json.Unmarshal([]byte(paramsJson), &params)
	ctx, serial, finish := beginToolboxSpeedTest()
	tester := newToolboxSpeedTester(params, false, b)
	tester.serial = serial
	tester.publishGlobal = true
	initial := tester.snapshot()
	tbSpeedState.Store(&initial)

	go func() {
		defer finish()
		tester.run(ctx)
	}()
	return true
}

// GetToolboxSpeedTestStateJSON returns the latest snapshot for polling from the UI process.
func (b *BoxInstance) GetToolboxSpeedTestStateJSON() string {
	snap := tbSpeedState.Load()
	if snap == nil {
		return "{}"
	}
	data, _ := json.Marshal(snap)
	return string(data)
}

// ProbeToolboxSpeedTest resolves speed test target server metadata without bulk transfer.
func ProbeToolboxSpeedTest(paramsJson string) string {
	var params ToolboxSpeedTestParams
	_ = json.Unmarshal([]byte(paramsJson), &params)
	ctx, cancel := beginToolboxRequest(params.RequestID, 12*time.Second)
	defer cancel()
	tester := newToolboxSpeedTester(params, true, nil)
	tester.probeOnly(ctx)
	data, _ := json.Marshal(tester.snapshot())
	return string(data)
}

// ProbeToolboxSpeedTestJSON resolves speed test target server metadata through the active BoxInstance.
func (b *BoxInstance) ProbeToolboxSpeedTestJSON(paramsJson string) string {
	var params ToolboxSpeedTestParams
	_ = json.Unmarshal([]byte(paramsJson), &params)
	ctx, cancel := beginToolboxRequest(params.RequestID, 12*time.Second)
	defer cancel()
	tester := newToolboxSpeedTester(params, false, b)
	tester.probeOnly(ctx)
	data, _ := json.Marshal(tester.snapshot())
	return string(data)
}

type toolboxSpeedServersParams struct {
	Search        string `json:"search"`
	Direct        *bool  `json:"direct,omitempty"`
	UseSystemDns  bool   `json:"use-system-dns"`
	ServerCountry string `json:"server-country,omitempty"`
	WithStatus    bool   `json:"with-status,omitempty"`
	ServerCity    string `json:"server-city,omitempty"`
	RequestID     string `json:"request-id,omitempty"`
}

func encodeSpeedtestServerList(servers []toolboxSpeedtestNetServer, status string, withStatus bool) string {
	if servers == nil {
		servers = []toolboxSpeedtestNetServer{}
	}
	var result any = servers
	if withStatus {
		result = struct {
			Servers []toolboxSpeedtestNetServer `json:"servers"`
			Status  string                      `json:"status"`
			Count   int                         `json:"count"`
			Usable  int                         `json:"usable"`
		}{Servers: servers, Status: status, Count: len(servers), Usable: len(servers) - countUnavailableServers(servers)}
	}
	data, _ := json.Marshal(result)
	return string(data)
}

func countUnavailableServers(servers []toolboxSpeedtestNetServer) int {
	count := 0
	for _, server := range servers {
		if server.Ready != nil && !*server.Ready {
			count++
		}
	}
	return count
}

func listSpeedtestServersImpl(paramsJson string, box *BoxInstance) string {
	var params toolboxSpeedServersParams
	_ = json.Unmarshal([]byte(paramsJson), &params)
	direct := true
	if params.Direct != nil {
		direct = *params.Direct
	}
	if !direct && (box == nil || box.Box == nil) {
		return encodeSpeedtestServerList(nil, "route-lost", params.WithStatus)
	}
	tester := newToolboxSpeedTester(ToolboxSpeedTestParams{
		Provider:      "speedtest",
		UseSystemDns:  params.UseSystemDns,
		ServerCountry: params.ServerCountry,
		ServerCity:    params.ServerCity,
	}, direct, box)
	defer tester.close()

	ctx, cancel := beginToolboxRequest(params.RequestID, 15*time.Second)
	defer cancel()
	servers, err := tester.speedtestNetCandidates(ctx, params.Search)
	if err != nil {
		status := "unavailable"
		switch {
		case errors.Is(err, context.DeadlineExceeded):
			status = "timeout"
		case err.Error() == tbSpeedErrorNoMainland:
			status = "no-mainland"
		}
		return encodeSpeedtestServerList(nil, status, params.WithStatus)
	}
	nearby := false
	if len(servers) == 0 && params.WithStatus {
		servers = tester.nearbySpeedtestSearch(ctx, params.Search)
		nearby = len(servers) > 0
	}
	tester.probeSpeedtestNetServers(ctx, servers)
	if tester.direct {
		tester.probeSpeedtestServerDownloads(ctx, servers)
		if !params.WithStatus {
			servers = slices.DeleteFunc(servers, func(server toolboxSpeedtestNetServer) bool {
				return server.Ready == nil || !*server.Ready
			})
		}
	}
	if tester.direct {
		sortSpeedtestDirectCandidates(servers)
	} else {
		slices.SortStableFunc(servers, func(a, b toolboxSpeedtestNetServer) int {
			switch {
			case a.Latency == b.Latency:
				return 0
			case a.Latency <= 0:
				return 1
			case b.Latency <= 0:
				return -1
			default:
				return cmp.Compare(a.Latency, b.Latency)
			}
		})
	}
	status := "ok"
	if nearby {
		status = "nearby"
	} else if len(servers) > 0 && countUnavailableServers(servers) == len(servers) {
		status = "unreachable"
	}
	return encodeSpeedtestServerList(servers, status, params.WithStatus)
}

// ListToolboxSpeedTestServers fetches and latency-probes public Speedtest servers directly.
func ListToolboxSpeedTestServers(paramsJson string) string {
	return listSpeedtestServersImpl(paramsJson, nil)
}

// ListToolboxSpeedTestServersJSON fetches and latency-probes Speedtest servers through active BoxInstance.
func (b *BoxInstance) ListToolboxSpeedTestServersJSON(paramsJson string) string {
	return listSpeedtestServersImpl(paramsJson, b)
}

func parseSpeedHost(rawURL string) string {
	u, err := url.Parse(rawURL)
	if err != nil {
		return ""
	}
	return u.Hostname()
}
