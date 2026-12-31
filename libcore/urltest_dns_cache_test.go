package libcore

import (
	"context"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"net/url"
	"strconv"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	customDirect "libcore/protocol/direct"

	"github.com/sagernet/sing-box/adapter"
	C "github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/dns"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing/common/json/badjson"
	"github.com/sagernet/sing/common/json/badoption"
	"github.com/sagernet/sing/service"

	mDNS "github.com/miekg/dns"
)

func newTestDoHServer(t *testing.T, enableH2 bool, delay time.Duration, newConns *atomic.Int32, reqCount *atomic.Int32, onConn func(net.Conn)) (*httptest.Server, uint16) {
	t.Helper()
	srv := httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost || r.Header.Get("Content-Type") != urlTestDoHMimeType {
			http.Error(w, "bad request", http.StatusBadRequest)
			return
		}
		raw, err := io.ReadAll(r.Body)
		if err != nil {
			http.Error(w, err.Error(), http.StatusInternalServerError)
			return
		}
		req := new(mDNS.Msg)
		if err := req.Unpack(raw); err != nil || len(req.Question) != 1 {
			http.Error(w, "invalid dns", http.StatusBadRequest)
			return
		}
		reqCount.Add(1)
		if delay > 0 {
			time.Sleep(delay)
		}
		resp := new(mDNS.Msg)
		resp.SetReply(req)
		resp.Answer = []mDNS.RR{
			&mDNS.A{
				Hdr: mDNS.RR_Header{
					Name:   req.Question[0].Name,
					Rrtype: mDNS.TypeA,
					Class:  mDNS.ClassINET,
					Ttl:    60,
				},
				A: net.ParseIP("93.184.216.34").To4(),
			},
		}
		packed, err := resp.Pack()
		if err != nil {
			http.Error(w, err.Error(), http.StatusInternalServerError)
			return
		}
		w.Header().Set("Content-Type", urlTestDoHMimeType)
		_, _ = w.Write(packed)
	}))
	srv.EnableHTTP2 = enableH2
	srv.Config.ConnState = func(c net.Conn, s http.ConnState) {
		if s == http.StateNew {
			if newConns != nil {
				newConns.Add(1)
			}
			if onConn != nil {
				onConn(c)
			}
		}
	}
	srv.StartTLS()
	t.Cleanup(srv.Close)

	u, err := url.Parse(srv.URL)
	if err != nil {
		t.Fatalf("parse server url: %v", err)
	}
	port, err := strconv.Atoi(u.Port())
	if err != nil {
		t.Fatalf("parse server port: %v", err)
	}
	return srv, uint16(port)
}

func testDoHOptions(port uint16) option.RemoteHTTPSDNSServerOptions {
	return option.RemoteHTTPSDNSServerOptions{
		RemoteTLSDNSServerOptions: option.RemoteTLSDNSServerOptions{
			RemoteDNSServerOptions: option.RemoteDNSServerOptions{
				DNSServerAddressOptions: option.DNSServerAddressOptions{
					Server:     "127.0.0.1",
					ServerPort: port,
				},
			},
			OutboundTLSOptionsContainer: option.OutboundTLSOptionsContainer{
				TLS: &option.OutboundTLSOptions{
					Enabled:  true,
					Insecure: true,
				},
			},
		},
		Path: "/dns-query",
	}
}

func TestURLTestSharedDoHReusesConnectionAndDeduplicatesConcurrent(t *testing.T) {
	ResetUrlTestDNSCache()
	t.Cleanup(ResetUrlTestDNSCache)

	var newConns, reqCount atomic.Int32
	srv, port := newTestDoHServer(t, true, 30*time.Millisecond, &newConns, &reqCount, nil)
	prevDialer := testURLTestDoHDialerOverride
	testURLTestDoHDialerOverride = func(ctx context.Context, network, _ string) (net.Conn, error) {
		return (&net.Dialer{Timeout: 3 * time.Second}).DialContext(ctx, network, srv.Listener.Addr().String())
	}
	t.Cleanup(func() { testURLTestDoHDialerOverride = prevDialer })

	opts := testDoHOptions(port)
	info := &urlTestDNSInfo{}

	// 10 distinct hostnames across 10 separate URLTest transport instances must reuse 1 TCP/TLS connection.
	for i := 0; i < 10; i++ {
		tr := newURLTestCachedDNSTransport(context.Background(), C.DNSTypeHTTPS, opts, &stubDNSTransport{tag: "dns-direct"}, info)
		q := makeQuery("node-"+strconv.Itoa(i)+".example", mDNS.TypeA)
		q.Id = uint16(100 + i)
		resp, err := tr.Exchange(context.Background(), q)
		if err != nil {
			t.Fatalf("query %d failed: %v", i, err)
		}
		if resp.Id != q.Id || len(resp.Answer) != 1 {
			t.Fatalf("query %d unexpected resp id=%d answers=%d", i, resp.Id, len(resp.Answer))
		}
	}
	if reqCount.Load() != 10 {
		t.Fatalf("expected 10 upstream DoH requests for 10 distinct hosts, got %d", reqCount.Load())
	}
	if newConns.Load() != 1 {
		t.Fatalf("expected 1 reused TCP/TLS connection across 10 URLTest boxes, got %d", newConns.Load())
	}

	// 5 concurrent queries for the same hostname must coalesce into 1 upstream request.
	before := reqCount.Load()
	var wg sync.WaitGroup
	errs := make(chan error, 5)
	for i := 0; i < 5; i++ {
		wg.Add(1)
		go func(idx int) {
			defer wg.Done()
			tr := newURLTestCachedDNSTransport(context.Background(), C.DNSTypeHTTPS, opts, &stubDNSTransport{tag: "dns-direct"}, info)
			q := makeQuery("shared.example", mDNS.TypeA)
			q.Id = uint16(200 + idx)
			resp, err := tr.Exchange(context.Background(), q)
			if err != nil {
				errs <- err
				return
			}
			if resp.Id != q.Id || len(resp.Answer) != 1 {
				errs <- mDNS.ErrId
			}
		}(i)
	}
	wg.Wait()
	close(errs)
	for err := range errs {
		t.Fatalf("concurrent query error: %v", err)
	}
	if delta := reqCount.Load() - before; delta != 1 {
		t.Fatalf("expected singleflight to emit 1 DoH request for 5 concurrent waiters, got %d", delta)
	}

	// ResetUrlTestDNSCache() invalidates cached entries so next query hits upstream again.
	beforeReset := reqCount.Load()
	ResetUrlTestDNSCache()
	tr := newURLTestCachedDNSTransport(context.Background(), C.DNSTypeHTTPS, opts, &stubDNSTransport{tag: "dns-direct"}, info)
	if _, err := tr.Exchange(context.Background(), makeQuery("node-0.example", mDNS.TypeA)); err != nil {
		t.Fatalf("post-reset query failed: %v", err)
	}
	if reqCount.Load() != beforeReset+1 {
		t.Fatalf("expected ResetUrlTestDNSCache to force fresh lookup, before=%d after=%d", beforeReset, reqCount.Load())
	}
}

func TestURLTestSharedDoHRetriesStaleIdleConnection(t *testing.T) {
	ResetUrlTestDNSCache()
	t.Cleanup(ResetUrlTestDNSCache)

	var connMu sync.Mutex
	var serverConns []net.Conn
	var newConns, reqCount atomic.Int32
	srv, port := newTestDoHServer(t, false, 0, &newConns, &reqCount, func(c net.Conn) {
		connMu.Lock()
		serverConns = append(serverConns, c)
		connMu.Unlock()
	})
	prevDialer := testURLTestDoHDialerOverride
	testURLTestDoHDialerOverride = func(ctx context.Context, network, _ string) (net.Conn, error) {
		return (&net.Dialer{Timeout: 3 * time.Second}).DialContext(ctx, network, srv.Listener.Addr().String())
	}
	t.Cleanup(func() { testURLTestDoHDialerOverride = prevDialer })

	opts := testDoHOptions(port)
	tr := newURLTestCachedDNSTransport(context.Background(), C.DNSTypeHTTPS, opts, &stubDNSTransport{tag: "dns-direct"}, &urlTestDNSInfo{})
	if _, err := tr.Exchange(context.Background(), makeQuery("first.example", mDNS.TypeA)); err != nil {
		t.Fatalf("first query failed: %v", err)
	}
	// Give client transport a moment to return conn to idle pool, then close server side.
	time.Sleep(20 * time.Millisecond)
	connMu.Lock()
	for _, c := range serverConns {
		_ = c.Close()
	}
	connMu.Unlock()
	time.Sleep(20 * time.Millisecond)

	if _, err := tr.Exchange(context.Background(), makeQuery("second.example", mDNS.TypeA)); err != nil {
		t.Fatalf("expected stale idle connection retry to succeed, got %v", err)
	}
	if reqCount.Load() != 2 {
		t.Fatalf("expected 2 total upstream requests, got %d", reqCount.Load())
	}
}

func TestURLTestDNSCacheRespectsIPv6PolicyScopeAndTTL(t *testing.T) {
	ResetUrlTestDNSCache()
	t.Cleanup(ResetUrlTestDNSCache)
	t.Cleanup(resetDirectIPv6TestState)

	// Verify bootstrap extraction from HostsDNSServerOptions.
	predefined := new(badjson.TypedMap[string, badoption.Listable[netip.Addr]])
	predefined.Put("DNS.AliDNS.com.", badoption.Listable[netip.Addr]{netip.MustParseAddr("223.5.5.5")})
	hosts := extractURLTestBootstrapHosts(&option.DNSOptions{
		RawDNSOptions: option.RawDNSOptions{
			Servers: []option.DNSServerOptions{
				{
					Type:    C.DNSTypeHosts,
					Tag:     "dns-hosts",
					Options: &option.HostsDNSServerOptions{Predefined: predefined},
				},
			},
		},
	})
	if got := hosts["dns.alidns.com"]; len(got) != 1 || got[0].String() != "223.5.5.5" {
		t.Fatalf("unexpected bootstrap hosts: %+v", hosts)
	}

	// Verify TTL clamping and refusal to cache NXDOMAIN / empty answers.
	if _, ok := computeURLTestCacheTTL(&mDNS.Msg{MsgHdr: mDNS.MsgHdr{Rcode: mDNS.RcodeNameError}}); ok {
		t.Fatal("must not cache NXDOMAIN")
	}
	if _, ok := computeURLTestCacheTTL(&mDNS.Msg{MsgHdr: mDNS.MsgHdr{Rcode: mDNS.RcodeSuccess}}); ok {
		t.Fatal("must not cache empty answers")
	}
	shortTTL, ok := computeURLTestCacheTTL(&mDNS.Msg{
		MsgHdr: mDNS.MsgHdr{Rcode: mDNS.RcodeSuccess},
		Answer: []mDNS.RR{&mDNS.A{Hdr: mDNS.RR_Header{Name: "a.", Rrtype: mDNS.TypeA, Class: mDNS.ClassINET, Ttl: 1}, A: net.ParseIP("1.1.1.1").To4()}},
	})
	if !ok || shortTTL != urlTestDNSCacheMinTTL {
		t.Fatalf("expected min TTL %v, got %v ok=%v", urlTestDNSCacheMinTTL, shortTTL, ok)
	}
	longTTL, ok := computeURLTestCacheTTL(&mDNS.Msg{
		MsgHdr: mDNS.MsgHdr{Rcode: mDNS.RcodeSuccess},
		Answer: []mDNS.RR{&mDNS.A{Hdr: mDNS.RR_Header{Name: "a.", Rrtype: mDNS.TypeA, Class: mDNS.ClassINET, Ttl: 3600}, A: net.ParseIP("1.1.1.1").To4()}},
	})
	if !ok || longTTL != urlTestDNSCacheMaxTTL {
		t.Fatalf("expected max TTL %v, got %v ok=%v", urlTestDNSCacheMaxTTL, longTTL, ok)
	}

	// Verify registerDirectGuardedTransport only caches dns-direct when urlTestDNSContext is present.
	reg := dns.NewTransportRegistry()
	registerDirectGuardedTransport[option.RemoteDNSServerOptions](reg, C.DNSTypeUDP, func(ctx context.Context, logger log.ContextLogger, tag string, options option.RemoteDNSServerOptions) (adapter.DNSTransport, error) {
		return &stubDNSTransport{tag: tag}, nil
	})
	urlTestCtx := service.ContextWith(withURLTestDNSContext(context.Background(), nil), customDirect.NewPolicy(customDirect.IPv6ModeDisable, "prefer_ipv4", false))
	directURLTest, err := reg.CreateDNSTransport(urlTestCtx, nil, "dns-direct", C.DNSTypeUDP, &option.RemoteDNSServerOptions{})
	if err != nil {
		t.Fatalf("create urltest dns-direct: %v", err)
	}
	guard, ok := directURLTest.(*directIPv6GuardTransport)
	if !ok {
		t.Fatalf("expected directIPv6GuardTransport wrapper, got %T", directURLTest)
	}
	if _, ok := guard.DNSTransport.(*urlTestCachedDNSTransport); !ok {
		t.Fatalf("expected inner urlTestCachedDNSTransport for URLTest dns-direct, got %T", guard.DNSTransport)
	}
	// Outer IPv6 guard must still suppress AAAA without hitting inner cache/upstream.
	resp6, err := guard.Exchange(urlTestCtx, makeQuery("example.com", mDNS.TypeAAAA))
	if err != nil || resp6.Rcode != mDNS.RcodeSuccess || len(resp6.Answer) != 0 {
		t.Fatalf("expected AAAA suppressed by outer guard, resp=%v err=%v", resp6, err)
	}
	// dns-sub-* must NOT be wrapped.
	subTr, err := reg.CreateDNSTransport(urlTestCtx, nil, "dns-sub-1", C.DNSTypeUDP, &option.RemoteDNSServerOptions{})
	if err != nil {
		t.Fatalf("create dns-sub-1: %v", err)
	}
	if _, ok := subTr.(*stubDNSTransport); !ok {
		t.Fatalf("expected unwrapped stubDNSTransport for dns-sub-1, got %T", subTr)
	}
	// Non-URLTest context (main VPN) must NOT be wrapped with urlTestCachedDNSTransport.
	mainTr, err := reg.CreateDNSTransport(context.Background(), nil, "dns-direct", C.DNSTypeUDP, &option.RemoteDNSServerOptions{})
	if err != nil {
		t.Fatalf("create main dns-direct: %v", err)
	}
	mainGuard := mainTr.(*directIPv6GuardTransport)
	if _, ok := mainGuard.DNSTransport.(*urlTestCachedDNSTransport); ok {
		t.Fatal("main VPN dns-direct must NOT use urlTestCachedDNSTransport")
	}
}
