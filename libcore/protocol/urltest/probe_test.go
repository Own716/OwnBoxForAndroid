package urltest

import (
	"context"
	"net"
	"net/http"
	"net/http/httptest"
	"sync/atomic"
	"testing"
	"time"

	"github.com/sagernet/sing-box/adapter/outbound"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
)

type probeTestOutbound struct {
	outbound.Adapter
	targetAddr string
	dialDelay  time.Duration
	dials      atomic.Int32
}

func (o *probeTestOutbound) DialContext(ctx context.Context, network string, destination M.Socksaddr) (net.Conn, error) {
	o.dials.Add(1)
	if o.dialDelay > 0 {
		timer := time.NewTimer(o.dialDelay)
		defer timer.Stop()
		select {
		case <-ctx.Done():
			return nil, ctx.Err()
		case <-timer.C:
		}
	}
	var d net.Dialer
	return d.DialContext(ctx, "tcp", o.targetAddr)
}

func (o *probeTestOutbound) ListenPacket(ctx context.Context, destination M.Socksaddr) (net.PacketConn, error) {
	return nil, net.ErrClosed
}

func TestGetFallbackLink(t *testing.T) {
	cfLink := "https://cp.cloudflare.com/generate_204"
	fb1 := GetFallbackLink(cfLink)
	if fb1 != DefaultFallbackURL {
		t.Fatalf("expected %s for cloudflare link, got %s", DefaultFallbackURL, fb1)
	}

	googleLink := "https://www.gstatic.com/generate_204"
	fb2 := GetFallbackLink(googleLink)
	if fb2 != DefaultCFURL {
		t.Fatalf("expected %s for non-cloudflare link, got %s", DefaultCFURL, fb2)
	}
}

func TestProbeOutboundReturnsReusedPass2Latency(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusNoContent)
	}))
	defer srv.Close()

	ob := &probeTestOutbound{
		Adapter:    outbound.NewAdapter("mock", "m1", []string{N.NetworkTCP}, nil),
		targetAddr: srv.Listener.Addr().String(),
		dialDelay:  150 * time.Millisecond,
	}

	delay, err := ProbeOutbound(context.Background(), ob, srv.URL+"/generate_204", 3*time.Second)
	if err != nil {
		t.Fatalf("ProbeOutbound error: %v", err)
	}
	if ob.dials.Load() != 1 {
		t.Fatalf("expected 1 reused connection dial, got %d", ob.dials.Load())
	}
	if delay >= 80 {
		t.Fatalf("expected reused 1-RTT latency (<80ms), got %dms (cold dial was 150ms)", delay)
	}
}

func TestProbeOutboundRetriesPass3WhenPass2NotReused(t *testing.T) {
	var hits atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if hits.Add(1) == 1 {
			w.Header().Set("Connection", "close")
		}
		w.WriteHeader(http.StatusNoContent)
	}))
	defer srv.Close()

	ob := &probeTestOutbound{
		Adapter:    outbound.NewAdapter("mock", "m2", []string{N.NetworkTCP}, nil),
		targetAddr: srv.Listener.Addr().String(),
		dialDelay:  150 * time.Millisecond,
	}

	delay, err := ProbeOutbound(context.Background(), ob, srv.URL+"/generate_204", 3*time.Second)
	if err != nil {
		t.Fatalf("ProbeOutbound error: %v", err)
	}
	if ob.dials.Load() != 2 || hits.Load() != 3 {
		t.Fatalf("expected pass3 retry after non-reused pass2 (dials=2 hits=3), got dials=%d hits=%d", ob.dials.Load(), hits.Load())
	}
	if delay >= 80 {
		t.Fatalf("expected pass3 reused 1-RTT latency (<80ms), got %dms", delay)
	}
}

func TestProbeOutboundSkipsFallbackWhenContextCanceled(t *testing.T) {
	ob := &probeTestOutbound{
		Adapter:    outbound.NewAdapter("mock", "m-cancel", []string{N.NetworkTCP}, nil),
		targetAddr: "127.0.0.1:1",
		dialDelay:  50 * time.Millisecond,
	}
	ctx, cancel := context.WithCancel(context.Background())
	cancel()

	if _, err := ProbeOutbound(ctx, ob, DefaultCFURL, 3*time.Second); err == nil {
		t.Fatalf("expected error on canceled context")
	}
	if dials := ob.dials.Load(); dials > 1 {
		t.Fatalf("expected canceled ProbeOutbound not to dial fallback URL, got %d dials", dials)
	}
}
