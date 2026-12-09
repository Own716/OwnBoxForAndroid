package libcore

import (
	"context"
	"crypto/rand"
	"crypto/tls"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"runtime/debug"
	"slices"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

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

	tbSpeedErrorUnavailable = "unavailable"
	tbSpeedErrorBlocked     = "blocked"
	tbSpeedErrorTimeout     = "timeout"
	tbSpeedErrorCancelled   = "cancelled"

	tbSpeedDownloadBytes = 25_000_000
	tbSpeedUploadBytes   = 16_000_000
	tbSpeedSampleTick    = 200 * time.Millisecond
)

var (
	tbSpeedUploadOnce  sync.Once
	tbSpeedUploadChunk []byte

	tbSpeedLock   sync.Mutex
	tbSpeedCancel context.CancelFunc
	tbSpeedState  atomic.Pointer[ToolboxSpeedTestState]
)

func getTbSpeedUploadChunk() []byte {
	tbSpeedUploadOnce.Do(func() {
		tbSpeedUploadChunk = make([]byte, 64*1024)
		_, _ = rand.Read(tbSpeedUploadChunk)
	})
	return tbSpeedUploadChunk
}

type ToolboxSpeedTestParams struct {
	Provider string `json:"provider"`
	Direct   *bool  `json:"direct,omitempty"`
	Streams  int    `json:"streams"`
	Duration int    `json:"duration"`
}

type ToolboxSpeedServer struct {
	Host    string `json:"host"`
	Country string `json:"country"`
	City    string `json:"city"`
	Colo    string `json:"colo"`
	Sponsor string `json:"sponsor"`
}

type ToolboxSpeedTestState struct {
	Phase           string              `json:"phase"`
	Progress        float64             `json:"progress"`
	Provider        string              `json:"provider"`
	Direct          bool                `json:"direct"`
	Outbound        string              `json:"outbound"`
	ExitIP          string              `json:"exit-ip"`
	Server          *ToolboxSpeedServer `json:"server,omitempty"`
	Speed           float64             `json:"speed"`
	Latency         float64             `json:"latency"`
	Jitter          float64             `json:"jitter"`
	Download        float64             `json:"download"`
	Upload          float64             `json:"upload"`
	DownloadLatency float64             `json:"download-latency"`
	UploadLatency   float64             `json:"upload-latency"`
	Bytes           int64               `json:"bytes"`
	Samples         []float64           `json:"samples,omitempty"`
	Error           string              `json:"error"`
}

type tbSpeedTarget struct {
	latencyURL  string
	downloadURL string
	uploadURL   string
	server      *ToolboxSpeedServer
	exitIP      string
}

type tbSpeedSample struct {
	at    time.Duration
	bytes int64
}

type toolboxSpeedTester struct {
	params  ToolboxSpeedTestParams
	direct  bool
	box     *BoxInstance
	client  *http.Client
	mu      sync.Mutex
	state   ToolboxSpeedTestState
	bytes   atomic.Int64
	notify  func(ToolboxSpeedTestState)
	baseURL string // optional loopback override for unit tests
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
		params.Duration = 8
	}
	params.Duration = min(max(params.Duration, 3), 30)
	return params
}

func newToolboxSpeedTester(params ToolboxSpeedTestParams, direct bool, box *BoxInstance) *toolboxSpeedTester {
	params = normalizeToolboxSpeedParams(params)
	if box == nil || box.Box == nil {
		direct = true
	}
	outboundName := "DIRECT"
	if !direct && box != nil && box.Box != nil {
		if ob := box.Outbound().Default(); ob != nil {
			outboundName = ob.Tag()
		}
	}
	t := &toolboxSpeedTester{
		params: params,
		direct: direct,
		box:    box,
		state: ToolboxSpeedTestState{
			Phase:           tbSpeedPhaseConnecting,
			Provider:        params.Provider,
			Direct:          direct,
			Outbound:        outboundName,
			Latency:         -1,
			DownloadLatency: -1,
			UploadLatency:   -1,
		},
	}
	t.client = t.newHTTPClient(12 * time.Second)
	return t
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

	if !t.direct && t.box != nil && t.box.Box != nil {
		outbound := t.box.Outbound().Default()
		if outbound == nil {
			return nil, errors.New("no default outbound")
		}
		if ip, pErr := netip.ParseAddr(host); pErr == nil {
			return outbound.DialContext(ctx, N.NetworkTCP, M.SocksaddrFrom(ip.Unmap(), uint16(port)))
		}
		if t.box.dnsRouter != nil {
			if addrs, lErr := t.box.dnsRouter.Lookup(ctx, host, adapter.DNSQueryOptions{}); lErr == nil {
				for _, ip := range addrs {
					if ip.IsValid() && !isFakeIPAddr(ip) {
						if conn, dErr := outbound.DialContext(ctx, N.NetworkTCP, M.SocksaddrFrom(ip.Unmap(), uint16(port))); dErr == nil {
							return conn, nil
						}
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
	addrs, rErr := resolveProtectedDirectAddrs(ctx, host, dialer)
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

func (t *toolboxSpeedTester) newHTTPClient(timeout time.Duration) *http.Client {
	tr := &http.Transport{
		DialContext:           t.dialContext,
		TLSClientConfig:       &tls.Config{MinVersion: tls.VersionTLS12},
		ForceAttemptHTTP2:     true,
		MaxIdleConns:          32,
		MaxIdleConnsPerHost:   16,
		IdleConnTimeout:       30 * time.Second,
		TLSHandshakeTimeout:   8 * time.Second,
		ExpectContinueTimeout: 1 * time.Second,
	}
	return &http.Client{Transport: tr, Timeout: timeout}
}

func (t *toolboxSpeedTester) close() {
	if tr, ok := t.client.Transport.(*http.Transport); ok {
		tr.CloseIdleConnections()
	}
}

func (t *toolboxSpeedTester) update(fn func(s *ToolboxSpeedTestState)) {
	t.mu.Lock()
	fn(&t.state)
	t.state.Bytes = t.bytes.Load()
	snap := t.state
	snap.Samples = slices.Clone(t.state.Samples)
	t.mu.Unlock()
	tbSpeedState.Store(&snap)
	if t.notify != nil {
		t.notify(snap)
	}
}

func (t *toolboxSpeedTester) snapshot() ToolboxSpeedTestState {
	t.mu.Lock()
	defer t.mu.Unlock()
	t.state.Bytes = t.bytes.Load()
	snap := t.state
	snap.Samples = slices.Clone(t.state.Samples)
	return snap
}

func (t *toolboxSpeedTester) probeLatencyOnce(ctx context.Context, probeURL string) (float64, http.Header, int, error) {
	reqCtx, cancel := context.WithTimeout(ctx, 6*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(reqCtx, http.MethodGet, probeURL, nil)
	if err != nil {
		return 0, nil, 0, err
	}
	req.Header.Set("User-Agent", "Mozilla/5.0")
	req.Header.Set("Cache-Control", "no-store")
	start := time.Now()
	resp, err := t.client.Do(req)
	if err != nil {
		return 0, nil, 0, err
	}
	_, _ = io.Copy(io.Discard, io.LimitReader(resp.Body, 4096))
	_ = resp.Body.Close()
	return float64(time.Since(start).Microseconds()) / 1000.0, resp.Header, resp.StatusCode, nil
}

func (t *toolboxSpeedTester) prepareTarget(ctx context.Context) (*tbSpeedTarget, error) {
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
		return &tbSpeedTarget{
			latencyURL:  latURL,
			downloadURL: cfg.Urls.Large,
			uploadURL:   cfg.Urls.Upload,
			server:      &ToolboxSpeedServer{Host: cfg.TestEndpoint, Sponsor: "Apple CDN"},
		}, nil

	case "speedtest":
		reqCtx, cancel := context.WithTimeout(ctx, 10*time.Second)
		defer cancel()
		req, _ := http.NewRequestWithContext(reqCtx, http.MethodGet, "https://www.speedtest.net/api/js/servers?engine=js&limit=8&https_functional=true", nil)
		req.Header.Set("User-Agent", "Mozilla/5.0")
		resp, err := t.client.Do(req)
		if err != nil {
			return nil, err
		}
		body, _ := io.ReadAll(io.LimitReader(resp.Body, 256*1024))
		_ = resp.Body.Close()
		var servers []struct {
			Host    string `json:"host"`
			Name    string `json:"name"`
			Cc      string `json:"cc"`
			Sponsor string `json:"sponsor"`
		}
		if resp.StatusCode != http.StatusOK || json.Unmarshal(body, &servers) != nil || len(servers) == 0 {
			return nil, errors.New(tbSpeedErrorBlocked)
		}
		type candidate struct {
			idx int
			rtt float64
		}
		ch := make(chan candidate, len(servers))
		for i := range servers {
			if i >= 5 {
				break
			}
			go func(idx int, host string) {
				rtt, _, code, pErr := t.probeLatencyOnce(ctx, "https://"+host+"/latency.txt")
				if pErr == nil && code == http.StatusOK {
					ch <- candidate{idx: idx, rtt: rtt}
				} else {
					ch <- candidate{idx: idx, rtt: 1e9}
				}
			}(i, servers[i].Host)
		}
		limit := min(len(servers), 5)
		bestIdx := -1
		bestRtt := 1e8
		for range limit {
			c := <-ch
			if c.rtt < bestRtt {
				bestRtt = c.rtt
				bestIdx = c.idx
			}
		}
		if bestIdx < 0 {
			return nil, errors.New(tbSpeedErrorUnavailable)
		}
		s := servers[bestIdx]
		base := "https://" + s.Host
		return &tbSpeedTarget{
			latencyURL:  base + "/latency.txt",
			downloadURL: base + "/download?size=" + strconv.Itoa(tbSpeedDownloadBytes),
			uploadURL:   base + "/upload",
			server: &ToolboxSpeedServer{
				Host:    s.Host,
				Country: strings.ToUpper(s.Cc),
				City:    s.Name,
				Sponsor: s.Sponsor,
			},
		}, nil

	default:
		latURL := "https://speed.cloudflare.com/__down?bytes=0"
		_, headers, code, err := t.probeLatencyOnce(ctx, latURL)
		if err != nil {
			return nil, err
		}
		if code >= 400 {
			return nil, errors.New(tbSpeedErrorBlocked)
		}
		srv := &ToolboxSpeedServer{
			Host:    "speed.cloudflare.com",
			City:    headers.Get("cf-meta-city"),
			Country: headers.Get("cf-meta-country"),
			Colo:    headers.Get("cf-meta-colo"),
			Sponsor: "Cloudflare",
		}
		exitIP := headers.Get("cf-meta-ip")
		return &tbSpeedTarget{
			latencyURL:  latURL,
			downloadURL: "https://speed.cloudflare.com/__down?bytes=" + strconv.Itoa(tbSpeedDownloadBytes),
			uploadURL:   "https://speed.cloudflare.com/__up",
			server:      srv,
			exitIP:      exitIP,
		}, nil
	}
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
		for _, line := range strings.Split(string(body), "\n") {
			if k, v, ok := strings.Cut(strings.TrimSpace(line), "="); ok && k == "ip" && v != "" {
				return v
			}
		}
	}
	return ""
}

func computeSteadyMbps(samples []tbSpeedSample) float64 {
	if len(samples) < 2 {
		return 0
	}
	startIdx := len(samples) / 4
	if startIdx >= len(samples)-1 {
		startIdx = 0
	}
	first := samples[startIdx]
	last := samples[len(samples)-1]
	dt := last.at.Seconds() - first.at.Seconds()
	if dt <= 0 {
		return 0
	}
	return float64(last.bytes-first.bytes) * 8.0 / dt / 1e6
}

func (t *toolboxSpeedTester) measurePhase(ctx context.Context, phase string, targetURL, latURL string, isUpload bool) {
	dur := time.Duration(t.params.Duration) * time.Second
	phaseCtx, cancel := context.WithTimeout(ctx, dur)
	defer cancel()

	var phaseBytes atomic.Int64
	var wg sync.WaitGroup
	payload := getTbSpeedUploadChunk()

	for range t.params.Streams {
		wg.Add(1)
		go func() {
			defer wg.Done()
			buf := make([]byte, 64*1024)
			for phaseCtx.Err() == nil {
				if isUpload {
					pr, pw := io.Pipe()
					go func() {
						var sent int64
						for sent < tbSpeedUploadBytes && phaseCtx.Err() == nil {
							n, wErr := pw.Write(payload)
							if n > 0 {
								sent += int64(n)
								phaseBytes.Add(int64(n))
								t.bytes.Add(int64(n))
							}
							if wErr != nil {
								break
							}
						}
						_ = pw.Close()
					}()
					req, _ := http.NewRequestWithContext(phaseCtx, http.MethodPost, targetURL, pr)
					req.ContentLength = -1
					resp, err := t.client.Do(req)
					_ = pr.Close()
					if resp != nil {
						_, _ = io.Copy(io.Discard, io.LimitReader(resp.Body, 4096))
						_ = resp.Body.Close()
					}
					if err != nil && phaseCtx.Err() == nil {
						time.Sleep(50 * time.Millisecond)
					}
				} else {
					u := targetURL
					if strings.Contains(u, "?") {
						u += "&r=" + strconv.FormatInt(time.Now().UnixNano(), 10)
					}
					req, _ := http.NewRequestWithContext(phaseCtx, http.MethodGet, u, nil)
					resp, err := t.client.Do(req)
					if err != nil {
						if phaseCtx.Err() == nil {
							time.Sleep(50 * time.Millisecond)
						}
						continue
					}
					for phaseCtx.Err() == nil {
						n, rErr := resp.Body.Read(buf)
						if n > 0 {
							phaseBytes.Add(int64(n))
							t.bytes.Add(int64(n))
						}
						if rErr != nil {
							break
						}
					}
					_ = resp.Body.Close()
				}
			}
		}()
	}

	var loadedMu sync.Mutex
	var loadedLatencies []float64
	loadedDone := make(chan struct{})
	go func() {
		defer close(loadedDone)
		ticker := time.NewTicker(500 * time.Millisecond)
		defer ticker.Stop()
		for {
			select {
			case <-phaseCtx.Done():
				return
			case <-ticker.C:
				rtt, _, _, pErr := t.probeLatencyOnce(phaseCtx, latURL)
				if pErr == nil && rtt > 0 {
					loadedMu.Lock()
					loadedLatencies = append(loadedLatencies, rtt)
					loadedMu.Unlock()
				}
			}
		}
	}()

	start := time.Now()
	samples := make([]tbSpeedSample, 0, int(dur/tbSpeedSampleTick)+4)
	chartSamples := make([]float64, 0, 48)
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

			instMbps := 0.0
			if len(samples) >= 2 {
				prevIdx := max(0, len(samples)-4) // smooth over ~600ms window
				dt := elapsed.Seconds() - samples[prevIdx].at.Seconds()
				if dt > 0 {
					instMbps = float64(nowBytes-samples[prevIdx].bytes) * 8.0 / dt / 1e6
				}
			}
			chartSamples = append(chartSamples, instMbps)
			if len(chartSamples) > 40 {
				chartSamples = chartSamples[len(chartSamples)-40:]
			}

			frac := min(1.0, elapsed.Seconds()/dur.Seconds())
			baseProgress := 0.2
			if isUpload {
				baseProgress = 0.6
			}
			t.update(func(s *ToolboxSpeedTestState) {
				s.Phase = phase
				s.Progress = baseProgress + 0.4*frac
				s.Speed = instMbps
				s.Samples = chartSamples
				if isUpload {
					s.Upload = computeSteadyMbps(samples)
				} else {
					s.Download = computeSteadyMbps(samples)
				}
			})
		}
	}

	cancel()
	wg.Wait()
	<-loadedDone

	samples = append(samples, tbSpeedSample{at: time.Since(start), bytes: phaseBytes.Load()})
	finalMbps := computeSteadyMbps(samples)
	if finalMbps == 0 && len(samples) > 0 {
		dt := samples[len(samples)-1].at.Seconds()
		if dt > 0 {
			finalMbps = float64(samples[len(samples)-1].bytes) * 8.0 / dt / 1e6
		}
	}
	loadedMu.Lock()
	loadedMed := -1.0
	if len(loadedLatencies) > 0 {
		loadedMed = toolboxMedian(loadedLatencies)
	}
	loadedMu.Unlock()

	t.update(func(s *ToolboxSpeedTestState) {
		if isUpload {
			s.Upload = finalMbps
			if loadedMed >= 0 {
				s.UploadLatency = loadedMed
			}
		} else {
			s.Download = finalMbps
			if loadedMed >= 0 {
				s.DownloadLatency = loadedMed
			}
		}
	})
}

func (t *toolboxSpeedTester) run(ctx context.Context) {
	defer t.close()
	t.update(func(s *ToolboxSpeedTestState) {
		s.Phase = tbSpeedPhaseConnecting
		s.Progress = 0.05
	})

	target, err := t.prepareTarget(ctx)
	if err != nil {
		code := tbSpeedErrorUnavailable
		if errors.Is(ctx.Err(), context.Canceled) {
			code = tbSpeedErrorCancelled
		} else if err.Error() == tbSpeedErrorBlocked {
			code = tbSpeedErrorBlocked
		}
		t.update(func(s *ToolboxSpeedTestState) {
			s.Phase = tbSpeedPhaseDone
			s.Error = code
		})
		return
	}

	exitIP := target.exitIP
	if exitIP == "" && t.baseURL == "" {
		exitIP = t.fetchExitIP(ctx)
	}
	t.update(func(s *ToolboxSpeedTestState) {
		s.Server = target.server
		s.ExitIP = exitIP
		s.Phase = tbSpeedPhaseLatency
		s.Progress = 0.10
	})

	// Idle latency (8 probes)
	rtts := make([]float64, 0, 8)
	for i := range 8 {
		if ctx.Err() != nil {
			t.update(func(s *ToolboxSpeedTestState) {
				s.Phase = tbSpeedPhaseDone
				s.Error = tbSpeedErrorCancelled
			})
			return
		}
		rtt, _, _, lErr := t.probeLatencyOnce(ctx, target.latencyURL)
		if lErr == nil && rtt > 0 {
			rtts = append(rtts, rtt)
		}
		t.update(func(s *ToolboxSpeedTestState) {
			s.Progress = 0.10 + 0.10*float64(i+1)/8.0
		})
	}
	var jitter float64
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
	if len(rtts) > 0 {
		t.update(func(s *ToolboxSpeedTestState) {
			s.Latency = toolboxMedian(rtts)
			s.Jitter = jitter
		})
	}

	// Download phase
	t.measurePhase(ctx, tbSpeedPhaseDownload, target.downloadURL, target.latencyURL, false)
	if ctx.Err() != nil {
		t.update(func(s *ToolboxSpeedTestState) {
			s.Phase = tbSpeedPhaseDone
			s.Error = tbSpeedErrorCancelled
		})
		return
	}

	// Upload phase
	t.measurePhase(ctx, tbSpeedPhaseUpload, target.uploadURL, target.latencyURL, true)
	if ctx.Err() != nil {
		t.update(func(s *ToolboxSpeedTestState) {
			s.Phase = tbSpeedPhaseDone
			s.Error = tbSpeedErrorCancelled
		})
		return
	}

	t.update(func(s *ToolboxSpeedTestState) {
		s.Phase = tbSpeedPhaseDone
		s.Progress = 1.0
		s.Speed = 0
	})
}

func beginToolboxSpeedTest() (context.Context, func()) {
	ctx, cancel := context.WithCancel(context.Background())
	tbSpeedLock.Lock()
	if tbSpeedCancel != nil {
		tbSpeedCancel()
	}
	tbSpeedCancel = cancel
	tbSpeedLock.Unlock()
	return ctx, func() {
		tbSpeedLock.Lock()
		tbSpeedCancel = nil
		tbSpeedLock.Unlock()
		cancel()
		debug.FreeOSMemory()
	}
}

// StartToolboxSpeedTest runs a direct speed test bypassing VPN and streams updates via cb.
func StartToolboxSpeedTest(paramsJson string, cb ToolboxCallback) string {
	var params ToolboxSpeedTestParams
	_ = json.Unmarshal([]byte(paramsJson), &params)
	ctx, finish := beginToolboxSpeedTest()
	defer finish()

	tester := newToolboxSpeedTester(params, true, nil)
	tester.notify = func(state ToolboxSpeedTestState) {
		toolboxEmit(cb, state)
	}
	tester.run(ctx)
	finalState := tester.snapshot()
	toolboxEmit(cb, finalState)
	data, _ := json.Marshal(finalState)
	return string(data)
}

// CancelToolboxSpeedTest cancels any active toolbox speed test session.
func CancelToolboxSpeedTest() bool {
	tbSpeedLock.Lock()
	defer tbSpeedLock.Unlock()
	if tbSpeedCancel != nil {
		tbSpeedCancel()
		tbSpeedCancel = nil
	}
	return true
}

// StartToolboxSpeedTestAsync runs a proxy-routed speed test in the :bg process.
func (b *BoxInstance) StartToolboxSpeedTestAsync(paramsJson string) bool {
	var params ToolboxSpeedTestParams
	_ = json.Unmarshal([]byte(paramsJson), &params)
	direct := false
	if params.Direct != nil {
		direct = *params.Direct
	}
	ctx, finish := beginToolboxSpeedTest()
	tester := newToolboxSpeedTester(params, direct, b)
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

// ResolveToolboxSpeedUrl ensures URL parses cleanly (used in tests).
func parseSpeedHost(rawURL string) string {
	u, err := url.Parse(rawURL)
	if err != nil {
		return ""
	}
	return u.Hostname()
}
