package libcore

import (
	"context"
	"net"
	"net/http"
	"net/http/httptest"
	"sync/atomic"
	"testing"
	"time"

	"libcore/protocol/autoselect"
	"libcore/protocol/urltest"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/adapter/outbound"
	box "github.com/sagernet/sing-box"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
	"github.com/sagernet/sing/service"
)

type cacheTestMockOptions struct {
	Target   string `json:"target"`
	DelayMs  int    `json:"delay_ms"`
	Label    string `json:"label"`
}

type cacheTestMockOutbound struct {
	outbound.Adapter
	target  string
	delay   time.Duration
	dials   *atomic.Int32
}

func (o *cacheTestMockOutbound) DialContext(ctx context.Context, network string, destination M.Socksaddr) (net.Conn, error) {
	if o.dials != nil {
		o.dials.Add(1)
	}
	if o.delay > 0 {
		timer := time.NewTimer(o.delay)
		defer timer.Stop()
		select {
		case <-ctx.Done():
			return nil, ctx.Err()
		case <-timer.C:
		}
	}
	var d net.Dialer
	return d.DialContext(ctx, "tcp", o.target)
}

func (o *cacheTestMockOutbound) ListenPacket(ctx context.Context, destination M.Socksaddr) (net.PacketConn, error) {
	return nil, net.ErrClosed
}

func TestUrlTestCacheEvictsOnLeafChangeAndPinGroupOutbound(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusNoContent)
	}))
	defer srv.Close()
	targetAddr := srv.Listener.Addr().String()
	testURL := srv.URL + "/generate_204"

	var fastDials, slowDials atomic.Int32
	outRegistry := nekoboxAndroidOutboundRegistry()
	outbound.Register(outRegistry, "mock-leaf", func(ctx context.Context, router adapter.Router, logger log.ContextLogger, tag string, options cacheTestMockOptions) (adapter.Outbound, error) {
		dials := &fastDials
		if options.Label == "slow" {
			dials = &slowDials
		}
		return &cacheTestMockOutbound{
			Adapter: outbound.NewAdapter("mock-leaf", tag, []string{N.NetworkTCP}, nil),
			target:  options.Target,
			delay:   time.Duration(options.DelayMs) * time.Millisecond,
			dials:   dials,
		}, nil
	})

	ctx := box.Context(
		context.Background(),
		nekoboxAndroidInboundRegistry(),
		outRegistry,
		nekoboxAndroidEndpointRegistry(),
		nekoboxAndroidDNSTransportRegistry(nil),
		nekoboxAndroidServiceRegistry(),
		nekoboxAndroidCertificateProviderRegistry(),
	)
	ctx = service.ContextWithDefaultRegistry(ctx)

	cfg := `{
  "log": { "disabled": true },
  "outbounds": [
    { "type": "mock-leaf", "tag": "fast-leaf", "target": "` + targetAddr + `", "delay_ms": 5, "label": "fast" },
    { "type": "mock-leaf", "tag": "slow-leaf", "target": "` + targetAddr + `", "delay_ms": 40, "label": "slow" },
    {
      "type": "autoselect",
      "tag": "smart",
      "outbounds": ["fast-leaf", "slow-leaf"],
      "url": "` + testURL + `",
      "initial_delays": { "fast-leaf": 120, "slow-leaf": 349 }
    }
  ],
  "route": { "final": "smart" }
}`
	var opts option.Options
	if err := opts.UnmarshalJSONContext(ctx, []byte(cfg)); err != nil {
		t.Fatalf("unmarshal config failed: %v", err)
	}
	b, err := box.New(box.Options{Options: opts, Context: ctx})
	if err != nil {
		t.Fatalf("box.New failed: %v", err)
	}
	defer b.Close()

	inst := &BoxInstance{
		Box:      b,
		probeCtx: context.Background(),
	}

	// First urlTest hits fast-leaf and caches client bound to leafTag="fast-leaf".
	lat1, err := urlTest(context.Background(), inst, testURL, 3000)
	if err != nil {
		t.Fatalf("first urlTest failed: %v", err)
	}
	if lat1 <= 0 || fastDials.Load() != 1 || slowDials.Load() != 0 {
		t.Fatalf("unexpected first test state: lat=%d fastDials=%d slowDials=%d", lat1, fastDials.Load(), slowDials.Load())
	}

	// Second urlTest on the same leaf reuses cached client (no extra dial).
	_, err = urlTest(context.Background(), inst, testURL, 3000)
	if err != nil {
		t.Fatalf("second urlTest failed: %v", err)
	}
	if fastDials.Load() != 1 || slowDials.Load() != 0 {
		t.Fatalf("expected cache reuse on same leaf, got fastDials=%d slowDials=%d", fastDials.Load(), slowDials.Load())
	}

	// Case 1: Leaf changes directly inside AutoSelect (simulating auto-switch without PinGroupOutbound).
	smartOb, ok := b.Outbound().Outbound("smart")
	if !ok {
		t.Fatal("missing smart outbound")
	}
	as, ok := smartOb.(*autoselect.AutoSelect)
	if !ok {
		t.Fatalf("expected *autoselect.AutoSelect, got %T", smartOb)
	}
	if !as.PinOutbound("slow-leaf") {
		t.Fatal("expected as.PinOutbound(slow-leaf) to succeed")
	}

	// urlTest MUST detect leafTag changed from "fast-leaf" to "slow-leaf", evict stale cache, and dial slow-leaf!
	lat3, err := urlTest(context.Background(), inst, testURL, 3000)
	if err != nil {
		t.Fatalf("third urlTest after leaf change failed: %v", err)
	}
	if slowDials.Load() != 1 {
		t.Fatalf("expected stale cache eviction and dial to slow-leaf, got fastDials=%d slowDials=%d", fastDials.Load(), slowDials.Load())
	}
	// Verify measured RTT synced back to smart strategy snapshot.
	snap := as.GroupSnapshot()
	var slowDelay int
	for _, m := range snap.Members {
		if m.Tag == "slow-leaf" {
			slowDelay = m.Delay
		}
	}
	if int32(slowDelay) != lat3 {
		t.Fatalf("expected slow-leaf snapshot delay synced to %d, got %d", lat3, slowDelay)
	}

	// Case 2: PinGroupOutbound clears urlTestClients immediately.
	if !inst.PinGroupOutbound("smart", "fast-leaf") {
		t.Fatal("expected PinGroupOutbound(fast-leaf) to succeed")
	}
	inst.urlTestMu.Lock()
	remainingClients := len(inst.urlTestClients)
	inst.urlTestMu.Unlock()
	if remainingClients != 0 {
		t.Fatalf("expected PinGroupOutbound to reset urlTestClients, got %d remaining", remainingClients)
	}

	// Confirm control token :clear_learned does NOT wipe cached clients.
	if _, err := urlTest(context.Background(), inst, testURL, 3000); err != nil {
		t.Fatalf("fourth urlTest failed: %v", err)
	}
	if !inst.PinGroupOutbound("smart", autoselect.ClearLearnedControlTag) {
		t.Fatal("expected :clear_learned to succeed")
	}
	inst.urlTestMu.Lock()
	afterClearLearned := len(inst.urlTestClients)
	inst.urlTestMu.Unlock()
	if afterClearLearned != 1 {
		t.Fatalf("expected :clear_learned to keep urlTestClients, got %d", afterClearLearned)
	}

	// Confirm StrategyGroupController interface check still passes via resolveStrategyControllerForOutbound.
	if ctrl := resolveStrategyControllerForOutbound(b.Outbound(), smartOb); ctrl == nil {
		t.Fatal("expected resolveStrategyControllerForOutbound to resolve smart controller")
	} else if _, ok := ctrl.(urltest.ExternalLatencyRecorder); !ok {
		t.Fatal("expected smart controller to implement ExternalLatencyRecorder")
	}
}
