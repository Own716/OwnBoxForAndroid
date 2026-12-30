package libcore

import (
	"bytes"
	"context"
	"crypto/tls"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"sort"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	customDirect "libcore/protocol/direct"

	"github.com/sagernet/sing-box/adapter"
	C "github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing/service"

	mDNS "github.com/miekg/dns"
	"golang.org/x/net/http2"
)

const (
	urlTestDNSCacheMinTTL     = 5 * time.Second
	urlTestDNSCacheMaxTTL     = 120 * time.Second
	urlTestDNSCacheMaxEntries = 512
	urlTestDNSInFlightTimeout = 5 * time.Second
	urlTestDoHMimeType        = "application/dns-message"
	urlTestDoHMaxResponseSize = 65536
)

type urlTestDNSContextKey struct{}

type urlTestDNSInfo struct {
	bootstrapHosts map[string][]netip.Addr
}

func withURLTestDNSContext(ctx context.Context, bootstrapHosts map[string][]netip.Addr) context.Context {
	return context.WithValue(ctx, urlTestDNSContextKey{}, &urlTestDNSInfo{
		bootstrapHosts: bootstrapHosts,
	})
}

func urlTestDNSFromContext(ctx context.Context) *urlTestDNSInfo {
	if ctx == nil {
		return nil
	}
	info, _ := ctx.Value(urlTestDNSContextKey{}).(*urlTestDNSInfo)
	return info
}

func extractURLTestBootstrapHosts(dnsOptions *option.DNSOptions) map[string][]netip.Addr {
	if dnsOptions == nil || len(dnsOptions.Servers) == 0 {
		return nil
	}
	var out map[string][]netip.Addr
	for _, server := range dnsOptions.Servers {
		if server.Type != C.DNSTypeHosts {
			continue
		}
		opts, ok := server.Options.(*option.HostsDNSServerOptions)
		if !ok || opts == nil || opts.Predefined == nil {
			continue
		}
		for _, entry := range opts.Predefined.Entries() {
			host := strings.ToLower(strings.TrimSuffix(strings.TrimSpace(entry.Key), "."))
			if host == "" || len(entry.Value) == 0 {
				continue
			}
			var addrs []netip.Addr
			for _, addr := range entry.Value {
				if addr.IsValid() {
					addrs = append(addrs, addr.Unmap())
				}
			}
			if len(addrs) == 0 {
				continue
			}
			if out == nil {
				out = make(map[string][]netip.Addr)
			}
			out[host] = append(out[host], addrs...)
		}
	}
	return out
}

type urlTestDNSCacheKey struct {
	netGen      uint64
	upstreamKey string
	qname       string
	qtype       uint16
}

type urlTestDNSCacheEntry struct {
	msg       *mDNS.Msg
	storedAt  time.Time
	expiresAt time.Time
}

type urlTestDNSInFlight struct {
	done chan struct{}
	msg  *mDNS.Msg
	err  error
}

type urlTestSharedDoHClient struct {
	endpointURL string
	hostHeader  string
	headers     http.Header
	dialIPs     []netip.Addr
	transport   *http.Transport
	client      *http.Client
}

var (
	urlTestDNSNetGen atomic.Uint64

	urlTestDNSCacheMu       sync.Mutex
	urlTestDNSCacheEntries  = make(map[urlTestDNSCacheKey]*urlTestDNSCacheEntry)
	urlTestDNSCacheInFlight = make(map[urlTestDNSCacheKey]*urlTestDNSInFlight)

	urlTestDoHPoolMu sync.Mutex
	urlTestDoHPool   = make(map[string]*urlTestSharedDoHClient)

	// Optional test hook to allow unit tests to dial local httptest TLS servers without Android VpnService.
	testURLTestDoHDialerOverride func(ctx context.Context, network, addr string) (net.Conn, error)
)

// ResetUrlTestDNSCache invalidates all cached URLTest direct DNS answers and closes idle
// connections on the shared URLTest DoH pool (called on network switches and manual resets).
func ResetUrlTestDNSCache() {
	urlTestDNSNetGen.Add(1)

	urlTestDNSCacheMu.Lock()
	urlTestDNSCacheEntries = make(map[urlTestDNSCacheKey]*urlTestDNSCacheEntry)
	urlTestDNSCacheMu.Unlock()

	urlTestDoHPoolMu.Lock()
	oldPool := urlTestDoHPool
	urlTestDoHPool = make(map[string]*urlTestSharedDoHClient)
	urlTestDoHPoolMu.Unlock()

	for _, c := range oldPool {
		if c != nil && c.transport != nil {
			c.transport.CloseIdleConnections()
		}
	}
}

func makeURLTestDNSCacheKey(netGen uint64, upstreamKey string, message *mDNS.Msg) (urlTestDNSCacheKey, bool) {
	if message == nil || len(message.Question) != 1 {
		return urlTestDNSCacheKey{}, false
	}
	q := message.Question[0]
	if q.Qclass != mDNS.ClassINET {
		return urlTestDNSCacheKey{}, false
	}
	name := strings.ToLower(mDNS.Fqdn(q.Name))
	return urlTestDNSCacheKey{
		netGen:      netGen,
		upstreamKey: upstreamKey,
		qname:       name,
		qtype:       q.Qtype,
	}, true
}

func cloneDNSMessageWithTTL(entry *urlTestDNSCacheEntry, queryID uint16, now time.Time) *mDNS.Msg {
	out := entry.msg.Copy()
	out.Id = queryID
	elapsed := uint32(now.Sub(entry.storedAt) / time.Second)
	if elapsed == 0 {
		return out
	}
	decrement := func(rrs []mDNS.RR) {
		for _, rr := range rrs {
			h := rr.Header()
			if h == nil || h.Ttl == 0 {
				continue
			}
			if h.Ttl > elapsed {
				h.Ttl -= elapsed
			} else {
				h.Ttl = 1
			}
		}
	}
	decrement(out.Answer)
	decrement(out.Ns)
	decrement(out.Extra)
	return out
}

func lookupURLTestDNSCache(key urlTestDNSCacheKey, queryID uint16, now time.Time) (*mDNS.Msg, bool) {
	urlTestDNSCacheMu.Lock()
	defer urlTestDNSCacheMu.Unlock()
	entry, ok := urlTestDNSCacheEntries[key]
	if !ok {
		return nil, false
	}
	if !now.Before(entry.expiresAt) {
		delete(urlTestDNSCacheEntries, key)
		return nil, false
	}
	return cloneDNSMessageWithTTL(entry, queryID, now), true
}

func computeURLTestCacheTTL(resp *mDNS.Msg) (time.Duration, bool) {
	if resp == nil || resp.Rcode != mDNS.RcodeSuccess || len(resp.Answer) == 0 {
		return 0, false
	}
	var minTTL uint32
	for _, rr := range resp.Answer {
		h := rr.Header()
		if h == nil || h.Ttl == 0 {
			continue
		}
		if minTTL == 0 || h.Ttl < minTTL {
			minTTL = h.Ttl
		}
	}
	if minTTL == 0 {
		return 0, false
	}
	ttl := time.Duration(minTTL) * time.Second
	if ttl < urlTestDNSCacheMinTTL {
		ttl = urlTestDNSCacheMinTTL
	} else if ttl > urlTestDNSCacheMaxTTL {
		ttl = urlTestDNSCacheMaxTTL
	}
	return ttl, true
}

func storeURLTestDNSCache(key urlTestDNSCacheKey, resp *mDNS.Msg, now time.Time) {
	if urlTestDNSNetGen.Load() != key.netGen {
		return
	}
	ttl, ok := computeURLTestCacheTTL(resp)
	if !ok {
		return
	}
	stored := resp.Copy()
	stored.Id = 0

	urlTestDNSCacheMu.Lock()
	defer urlTestDNSCacheMu.Unlock()
	if urlTestDNSNetGen.Load() != key.netGen {
		return
	}
	if len(urlTestDNSCacheEntries) >= urlTestDNSCacheMaxEntries {
		for k, e := range urlTestDNSCacheEntries {
			if !now.Before(e.expiresAt) {
				delete(urlTestDNSCacheEntries, k)
			}
		}
	}
	if len(urlTestDNSCacheEntries) >= urlTestDNSCacheMaxEntries {
		var oldestKey urlTestDNSCacheKey
		var oldestExp time.Time
		hasOldest := false
		for k, e := range urlTestDNSCacheEntries {
			if !hasOldest || e.expiresAt.Before(oldestExp) {
				oldestKey = k
				oldestExp = e.expiresAt
				hasOldest = true
			}
		}
		if hasOldest {
			delete(urlTestDNSCacheEntries, oldestKey)
		}
	}
	urlTestDNSCacheEntries[key] = &urlTestDNSCacheEntry{
		msg:       stored,
		storedAt:  now,
		expiresAt: now.Add(ttl),
	}
}

func hasStandardDoHTLS(o *option.OutboundTLSOptions) bool {
	if o == nil {
		return true
	}
	return o.Engine == "" &&
		o.MinVersion == "" &&
		o.MaxVersion == "" &&
		len(o.CipherSuites) == 0 &&
		len(o.CurvePreferences) == 0 &&
		len(o.Certificate) == 0 &&
		o.CertificatePath == "" &&
		len(o.CertificateSHA256) == 0 &&
		len(o.CertificatePublicKeySHA256) == 0 &&
		len(o.ClientCertificate) == 0 &&
		o.ClientCertificatePath == "" &&
		len(o.ClientKey) == 0 &&
		o.ClientKeyPath == "" &&
		o.Fragment == "" &&
		o.Spoof == "" &&
		!o.KernelTx &&
		!o.KernelRx &&
		o.HandshakeTimeout == 0 &&
		o.ECH == nil &&
		o.UTLS == nil &&
		o.Reality == nil
}

func formatURLHostPort(host string, port uint16, defaultPort uint16) string {
	if port == 0 || port == defaultPort {
		if strings.Contains(host, ":") && !strings.HasPrefix(host, "[") {
			return "[" + host + "]"
		}
		return host
	}
	return net.JoinHostPort(host, strconv.Itoa(int(port)))
}

func filterDoHBootstrapIPs(candidates []netip.Addr, policy customDirect.Policy) []netip.Addr {
	suppress6 := policy.SuppressAAAA()
	suppress4 := policy.SuppressA()
	var out []netip.Addr
	seen := make(map[netip.Addr]struct{}, len(candidates))
	for _, a := range candidates {
		if !a.IsValid() {
			continue
		}
		u := a.Unmap()
		if u.Is6() && suppress6 {
			continue
		}
		if u.Is4() && suppress4 {
			continue
		}
		if _, dup := seen[u]; dup {
			continue
		}
		seen[u] = struct{}{}
		out = append(out, u)
	}
	return out
}

func getOrCreateURLTestSharedDoH(
	ctx context.Context,
	netGen uint64,
	options option.RemoteHTTPSDNSServerOptions,
	info *urlTestDNSInfo,
) *urlTestSharedDoHClient {
	if len(options.Detour.Parameters) > 0 || (options.Detour.Tag != "" && options.Detour.Tag != "direct" && options.Detour.Tag != "bypass") {
		return nil
	}
	if options.Method != "" && !strings.EqualFold(options.Method, http.MethodPost) {
		return nil
	}
	if !hasStandardDoHTLS(options.TLS) {
		return nil
	}
	serverHost := strings.TrimSpace(options.Server)
	if serverHost == "" {
		return nil
	}
	port := options.ServerPort
	if port == 0 {
		port = 443
	}

	var dialIPs []netip.Addr
	if ip, err := netip.ParseAddr(strings.Trim(serverHost, "[]")); err == nil && ip.IsValid() {
		dialIPs = []netip.Addr{ip.Unmap()}
	} else if info != nil && info.bootstrapHosts != nil {
		lower := strings.ToLower(strings.TrimSuffix(serverHost, "."))
		raw := info.bootstrapHosts[lower]
		if len(raw) > 0 {
			policy := service.FromContext[*customDirect.Policy](ctx).Current()
			dialIPs = filterDoHBootstrapIPs(raw, policy)
		}
	}
	if len(dialIPs) == 0 {
		return nil
	}

	allLoopback := true
	for _, ip := range dialIPs {
		if !ip.IsLoopback() {
			allLoopback = false
			break
		}
	}
	if !allLoopback && intfBox == nil && testURLTestDoHDialerOverride == nil {
		return nil
	}

	headers := options.Headers.Build()
	if headers == nil {
		headers = http.Header{}
	}
	hostHeader := headers.Get("Host")
	headers.Del("Host")

	serverName := serverHost
	disableSNI := false
	insecure := false
	if options.TLS != nil {
		disableSNI = options.TLS.DisableSNI
		insecure = options.TLS.Insecure
		if options.TLS.ServerName != "" {
			serverName = options.TLS.ServerName
		}
	}
	tlsServerName := serverName
	if disableSNI {
		tlsServerName = ""
	}

	destHost := formatURLHostPort(serverName, port, 443)
	if hostHeader != "" {
		destHost = hostHeader
	}
	path := options.Path
	if path == "" {
		path = "/dns-query"
	} else if !strings.HasPrefix(path, "/") {
		path = "/" + path
	}
	endpoint := (&url.URL{
		Scheme: "https",
		Host:   destHost,
		Path:   path,
	}).String()

	ipStrings := make([]string, len(dialIPs))
	for i, ip := range dialIPs {
		ipStrings[i] = ip.String()
	}
	sortedIPs := append([]string(nil), ipStrings...)
	sort.Strings(sortedIPs)

	var headerKeys []string
	for k := range headers {
		headerKeys = append(headerKeys, k)
	}
	sort.Strings(headerKeys)
	var headerParts []string
	for _, k := range headerKeys {
		vals := append([]string(nil), headers.Values(k)...)
		sort.Strings(vals)
		headerParts = append(headerParts, k+"="+strings.Join(vals, ","))
	}

	poolKey := fmt.Sprintf(
		"g=%d|url=%s|ips=%s|port=%d|sni=%s|nosni=%t|insec=%t|host=%s|hdr=%s",
		netGen, endpoint, strings.Join(sortedIPs, ","), port,
		tlsServerName, disableSNI, insecure, hostHeader, strings.Join(headerParts, ";"),
	)

	urlTestDoHPoolMu.Lock()
	defer urlTestDoHPoolMu.Unlock()
	if urlTestDNSNetGen.Load() != netGen {
		return nil
	}
	if existing, ok := urlTestDoHPool[poolKey]; ok {
		return existing
	}

	ipsCopy := append([]netip.Addr(nil), dialIPs...)
	portStr := strconv.Itoa(int(port))
	dialOverride := testURLTestDoHDialerOverride
	tr := &http.Transport{
		DialContext: func(dialCtx context.Context, network, _ string) (net.Conn, error) {
			if dialOverride != nil {
				return dialOverride(dialCtx, network, net.JoinHostPort(ipsCopy[0].String(), portStr))
			}
			var lastErr error
			for _, ip := range ipsCopy {
				var d *net.Dialer
				if ip.IsLoopback() {
					d = &net.Dialer{Timeout: 5 * time.Second}
				} else {
					d = newProtectedDirectDialer(5 * time.Second)
				}
				conn, err := d.DialContext(dialCtx, network, net.JoinHostPort(ip.String(), portStr))
				if err == nil {
					return conn, nil
				}
				lastErr = err
				if dialCtx.Err() != nil {
					return nil, dialCtx.Err()
				}
			}
			return nil, lastErr
		},
		TLSClientConfig: &tls.Config{
			ServerName:         tlsServerName,
			InsecureSkipVerify: insecure,
			NextProtos:         []string{"h2", "http/1.1"},
		},
		ForceAttemptHTTP2:   true,
		DisableKeepAlives:   false,
		MaxIdleConns:        8,
		MaxIdleConnsPerHost: 4,
		IdleConnTimeout:     60 * time.Second,
	}
	_ = http2.ConfigureTransport(tr)

	entry := &urlTestSharedDoHClient{
		endpointURL: endpoint,
		hostHeader:  hostHeader,
		headers:     headers.Clone(),
		dialIPs:     ipsCopy,
		transport:   tr,
		client:      &http.Client{Transport: tr},
	}
	urlTestDoHPool[poolKey] = entry
	return entry
}

func (c *urlTestSharedDoHClient) exchange(ctx context.Context, query *mDNS.Msg) (*mDNS.Msg, error) {
	packedQuery := query.Copy()
	packedQuery.Id = 0
	rawQuery, err := packedQuery.Pack()
	if err != nil {
		return nil, err
	}

	var lastErr error
	for attempt := 0; attempt < 2; attempt++ {
		req, reqErr := http.NewRequestWithContext(ctx, http.MethodPost, c.endpointURL, bytes.NewReader(rawQuery))
		if reqErr != nil {
			return nil, reqErr
		}
		for k, vals := range c.headers {
			for _, v := range vals {
				req.Header.Add(k, v)
			}
		}
		if c.hostHeader != "" {
			req.Host = c.hostHeader
		}
		req.Header.Set("Content-Type", urlTestDoHMimeType)
		req.Header.Set("Accept", urlTestDoHMimeType)

		resp, doErr := c.client.Do(req)
		if doErr != nil {
			lastErr = doErr
			if attempt == 0 && ctx.Err() == nil {
				c.transport.CloseIdleConnections()
				continue
			}
			return nil, doErr
		}
		body, readErr := io.ReadAll(io.LimitReader(resp.Body, urlTestDoHMaxResponseSize+1))
		_ = resp.Body.Close()
		if readErr != nil {
			return nil, readErr
		}
		if len(body) > urlTestDoHMaxResponseSize {
			return nil, fmt.Errorf("DoH response exceeds %d bytes", urlTestDoHMaxResponseSize)
		}
		if resp.StatusCode != http.StatusOK {
			return nil, fmt.Errorf("unexpected DoH HTTP status %d", resp.StatusCode)
		}
		out := new(mDNS.Msg)
		if unpackErr := out.Unpack(body); unpackErr != nil {
			return nil, unpackErr
		}
		out.Id = query.Id
		return out, nil
	}
	return nil, lastErr
}

type urlTestCachedDNSTransport struct {
	adapter.DNSTransport
	upstreamKey string
	sharedDoH   *urlTestSharedDoHClient
}

func newURLTestCachedDNSTransport(
	ctx context.Context,
	transportType string,
	options any,
	inner adapter.DNSTransport,
	info *urlTestDNSInfo,
) adapter.DNSTransport {
	optBytes, _ := json.Marshal(options)
	upstreamKey := transportType + "|" + inner.Tag() + "|" + string(optBytes)
	var sharedDoH *urlTestSharedDoHClient
	if transportType == C.DNSTypeHTTPS {
		switch opts := options.(type) {
		case option.RemoteHTTPSDNSServerOptions:
			sharedDoH = getOrCreateURLTestSharedDoH(ctx, urlTestDNSNetGen.Load(), opts, info)
		case *option.RemoteHTTPSDNSServerOptions:
			if opts != nil {
				sharedDoH = getOrCreateURLTestSharedDoH(ctx, urlTestDNSNetGen.Load(), *opts, info)
			}
		}
	}
	return &urlTestCachedDNSTransport{
		DNSTransport: inner,
		upstreamKey:  upstreamKey,
		sharedDoH:    sharedDoH,
	}
}

func (t *urlTestCachedDNSTransport) exchangeUncached(ctx context.Context, message *mDNS.Msg) (*mDNS.Msg, error) {
	if t.sharedDoH != nil {
		return t.sharedDoH.exchange(ctx, message)
	}
	return t.DNSTransport.Exchange(ctx, message)
}

func (t *urlTestCachedDNSTransport) Exchange(ctx context.Context, message *mDNS.Msg) (*mDNS.Msg, error) {
	gen := urlTestDNSNetGen.Load()
	key, cacheable := makeURLTestDNSCacheKey(gen, t.upstreamKey, message)
	if !cacheable {
		return t.exchangeUncached(ctx, message)
	}
	if hit, ok := lookupURLTestDNSCache(key, message.Id, time.Now()); ok {
		return hit, nil
	}

	urlTestDNSCacheMu.Lock()
	if flight, waiting := urlTestDNSCacheInFlight[key]; waiting {
		urlTestDNSCacheMu.Unlock()
		select {
		case <-flight.done:
			if flight.err == nil && flight.msg != nil {
				out := flight.msg.Copy()
				out.Id = message.Id
				return out, nil
			}
			// If a leader tied to another box was canceled, let a healthy waiter resolve independently.
			if t.sharedDoH == nil && ctx.Err() == nil {
				resp, err := t.DNSTransport.Exchange(ctx, message)
				if err == nil {
					storeURLTestDNSCache(key, resp, time.Now())
				}
				return resp, err
			}
			return nil, flight.err
		case <-ctx.Done():
			return nil, ctx.Err()
		}
	}
	flight := &urlTestDNSInFlight{done: make(chan struct{})}
	urlTestDNSCacheInFlight[key] = flight
	urlTestDNSCacheMu.Unlock()

	var (
		resp *mDNS.Msg
		err  error
	)
	if t.sharedDoH != nil {
		leaderCtx, cancel := context.WithTimeout(context.Background(), urlTestDNSInFlightTimeout)
		resp, err = t.sharedDoH.exchange(leaderCtx, message)
		cancel()
	} else {
		resp, err = t.DNSTransport.Exchange(ctx, message)
	}
	if err == nil && resp != nil {
		flight.msg = resp.Copy()
		storeURLTestDNSCache(key, resp, time.Now())
	} else {
		flight.err = err
	}

	urlTestDNSCacheMu.Lock()
	delete(urlTestDNSCacheInFlight, key)
	close(flight.done)
	urlTestDNSCacheMu.Unlock()

	if err != nil {
		return nil, err
	}
	out := resp.Copy()
	out.Id = message.Id
	return out, nil
}

func (t *urlTestCachedDNSTransport) ExchangeAsync(ctx context.Context, message *mDNS.Msg, callback func(response *mDNS.Msg, err error)) {
	gen := urlTestDNSNetGen.Load()
	if key, cacheable := makeURLTestDNSCacheKey(gen, t.upstreamKey, message); cacheable {
		if hit, ok := lookupURLTestDNSCache(key, message.Id, time.Now()); ok {
			callback(hit, nil)
			return
		}
	}
	go func() {
		resp, err := t.Exchange(ctx, message)
		callback(resp, err)
	}()
}
