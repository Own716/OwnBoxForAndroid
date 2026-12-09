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
	tbSpeedErrorTimeout     = "timeout"
	tbSpeedErrorCancelled   = "cancelled"

	tbSpeedDownloadBytes = 25_000_000
	tbSpeedUploadBytes   = 25_000_000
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

type toolboxSpeedtestNetServer struct {
	Host    string  `json:"host"`
	Name    string  `json:"name"`
	Cc      string  `json:"cc"`
	Sponsor string  `json:"sponsor"`
	Latency float64 `json:"latency"`
}

type ToolboxSpeedTestParams struct {
	Provider     string              `json:"provider"`
	Direct       *bool               `json:"direct,omitempty"`
	Streams      int                 `json:"streams"`
	Duration     int                 `json:"duration"`
	Protocol     string              `json:"protocol"`
	UseSystemDns bool                `json:"use-system-dns"`
	Server       *ToolboxSpeedServer `json:"server,omitempty"`
}

type ToolboxSpeedServer struct {
	Host    string `json:"host"`
	Name    string `json:"name,omitempty"`
	Cc      string `json:"cc,omitempty"`
	Country string `json:"country"`
	City    string `json:"city"`
	Colo    string `json:"colo"`
	Sponsor string `json:"sponsor"`
}

type ToolboxSpeedTestState struct {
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
	DownloadLatency float64             `json:"download-latency"`
	UploadLatency   float64             `json:"upload-latency"`
	Rpm             int                 `json:"rpm"`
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

type tbSpeedUploadReader struct {
	payload   []byte
	offset    int
	remaining int64
	counter   *atomic.Int64
	total     *atomic.Int64
}

func (r *tbSpeedUploadReader) Read(p []byte) (int, error) {
	if r.remaining <= 0 {
		return 0, io.EOF
	}
	toRead := len(p)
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
	if r.counter != nil {
		r.counter.Add(int64(n))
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
	params  ToolboxSpeedTestParams
	direct  bool
	box     *BoxInstance
	client  *http.Client
	load    *http.Client
	closers []func()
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
		params.Duration = 10
	}
	params.Duration = min(max(params.Duration, 3), 30)
	switch strings.ToLower(strings.TrimSpace(params.Protocol)) {
	case tbSpeedProtoH1, "http/1.1":
		params.Protocol = tbSpeedProtoH1
	case tbSpeedProtoH3, "quic", "http/3":
		params.Protocol = tbSpeedProtoH3
	default:
		params.Protocol = tbSpeedProtoH2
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
			Protocol:        params.Protocol,
			Streams:         params.Streams,
			Duration:        params.Duration,
			Direct:          direct,
			Outbound:        outboundName,
			Latency:         -1,
			DownloadLatency: -1,
			UploadLatency:   -1,
		},
	}
	h2Client := t.newH1H2Client(15*time.Second, params.Protocol != tbSpeedProtoH1)
	t.client = h2Client
	t.load = h2Client
	return t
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
			return addrs, nil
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
				return filtered, nil
			}
		}
	}
	dialer := newProtectedDirectDialer(8 * time.Second)
	return resolveProtectedDirectAddrs(ctx, host, dialer)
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
		if addrs, rErr := t.resolveHostAddrs(ctx, host); rErr == nil {
			for _, ip := range addrs {
				if conn, dErr := outbound.DialContext(ctx, N.NetworkTCP, M.SocksaddrFrom(ip.Unmap(), uint16(port))); dErr == nil {
					return conn, nil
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

func (t *toolboxSpeedTester) newH1H2Client(timeout time.Duration, forceH2 bool) *http.Client {
	tr := &http.Transport{
		DialContext:           t.dialContext,
		TLSClientConfig:       &tls.Config{MinVersion: tls.VersionTLS12},
		ForceAttemptHTTP2:     forceH2,
		DisableCompression:    true,
		MaxIdleConns:          32,
		MaxIdleConnsPerHost:   16,
		IdleConnTimeout:       30 * time.Second,
		TLSHandshakeTimeout:   8 * time.Second,
		ExpectContinueTimeout: 1 * time.Second,
	}
	if !forceH2 {
		tr.TLSNextProto = map[string]func(string, *tls.Conn) http.RoundTripper{}
	}
	t.closers = append(t.closers, tr.CloseIdleConnections)
	return &http.Client{Transport: tr, Timeout: timeout}
}

func (t *toolboxSpeedTester) newH3Client(timeout time.Duration) *http.Client {
	tr := &http3.Transport{
		TLSClientConfig: &tls.Config{MinVersion: tls.VersionTLS12},
		QUICConfig: &quic.Config{
			MaxIdleTimeout:     10 * time.Second,
			MaxIncomingStreams: -1,
		},
		Dial: func(ctx context.Context, addr string, tlsCfg *tls.Config, cfg *quic.Config) (*quic.Conn, error) {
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
			if !t.direct && t.box != nil && t.box.Box != nil {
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
	return &http.Client{Transport: tr, Timeout: timeout}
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
	req.Header.Set("User-Agent", "Mozilla/5.0")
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
	listURL := "https://www.speedtest.net/api/js/servers?engine=js&limit=12&https_functional=true"
	if s := strings.TrimSpace(search); s != "" {
		listURL += "&search=" + url.QueryEscape(s)
	}
	reqCtx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	req, _ := http.NewRequestWithContext(reqCtx, http.MethodGet, listURL, nil)
	req.Header.Set("User-Agent", "Mozilla/5.0")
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

func (t *toolboxSpeedTester) probeSpeedtestNetServers(ctx context.Context, servers []toolboxSpeedtestNetServer) {
	var wg sync.WaitGroup
	limit := min(len(servers), 10)
	for i := 0; i < limit; i++ {
		servers[i].Latency = 0
		wg.Add(1)
		go func(srv *toolboxSpeedtestNetServer) {
			defer wg.Done()
			rtt, _, code, err := t.probeLatencyWithClient(ctx, t.client, "https://"+srv.Host+"/latency.txt")
			if err == nil && code == http.StatusOK && rtt > 0 {
				srv.Latency = rtt
			}
		}(&servers[i])
	}
	wg.Wait()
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
			base := "https://" + strings.TrimSpace(sel.Host)
			_, _, code, err := t.probeLatencyWithClient(ctx, t.client, base+"/latency.txt")
			if err != nil {
				return nil, err
			}
			if code != http.StatusOK {
				return nil, errors.New(tbSpeedErrorBlocked)
			}
			city := strings.TrimSpace(sel.City)
			if city == "" {
				city = strings.TrimSpace(sel.Name)
			}
			country := strings.TrimSpace(sel.Country)
			if country == "" {
				country = strings.TrimSpace(sel.Cc)
			}
			return &tbSpeedTarget{
				latencyURL:  base + "/latency.txt",
				downloadURL: base + "/download?size=" + strconv.Itoa(tbSpeedDownloadBytes),
				uploadURL:   base + "/upload",
				server: &ToolboxSpeedServer{
					Host:    sel.Host,
					Country: strings.ToUpper(country),
					City:    city,
					Sponsor: sel.Sponsor,
				},
			}, nil
		}

		servers, err := t.fetchSpeedtestNetServers(ctx, "")
		if err != nil {
			return nil, err
		}
		t.probeSpeedtestNetServers(ctx, servers)
		bestIdx := -1
		for i, s := range servers {
			if s.Latency > 0 && (bestIdx < 0 || s.Latency < servers[bestIdx].Latency) {
				bestIdx = i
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
		_, headers, code, err := t.probeLatencyWithClient(ctx, t.client, latURL)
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

func (t *toolboxSpeedTester) setupLoadProtocol(ctx context.Context, target *tbSpeedTarget) {
	desired := t.params.Protocol
	if t.baseURL != "" || desired == tbSpeedProtoH1 {
		t.load = t.newH1H2Client(15*time.Second, false)
		return
	}
	if desired == tbSpeedProtoH3 {
		h3c := t.newH3Client(15 * time.Second)
		if _, _, code, err := t.probeLatencyWithClient(ctx, h3c, target.latencyURL); err == nil && code < 400 {
			t.load = h3c
			t.update(func(s *ToolboxSpeedTestState) {
				s.Protocol = tbSpeedProtoH3
				s.Fallback = false
			})
			return
		}
		// Fall back cleanly to HTTP/2
		t.update(func(s *ToolboxSpeedTestState) {
			s.Protocol = tbSpeedProtoH2
			s.Fallback = true
		})
	}
	t.load = t.newH1H2Client(15*time.Second, true)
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

func (t *toolboxSpeedTester) measurePhase(ctx context.Context, phase string, targetURL, latURL string, isUpload bool) []float64 {
	dur := time.Duration(t.params.Duration) * time.Second
	phaseCtx, cancel := context.WithTimeout(ctx, dur)
	defer cancel()

	var phaseBytes atomic.Int64
	var wg sync.WaitGroup
	payload := getTbSpeedUploadChunk()
	client := t.load

	for range t.params.Streams {
		wg.Add(1)
		go func() {
			defer wg.Done()
			buf := make([]byte, 64*1024)
			for phaseCtx.Err() == nil {
				if isUpload {
					body := &tbSpeedUploadReader{
						payload:   payload,
						remaining: tbSpeedUploadBytes,
						counter:   &phaseBytes,
						total:     &t.bytes,
					}
					req, _ := http.NewRequestWithContext(phaseCtx, http.MethodPost, targetURL, body)
					req.ContentLength = tbSpeedUploadBytes
					req.Header.Set("Content-Type", "application/octet-stream")
					resp, err := client.Do(req)
					if resp != nil {
						_, _ = io.Copy(io.Discard, io.LimitReader(resp.Body, 4096))
						_ = resp.Body.Close()
					}
					if err != nil && phaseCtx.Err() == nil {
						time.Sleep(100 * time.Millisecond)
					}
				} else {
					u := targetURL
					if strings.Contains(u, "?") {
						u += "&r=" + strconv.FormatInt(time.Now().UnixNano(), 10)
					}
					req, _ := http.NewRequestWithContext(phaseCtx, http.MethodGet, u, nil)
					resp, err := client.Do(req)
					if err != nil {
						if phaseCtx.Err() == nil {
							time.Sleep(100 * time.Millisecond)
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
		ticker := time.NewTicker(400 * time.Millisecond)
		defer ticker.Stop()
		for {
			select {
			case <-phaseCtx.Done():
				return
			case <-ticker.C:
				rtt, _, _, pErr := t.probeLatencyWithClient(phaseCtx, t.client, latURL)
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
				prevIdx := max(0, len(samples)-4)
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
	loadedCopy := slices.Clone(loadedLatencies)
	loadedMu.Unlock()

	loadedMed := -1.0
	if len(loadedCopy) > 0 {
		loadedMed = toolboxMedian(loadedCopy)
	}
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
	return loadedCopy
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

	t.setupLoadProtocol(ctx, target)
	if ctx.Err() != nil {
		t.update(func(s *ToolboxSpeedTestState) {
			s.Phase = tbSpeedPhaseDone
			s.Error = tbSpeedErrorCancelled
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

	// Idle latency (12 probes)
	rtts := make([]float64, 0, 12)
	for i := range 12 {
		if ctx.Err() != nil {
			t.update(func(s *ToolboxSpeedTestState) {
				s.Phase = tbSpeedPhaseDone
				s.Error = tbSpeedErrorCancelled
			})
			return
		}
		rtt, _, _, lErr := t.probeLatencyWithClient(ctx, t.client, target.latencyURL)
		if lErr == nil && rtt > 0 {
			rtts = append(rtts, rtt)
		}
		t.update(func(s *ToolboxSpeedTestState) {
			s.Progress = 0.10 + 0.10*float64(i+1)/12.0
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
	dlLoaded := t.measurePhase(ctx, tbSpeedPhaseDownload, target.downloadURL, target.latencyURL, false)
	if ctx.Err() != nil {
		t.update(func(s *ToolboxSpeedTestState) {
			s.Phase = tbSpeedPhaseDone
			s.Error = tbSpeedErrorCancelled
		})
		return
	}

	// Upload phase
	ulLoaded := t.measurePhase(ctx, tbSpeedPhaseUpload, target.uploadURL, target.latencyURL, true)
	if ctx.Err() != nil {
		t.update(func(s *ToolboxSpeedTestState) {
			s.Phase = tbSpeedPhaseDone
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

type toolboxSpeedServersParams struct {
	Search string `json:"search"`
	Direct *bool  `json:"direct,omitempty"`
}

func listSpeedtestServersImpl(paramsJson string, box *BoxInstance) string {
	var params toolboxSpeedServersParams
	_ = json.Unmarshal([]byte(paramsJson), &params)
	direct := true
	if params.Direct != nil {
		direct = *params.Direct
	}
	if box == nil || box.Box == nil {
		direct = true
	}
	tester := newToolboxSpeedTester(ToolboxSpeedTestParams{Provider: "speedtest"}, direct, box)
	defer tester.close()

	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	servers, err := tester.fetchSpeedtestNetServers(ctx, params.Search)
	if err != nil {
		return "[]"
	}
	tester.probeSpeedtestNetServers(ctx, servers)
	slices.SortStableFunc(servers, func(a, b toolboxSpeedtestNetServer) int {
		switch {
		case a.Latency == b.Latency:
			return 0
		case a.Latency <= 0:
			return 1
		case b.Latency <= 0:
			return -1
		case a.Latency < b.Latency:
			return -1
		default:
			return 1
		}
	})
	data, _ := json.Marshal(servers)
	return string(data)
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
