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

	box "github.com/sagernet/sing-box"
	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/adapter/outbound"
	singUrltest "github.com/sagernet/sing-box/common/urltest"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
	"github.com/sagernet/sing/service"
)

type cacheTestMockOptions struct {
	Target  string `json:"target"`
	DelayMs int    `json:"delay_ms"`
	Label   string `json:"label"`
}

type cacheTestMockOutbound struct {
	outbound.Adapter
	target string
	delay  time.Duration
	dials  *atomic.Int32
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

func newCacheTestContext(outRegistry *outbound.Registry, history *singUrltest.HistoryStorage) context.Context {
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
	if history != nil {
		ctx = service.ContextWithPtr(ctx, history)
	}
	return ctx
}

func snapshotMember(snap urltest.GroupSnapshot, tag string) (urltest.MemberSnapshot, bool) {
	for _, m := range snap.Members {
		if m.Tag == tag {
			return m, true
		}
	}
	return urltest.MemberSnapshot{}, false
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

	history := singUrltest.NewHistoryStorage()
	ctx := newCacheTestContext(outRegistry, history)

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

	smartOb, ok := b.Outbound().Outbound("smart")
	if !ok {
		t.Fatal("missing smart outbound")
	}
	as, ok := smartOb.(*autoselect.AutoSelect)
	if !ok {
		t.Fatalf("expected *autoselect.AutoSelect, got %T", smartOb)
	}
	beforeSnap := as.GroupSnapshot()
	fastBefore, ok := snapshotMember(beforeSnap, "fast-leaf")
	if !ok || fastBefore.Delay != 120 {
		t.Fatalf("unexpected initial fast-leaf snapshot: %+v (ok=%v)", fastBefore, ok)
	}
	slowBefore, ok := snapshotMember(beforeSnap, "slow-leaf")
	if !ok || slowBefore.Delay != 349 {
		t.Fatalf("unexpected initial slow-leaf snapshot: %+v (ok=%v)", slowBefore, ok)
	}
	fastHistBefore := history.LoadURLTestHistory("fast-leaf")
	slowHistBefore := history.LoadURLTestHistory("slow-leaf")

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
	if !as.PinOutbound("slow-leaf") {
		t.Fatal("expected as.PinOutbound(slow-leaf) to succeed")
	}

	// urlTest MUST detect leafTag changed from "fast-leaf" to "slow-leaf", evict stale cache, and dial slow-leaf!
	lat3, err := urlTest(context.Background(), inst, testURL, 3000)
	if err != nil {
		t.Fatalf("third urlTest after leaf change failed: %v", err)
	}
	if lat3 <= 0 || slowDials.Load() != 1 {
		t.Fatalf("expected stale cache eviction and dial to slow-leaf, got lat3=%d fastDials=%d slowDials=%d", lat3, fastDials.Load(), slowDials.Load())
	}

	// Warm hit on slow-leaf must also leave strategy snapshot and history untouched.
	if _, err := urlTest(context.Background(), inst, testURL, 3000); err != nil {
		t.Fatalf("warm slow-leaf urlTest failed: %v", err)
	}
	afterSnap := as.GroupSnapshot()
	fastAfter, _ := snapshotMember(afterSnap, "fast-leaf")
	slowAfter, _ := snapshotMember(afterSnap, "slow-leaf")
	if fastAfter.Delay != 120 || fastAfter.LastCheckMs != fastBefore.LastCheckMs {
		t.Fatalf("urlTest mutated fast-leaf snapshot: before=%+v after=%+v", fastBefore, fastAfter)
	}
	if slowAfter.Delay != 349 || slowAfter.LastCheckMs != slowBefore.LastCheckMs {
		t.Fatalf("urlTest mutated slow-leaf snapshot: before=%+v after=%+v", slowBefore, slowAfter)
	}
	if fastHistAfter := history.LoadURLTestHistory("fast-leaf"); fastHistAfter == nil || fastHistBefore == nil || fastHistAfter.Delay != fastHistBefore.Delay || !fastHistAfter.Time.Equal(fastHistBefore.Time) {
		t.Fatalf("urlTest mutated fast-leaf history: before=%+v after=%+v", fastHistBefore, fastHistAfter)
	}
	if slowHistAfter := history.LoadURLTestHistory("slow-leaf"); slowHistAfter == nil || slowHistBefore == nil || slowHistAfter.Delay != slowHistBefore.Delay || !slowHistAfter.Time.Equal(slowHistBefore.Time) {
		t.Fatalf("urlTest mutated slow-leaf history: before=%+v after=%+v", slowHistBefore, slowHistAfter)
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
}

func TestUrlTestDoesNotMutateURLTestAndLoadBalanceState(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusNoContent)
	}))
	defer srv.Close()
	targetAddr := srv.Listener.Addr().String()
	testURL := srv.URL + "/generate_204"
	seedTime := time.Now().Add(-2 * time.Minute).Truncate(time.Millisecond)

	cases := []struct {
		name     string
		groupTag string
		groupCfg string
	}{
		{
			name:     "urltest",
			groupTag: "ut-group",
			groupCfg: `{
      "type": "urltest",
      "tag": "ut-group",
      "outbounds": ["fast-leaf", "slow-leaf"],
      "url": "` + testURL + `"
    }`,
		},
		{
			name:     "loadbalance_leastPing",
			groupTag: "lb-group",
			groupCfg: `{
      "type": "loadbalance",
      "tag": "lb-group",
      "strategy": "leastPing",
      "outbounds": ["fast-leaf", "slow-leaf"],
      "url": "` + testURL + `"
    }`,
		},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			outRegistry := nekoboxAndroidOutboundRegistry()
			outbound.Register(outRegistry, "mock-leaf", func(ctx context.Context, router adapter.Router, logger log.ContextLogger, tag string, options cacheTestMockOptions) (adapter.Outbound, error) {
				return &cacheTestMockOutbound{
					Adapter: outbound.NewAdapter("mock-leaf", tag, []string{N.NetworkTCP}, nil),
					target:  options.Target,
					delay:   time.Duration(options.DelayMs) * time.Millisecond,
				}, nil
			})

			history := singUrltest.NewHistoryStorage()
			history.StoreURLTestHistory("fast-leaf", &adapter.URLTestHistory{Time: seedTime, Delay: 120})
			history.StoreURLTestHistory("slow-leaf", &adapter.URLTestHistory{Time: seedTime, Delay: 349})
			ctx := newCacheTestContext(outRegistry, history)

			cfg := `{
  "log": { "disabled": true },
  "outbounds": [
    { "type": "mock-leaf", "tag": "fast-leaf", "target": "` + targetAddr + `", "delay_ms": 5, "label": "fast" },
    { "type": "mock-leaf", "tag": "slow-leaf", "target": "` + targetAddr + `", "delay_ms": 40, "label": "slow" },
    ` + tc.groupCfg + `
  ],
  "route": { "final": "` + tc.groupTag + `" }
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

			grpOb, ok := b.Outbound().Outbound(tc.groupTag)
			if !ok {
				t.Fatalf("missing group outbound %s", tc.groupTag)
			}
			if starter, ok := grpOb.(interface {
				Start(adapter.StartStage, *adapter.Scope) error
			}); ok {
				if err := starter.Start(adapter.StartStateStart, nil); err != nil {
					t.Fatalf("StartStateStart failed for %s: %v", tc.groupTag, err)
				}
			}
			ctrl, ok := grpOb.(urltest.StrategyGroupController)
			if !ok {
				t.Fatalf("expected StrategyGroupController, got %T", grpOb)
			}
			beforeSnap := ctrl.GroupSnapshot()
			fastBefore, ok := snapshotMember(beforeSnap, "fast-leaf")
			if !ok || fastBefore.Delay != 120 || fastBefore.LastCheckMs != seedTime.UnixMilli() {
				t.Fatalf("unexpected initial fast-leaf snapshot: %+v (ok=%v)", fastBefore, ok)
			}
			slowBefore, ok := snapshotMember(beforeSnap, "slow-leaf")
			if !ok || slowBefore.Delay != 349 || slowBefore.LastCheckMs != seedTime.UnixMilli() {
				t.Fatalf("unexpected initial slow-leaf snapshot: %+v (ok=%v)", slowBefore, ok)
			}

			// Cold and warm urlTest calls against matching URL must not mutate group state or history.
			for i := range 2 {
				lat, err := urlTest(context.Background(), inst, testURL, 3000)
				if err != nil {
					t.Fatalf("urlTest call %d failed: %v", i+1, err)
				}
				if lat <= 0 {
					t.Fatalf("urlTest call %d returned non-positive latency %d", i+1, lat)
				}
			}

			afterSnap := ctrl.GroupSnapshot()
			fastAfter, _ := snapshotMember(afterSnap, "fast-leaf")
			slowAfter, _ := snapshotMember(afterSnap, "slow-leaf")
			if fastAfter.Delay != 120 || fastAfter.LastCheckMs != seedTime.UnixMilli() {
				t.Fatalf("urlTest mutated fast-leaf snapshot: before=%+v after=%+v", fastBefore, fastAfter)
			}
			if slowAfter.Delay != 349 || slowAfter.LastCheckMs != seedTime.UnixMilli() {
				t.Fatalf("urlTest mutated slow-leaf snapshot: before=%+v after=%+v", slowBefore, slowAfter)
			}
			if h := history.LoadURLTestHistory("fast-leaf"); h == nil || h.Delay != 120 || !h.Time.Equal(seedTime) {
				t.Fatalf("urlTest mutated fast-leaf history: %+v", h)
			}
			if h := history.LoadURLTestHistory("slow-leaf"); h == nil || h.Delay != 349 || !h.Time.Equal(seedTime) {
				t.Fatalf("urlTest mutated slow-leaf history: %+v", h)
			}
		})
	}
}

func TestRemoveStrategyMembersAcrossGroups(t *testing.T) {
	ctx, opts, err := parseCandidate(`{"outbounds":[
		{"type":"direct","tag":"one"},{"type":"direct","tag":"two"},
		{"type":"autoselect","tag":"main","outbounds":["one","two"]},
		{"type":"autoselect","tag":"other","outbounds":["two","one"]},
		{"type":"autoselect","tag":"separate","outbounds":["two"]}
	]}`)
	if err != nil {
		t.Fatal(err)
	}
	b, err := box.New(box.Options{Context: ctx, Options: *opts})
	if err != nil {
		t.Fatal(err)
	}
	defer b.Close()
	instance := &BoxInstance{Box: b}
	if !instance.PinGroupOutbound("main", "one") || instance.RemoveStrategyMembers("malformed") ||
		!instance.RemoveStrategyMembers(`["one"]`) {
		t.Fatal("unexpected membership update result")
	}
	for _, group := range []string{"main", "other", "separate"} {
		snap := instance.resolveStrategyController(group).GroupSnapshot()
		if snap.TotalCount != 1 || snap.ActiveTag != "two" || snap.PinnedTag != "" {
			t.Fatalf("%s: %+v", group, snap)
		}
	}
	if _, ok := b.Outbound().Outbound("one"); !ok {
		t.Fatal("removed unrelated route target")
	}
}
