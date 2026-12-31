package autoselect

import (
	"context"
	"fmt"
	"path/filepath"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing/common/json/badoption"
)

func TestLatencyStartupUsesOneFreshRound(t *testing.T) {
	// The first eight get slower. The ninth is only fast in the old cache.
	tags := make([]string, 20)
	for i := range tags {
		tags[i] = fmt.Sprintf("node-%d", i)
	}
	cfg := AutoSelectOptions{Outbounds: outboundRefs(tags...), Tolerance: uint16Ptr(30)}.normalized()
	s := newScorer(tags, cfg)
	for i, tag := range tags {
		s.recordSample(tag, uint16(95+i), nil, time.Now())
	}
	s.evaluate(time.Now(), nil)
	p := newProber(cfg, s, nil, nil, nil, nil, nil)
	var switches, calls atomic.Int32
	p.onSwitchFn = func() { switches.Add(1) }
	done := make(chan struct{}, 1)
	p.onPersistFn = func() { done <- struct{}{} }
	p.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		calls.Add(1)
		if tag == tags[0] {
			return 180, nil
		}
		if tag == tags[19] {
			return 155, nil
		}
		return 250, nil
	}
	p.Start(context.Background())
	defer p.Close()
	select {
	case <-done:
	case <-time.After(3 * time.Second):
		t.Fatal("startup did not run without UI")
	}
	if s.activeTagSnapshot() != tags[0] || switches.Load() != 0 || calls.Load() != 20 || s.exportState().FastestTag != tags[19] {
		t.Fatalf("active=%s switches=%d probes=%d fastest=%s", s.activeTagSnapshot(), switches.Load(), calls.Load(), s.exportState().FastestTag)
	}
}

func TestLatencyColdReadyAndStrictTolerance(t *testing.T) {
	for _, tc := range []struct {
		tol, other uint16
		want       string
	}{{0, 149, "b"}, {30, 120, "a"}, {30, 119, "b"}, {50, 101, "a"}} {
		t.Run(fmt.Sprintf("%d-%d", tc.tol, tc.other), func(t *testing.T) {
			tags := []string{"a", "b", "c"}
			cfg := AutoSelectOptions{Outbounds: outboundRefs(tags...), Tolerance: &tc.tol}.normalized()
			s := newScorer(tags, cfg)
			p := newProber(cfg, s, nil, nil, nil, nil, nil)
			ready := make(chan struct{})
			var once sync.Once
			p.onSwitchFn = func() { once.Do(func() { close(ready) }) }
			p.probeFn = func(ctx context.Context, tag string) (uint16, error) {
				if tag == "a" {
					return 150, nil
				}
				select {
				case <-ready:
				case <-time.After(time.Second):
					t.Error("waiting for slow probes before first carrier")
				}
				if tag == "b" {
					return tc.other, nil
				}
				return 175, nil
			}
			p.CheckAllNow(context.Background())
			if s.activeTagSnapshot() != tc.want {
				t.Fatalf("got %s want %s", s.activeTagSnapshot(), tc.want)
			}
		})
	}
}

func TestLatencyRetryOnlyFailuresAndKeepRealTraffic(t *testing.T) {
	tags := []string{"a", "b", "c"}
	cfg := AutoSelectOptions{Outbounds: outboundRefs(tags...)}.normalized()
	s := newScorer(tags, cfg)
	p := newProber(cfg, s, nil, nil, nil, nil, nil)
	now := time.Now()
	s.recordSample("a", 150, nil, now)
	s.evaluate(now, nil)
	s.recordTrafficVerified("a", time.Millisecond, now)
	var a, b, c atomic.Int32
	p.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		switch tag {
		case "a":
			a.Add(1)
			return 0, errTestFail
		case "b":
			if b.Add(1) == 1 {
				return 0, errTestFail
			}
			return 70, nil
		default:
			c.Add(1)
			return 100, nil
		}
	}
	p.runProbeBatch(context.Background(), tags, now)
	if a.Load() != 2 || b.Load() != 2 || c.Load() != 1 || s.activeTagSnapshot() != "a" || s.hasMemberDelay("a") || !s.isCurrentActiveHealthy() {
		t.Fatalf("calls=%d/%d/%d active=%s", a.Load(), b.Load(), c.Load(), s.activeTagSnapshot())
	}
	group := &AutoSelect{cfg: cfg, scorer: s, prober: p}
	snap := group.GroupSnapshot()
	if member := snap.Members[0]; !member.Available || member.Delay != 0 || member.LastCheckMs == 0 || snap.AvailableCount != 3 {
		t.Fatalf("missing carrier availability without measured latency: %+v", snap)
	}
	if total, fails, delay := s.sampleCounts("b"); total != 1 || fails != 0 || delay != 70 {
		t.Fatal("a successful retry counts as one good result")
	}
	s.pin("a", now)
	p.runProbeBatch(context.Background(), tags, now.Add(time.Minute))
	if s.activeTagSnapshot() != "a" || s.isCurrentActiveHealthy() {
		t.Fatal("lost pin or stale verification")
	}
	s.recordTrafficVerified("a", time.Millisecond, now.Add(time.Minute))
	if !s.isCurrentActiveHealthy() || s.hasMemberDelay("a") {
		t.Fatal("real response should restore service without creating a URLTest delay")
	}
}

func TestLatencyRestoresMeasuredWinnerAndSurvivesRemoval(t *testing.T) {
	persistCacheFileOverride = filepath.Join(t.TempDir(), "persist.json")
	t.Cleanup(func() { persistCacheFileOverride = "" })
	makeGroup := func(tags []string) *AutoSelect {
		mgr := &mockOutboundManager{items: map[string]adapter.Outbound{}}
		for _, tag := range tags {
			mgr.items[tag] = newMockMember(tag)
		}
		g, err := NewAutoSelect(newAutoSelectTestContext(mgr), nil, nil, "test", AutoSelectOptions{Outbounds: outboundRefs(tags...), CacheKey: "profile", Tolerance: uint16Ptr(30)})
		if err != nil {
			t.Fatal(err)
		}
		return g
	}
	tags := []string{"a", "b", "c"}
	g := makeGroup(tags)
	g.scorer.recordSample("a", 180, nil, time.Now())
	g.scorer.evaluate(time.Now(), nil)
	g.scorer.recordTrafficVerified("a", time.Millisecond, time.Now())
	g.prober.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		return map[string]uint16{"a": 180, "b": 155, "c": 170}[tag], nil
	}
	g.prober.CheckAllNow(context.Background())
	if g.Now() != "a" {
		t.Fatal("must respect tolerance in this session")
	}
	_ = g.Close()
	g2 := makeGroup(tags)
	if g2.Now() != "b" {
		t.Fatalf("warm winner=%s", g2.Now())
	}
	_ = g2.Close()
	g3 := makeGroup([]string{"a", "c"})
	defer g3.Close()
	if g3.Now() != "a" {
		t.Fatalf("removed winner should fall back to last working member, got %s", g3.Now())
	}
}

func TestLatencyNoTimerDriftOrEarlyOptimization(t *testing.T) {
	tags := []string{"a", "b"}
	cfg := AutoSelectOptions{Outbounds: outboundRefs(tags...), CheckInterval: badoption.Duration(180 * time.Second)}.normalized()
	s := newScorer(tags, cfg)
	p := newProber(cfg, s, nil, nil, nil, nil, nil)
	now := time.Now()
	p.nowFn = func() time.Time { return now }
	s.recordSample("a", 70, nil, now)
	s.evaluate(now, nil)
	p.nextCheckAt = now.Add(180 * time.Second)
	var calls atomic.Int32
	p.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		calls.Add(1)
		if tag == "a" {
			return 150, nil
		}
		return 20, nil
	}
	p.verifyActiveHealth(context.Background(), "a")
	p.runScheduledLatencyCheck(context.Background())
	if calls.Load() != 1 || s.activeTagSnapshot() != "a" || p.NextCheckRemainingSec(now) != 180 {
		t.Fatal("extra full probe or early optimization")
	}
	now = now.Add(180 * time.Second)
	p.runScheduledLatencyCheck(context.Background())
	p.runScheduledLatencyCheck(context.Background())
	if calls.Load() != 3 || s.activeTagSnapshot() != "b" || p.NextCheckRemainingSec(now) != 180 {
		t.Fatal("missed or duplicated scheduled check")
	}
}

func TestLatencyFailoverUsesVerifiedBackupOnlyOnce(t *testing.T) {
	tags := []string{"a", "b", "c"}
	cfg := AutoSelectOptions{Outbounds: outboundRefs(tags...), Tolerance: uint16Ptr(0)}.normalized()
	s := newScorer(tags, cfg)
	s.restorePersisted("a", map[string]uint16{"a": 100, "b": 90, "c": 1}, time.Now())
	p := newProber(cfg, s, nil, nil, nil, nil, nil)
	verified := make(chan struct{})
	var switches atomic.Int32
	p.onSwitchFn = func() {
		if switches.Add(1) == 1 {
			close(verified)
		}
	}
	p.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		switch tag {
		case "a":
			return 0, errTestFail
		case "b":
			return 170, nil
		default:
			select {
			case <-verified:
			case <-time.After(time.Second):
				t.Error("failover waited for a slow member")
			}
			return 30, nil
		}
	}
	p.CheckAllNow(context.Background())
	if switches.Load() != 1 || s.activeTagSnapshot() != "b" || s.exportState().FastestTag != "c" {
		t.Fatalf("switches=%d active=%s fastest=%s", switches.Load(), s.activeTagSnapshot(), s.exportState().FastestTag)
	}
}

func TestLatencyPinSurvivesBalanceAndProbe(t *testing.T) {
	tags := []string{"a", "b"}
	cfg := AutoSelectOptions{Outbounds: outboundRefs(tags...), BalanceEnabled: true, Tolerance: uint16Ptr(100)}.normalized()
	s := newScorer(tags, cfg)
	now := time.Now()
	s.restorePersisted("a", map[string]uint16{"a": 100, "b": 110}, now)
	s.pin("a", now)
	if s.advanceRotation(now, nil) != "a" {
		t.Fatal("rotation moved a manual pin")
	}
	p := newProber(cfg, s, nil, nil, nil, nil, nil)
	p.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		if tag == "a" {
			return 0, errTestFail
		}
		return 50, nil
	}
	p.CheckAllNow(context.Background())
	if s.activeTagSnapshot() != "a" || s.pinned() != "a" {
		t.Fatal("probe moved a manual pin")
	}
}

func TestRestorePersistedDoesNotIncrementCheckCount(t *testing.T) {
	tags := []string{"a", "b"}
	cfg := AutoSelectOptions{Outbounds: outboundRefs(tags...)}.normalized()
	s := newScorer(tags, cfg)
	now := time.Now()
	if !s.restorePersisted("a", map[string]uint16{"a": 120}, now) {
		t.Fatal("expected restorePersisted to return true")
	}
	totalA, failsA, delayA := s.sampleCounts("a")
	if totalA != 0 || failsA != 0 || delayA != 120 {
		t.Fatalf("expected cached restore with checkCount=0 failCount=0 delay=120, got %d/%d/%d", totalA, failsA, delayA)
	}
	totalB, failsB, delayB := s.sampleCounts("b")
	if totalB != 0 || failsB != 0 || delayB != 0 {
		t.Fatalf("expected untouched b 0/0/0, got %d/%d/%d", totalB, failsB, delayB)
	}
}

func TestPinOutboundProbesSingleNodeAndIgnoresStalePin(t *testing.T) {
	mgr := &mockOutboundManager{
		items: map[string]adapter.Outbound{
			"a": newMockMember("a"),
			"b": newMockMember("b"),
		},
	}
	g, err := NewAutoSelect(newAutoSelectTestContext(mgr), nil, nil, "auto", AutoSelectOptions{
		Outbounds:     outboundRefs("a", "b"),
		CheckInterval: badoption.Duration(300 * time.Second),
	})
	if err != nil {
		t.Fatalf("NewAutoSelect error: %v", err)
	}
	defer g.Close()

	now := time.Now()
	g.scorer.recordSample("a", 349, nil, now)
	g.scorer.recordSample("b", 128, nil, now)
	g.scorer.evaluate(now, nil)

	// Mark started without running background startup timer by initializing prober context directly.
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	g.started.Store(true)
	g.prober.mu.Lock()
	g.prober.started = true
	g.prober.ctx = ctx
	g.prober.cancelFn = cancel
	g.prober.nextCheckAt = now.Add(300 * time.Second)
	g.prober.mu.Unlock()
	g.prober.nowFn = func() time.Time { return now }

	enteredA := make(chan struct{}, 1)
	releaseA := make(chan struct{})
	doneB := make(chan struct{}, 1)
	g.prober.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		if tag == "a" {
			enteredA <- struct{}{}
			<-releaseA
			return 141, nil
		}
		return 205, nil
	}
	g.prober.onPersistFn = func() {
		if g.scorer.pinned() == "b" {
			select {
			case doneB <- struct{}{}:
			default:
			}
		}
	}

	if !g.PinOutbound("a") {
		t.Fatal("expected PinOutbound(a) to succeed")
	}
	select {
	case <-enteredA:
	case <-time.After(2 * time.Second):
		t.Fatal("expected PinOutbound(a) to trigger async single-node probe")
	}

	// Switch pin to "b" while "a" probe is still in flight.
	if !g.PinOutbound("b") {
		t.Fatal("expected PinOutbound(b) to succeed")
	}
	close(releaseA)

	select {
	case <-doneB:
	case <-time.After(2 * time.Second):
		t.Fatal("expected PinOutbound(b) probe to complete")
	}

	// Wait briefly to confirm stale "a" probe cannot overwrite "a" delay or move pin.
	time.Sleep(50 * time.Millisecond)
	if g.scorer.pinned() != "b" || g.Now() != "b" {
		t.Fatalf("expected pin to stay on b, got pinned=%s active=%s", g.scorer.pinned(), g.Now())
	}
	if _, _, delayA := g.scorer.sampleCounts("a"); delayA != 349 {
		t.Fatalf("expected stale probe for a to be ignored (delay=349), got %d", delayA)
	}
	if _, _, delayB := g.scorer.sampleCounts("b"); delayB != 205 {
		t.Fatalf("expected pinned probe for b to update delay to 205, got %d", delayB)
	}
	if rem := g.prober.NextCheckRemainingSec(now); rem != 300 {
		t.Fatalf("expected nextCheckAt schedule preserved (300s), got %ds", rem)
	}
}

func TestLatencyProbeConcurrencyNormalizationAndPeak(t *testing.T) {
	tags := make([]string, 12)
	for i := range tags {
		tags[i] = fmt.Sprintf("n-%d", i)
	}

	if got := (AutoSelectOptions{Outbounds: outboundRefs(tags...)}).normalized().probeConcurrency; got != probeConcurrency {
		t.Fatalf("default probeConcurrency = %d, want %d", got, probeConcurrency)
	}
	if got := (AutoSelectOptions{Outbounds: outboundRefs(tags...), ProbeConcurrency: 99}).normalized().probeConcurrency; got != maxProbeConcurrency {
		t.Fatalf("clamped max probeConcurrency = %d, want %d", got, maxProbeConcurrency)
	}
	if got := (AutoSelectOptions{Outbounds: outboundRefs(tags...), ProbeConcurrency: 0}).normalized().probeConcurrency; got != probeConcurrency {
		t.Fatalf("zero probeConcurrency = %d, want default %d", got, probeConcurrency)
	}

	cfg := AutoSelectOptions{
		Outbounds:        outboundRefs(tags...),
		ProbeConcurrency: 10,
		ProbeTimeoutMs:   3000,
	}.normalized()
	if cfg.probeTimeout != 3*time.Second || cfg.probeConcurrency != 10 {
		t.Fatalf("unexpected normalized config: timeout=%v concurrency=%d", cfg.probeTimeout, cfg.probeConcurrency)
	}

	s := newScorer(tags, cfg)
	p := newProber(cfg, s, nil, nil, nil, nil, nil)
	var active, peak atomic.Int32
	gate := make(chan struct{})
	var openOnce sync.Once
	p.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		cur := active.Add(1)
		defer active.Add(-1)
		for {
			prev := peak.Load()
			if cur <= prev || peak.CompareAndSwap(prev, cur) {
				break
			}
		}
		if cur >= 8 {
			openOnce.Do(func() { close(gate) })
		}
		select {
		case <-gate:
		case <-time.After(150 * time.Millisecond):
		}
		return 50, nil
	}
	p.CheckAllNow(context.Background())
	if peak.Load() <= 4 || peak.Load() > 10 {
		t.Fatalf("expected peak concurrency in (4, 10], got %d", peak.Load())
	}
}

func TestLatencySkipsRetryForAlreadyDeadMembers(t *testing.T) {
	tags := []string{"active", "dead", "fresh", "flaky"}
	cfg := AutoSelectOptions{Outbounds: outboundRefs(tags...), ProbeConcurrency: 4}.normalized()
	s := newScorer(tags, cfg)
	now := time.Now()
	s.recordSample("active", 100, nil, now)
	s.evaluate(now, nil)
	s.recordSample("dead", 0, errTestFail, now)
	s.recordSample("flaky", 120, nil, now)
	// "fresh" intentionally left unprobed (checkCount == 0).

	p := newProber(cfg, s, nil, nil, nil, nil, nil)
	var mu sync.Mutex
	counts := map[string]int{}
	p.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		mu.Lock()
		counts[tag]++
		c := counts[tag]
		mu.Unlock()
		switch tag {
		case "active":
			return 100, nil
		case "dead":
			return 0, errTestFail
		case "fresh":
			if c == 1 {
				return 0, errTestFail
			}
			return 85, nil
		default: // flaky (previously available)
			return 0, errTestFail
		}
	}
	p.runProbeBatch(context.Background(), tags, now.Add(time.Minute))
	if counts["active"] != 1 || counts["dead"] != 1 || counts["fresh"] != 2 || counts["flaky"] != 2 {
		t.Fatalf("unexpected probe counts: %+v", counts)
	}
	if total, fails, delay := s.sampleCounts("fresh"); total != 1 || fails != 0 || delay != 85 {
		t.Fatalf("expected fresh retry recovery, got total=%d fails=%d delay=%d", total, fails, delay)
	}
	if total, fails, _ := s.sampleCounts("dead"); total != 2 || fails != 2 {
		t.Fatalf("expected dead sample recorded once in second round, got total=%d fails=%d", total, fails)
	}
}

func TestLatencyRetryPassUsesBoundedTimeoutAndRecordsFailure(t *testing.T) {
	tags := []string{"active", "slow-fail"}
	cfg := AutoSelectOptions{
		Outbounds:        outboundRefs(tags...),
		ProbeTimeoutMs:   8000,
		ProbeConcurrency: 4,
	}.normalized()
	s := newScorer(tags, cfg)
	now := time.Now()
	s.recordSample("active", 90, nil, now)
	s.evaluate(now, nil)
	p := newProber(cfg, s, nil, nil, nil, nil, nil)

	var calls atomic.Int32
	var retryBudget time.Duration
	p.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		if tag == "active" {
			return 90, nil
		}
		if calls.Add(1) == 1 {
			return 0, errTestFail
		}
		if dl, ok := ctx.Deadline(); ok {
			retryBudget = time.Until(dl)
		}
		return 0, context.DeadlineExceeded
	}
	p.runProbeBatch(context.Background(), tags, now)
	if calls.Load() != 2 {
		t.Fatalf("expected 2 calls for slow-fail, got %d", calls.Load())
	}
	if retryBudget <= 0 || retryBudget > 2500*time.Millisecond {
		t.Fatalf("expected retry timeout in (0, 2.5s], got %v", retryBudget)
	}
	if total, fails, _ := s.sampleCounts("slow-fail"); total != 1 || fails != 1 {
		t.Fatalf("expected failed retry outcome to be recorded, got total=%d fails=%d", total, fails)
	}
}

