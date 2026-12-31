package autoselect

import (
	"context"
	"errors"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/sagernet/sing-box/common/urltest"
	"github.com/sagernet/sing/common/json/badoption"
)

var errTestFail = errors.New("probe failed")

func TestProberPreservesExactTestURLAndProbesAllMembers(t *testing.T) {
	customURL := "https://www.gstatic.com/generate_204"
	opts := AutoSelectOptions{
		Outbounds:     outboundRefs("n0", "n1", "n2", "n3", "n4", "n5", "n6", "n7", "n8", "n9"),
		URL:           customURL,
		CheckInterval: badoption.Duration(300 * time.Second),
	}.normalized()

	s := newScorer([]string{"n0", "n1", "n2", "n3", "n4", "n5", "n6", "n7", "n8", "n9"}, opts)
	p := newProber(opts, s, nil, urltest.NewHistoryStorage(), nil, nil, nil)
	if p.link != customURL {
		t.Fatalf("expected prober link to strictly match user testUrl %q, got %q", customURL, p.link)
	}

	var mu sync.Mutex
	probed := map[string]bool{}
	p.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		mu.Lock()
		probed[tag] = true
		mu.Unlock()
		return 50, nil
	}

	now := time.Unix(1700000000, 0)
	p.nowFn = func() time.Time { return now }
	p.CheckAllNow(context.Background())

	if len(probed) != 10 {
		t.Fatalf("expected all 10 members probed with no standby/topN cap, got %d (%v)", len(probed), probed)
	}
	if rem := p.NextCheckRemainingSec(now); rem != 300 {
		t.Fatalf("expected NextCheckRemainingSec to reset to full 300s after CheckAllNow, got %d", rem)
	}
}

func TestProberSingleFailureMarksUnavailableImmediatelyAndClearsHistory(t *testing.T) {
	now := time.Unix(1700000000, 0)
	opts := AutoSelectOptions{
		Outbounds: outboundRefs("n1", "n2"),
	}.normalized()
	hist := urltest.NewHistoryStorage()
	s := newScorer([]string{"n1", "n2"}, opts)
	p := newProber(opts, s, nil, hist, nil, nil, nil)

	p.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		if tag == "n1" {
			return 35, nil
		}
		return 80, nil
	}
	p.runProbeBatch(context.Background(), []string{"n1", "n2"}, now)
	if active := s.activeTagSnapshot(); active != "n1" {
		t.Fatalf("expected n1 active initially, got %s", active)
	}
	if hist.LoadURLTestHistory("n1") == nil {
		t.Fatalf("expected history stored for n1")
	}

	// One single probe failure immediately switches away and clears history for n1.
	p.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		if tag == "n1" {
			return 0, errTestFail
		}
		return 80, nil
	}
	p.runProbeBatch(context.Background(), []string{"n1", "n2"}, now.Add(10*time.Second))
	if active := s.activeTagSnapshot(); active != "n2" {
		t.Fatalf("expected immediate switch to n2 after 1 probe failure, got %s", active)
	}
	if hist.LoadURLTestHistory("n1") != nil {
		t.Fatalf("expected URLTest history deleted after single probe failure")
	}
}

func TestProberInterfaceUpdatedDebouncesStartupThenPreservesCheckSchedule(t *testing.T) {
	cur := time.Unix(1700000000, 0)
	var mu sync.Mutex
	getNow := func() time.Time {
		mu.Lock()
		defer mu.Unlock()
		return cur
	}
	advance := func(d time.Duration) {
		mu.Lock()
		cur = cur.Add(d)
		mu.Unlock()
	}

	opts := AutoSelectOptions{
		Outbounds:     outboundRefs("n1", "n2"),
		CheckInterval: badoption.Duration(300 * time.Second),
	}.normalized()
	s := newScorer([]string{"n1", "n2"}, opts)
	// This test observes n1. A cold race between equal results can pick either member.
	s.recordSample("n1", 40, nil, cur)
	s.evaluate(cur, nil)
	p := newProber(opts, s, nil, nil, nil, nil, nil)
	p.nowFn = getNow

	var probeRounds, backupChecks atomic.Int64
	doneCh := make(chan struct{}, 10)
	p.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		if tag == "n1" {
			probeRounds.Add(1)
			select {
			case doneCh <- struct{}{}:
			default:
			}
		} else {
			backupChecks.Add(1)
		}
		return 40, nil
	}

	p.Start(context.Background())
	defer p.Close()

	// Wait for the 1 cold-start warm-up probe batch
	select {
	case <-doneCh:
	case <-time.After(2 * time.Second):
		t.Fatalf("timed out waiting for initial cold-start probe")
	}

	// Immediate InterfaceUpdated within 15s startup debounce MUST NOT trigger a second probe batch
	p.InterfaceUpdated(context.Background())
	time.Sleep(80 * time.Millisecond)
	if rounds := probeRounds.Load(); rounds != 1 {
		t.Fatalf("expected startup InterfaceUpdated inside 15s debounce to be ignored, got %d rounds", rounds)
	}

	// Advance past 15s debounce (e.g. genuine Wi-Fi <-> 5G switch at +120s) -> checks only the active member and preserves the original deadline.
	advance(120 * time.Second)
	p.InterfaceUpdated(context.Background())
	select {
	case <-doneCh:
	case <-time.After(2 * time.Second):
		t.Fatalf("timed out waiting for real InterfaceUpdated probe batch")
	}
	p.probeMu.Lock()
	p.probeMu.Unlock()
	if backupChecks.Load() != 1 {
		t.Fatal("healthy interface change repeated the backup probe")
	}
	if rounds := probeRounds.Load(); rounds != 2 {
		t.Fatalf("expected exactly 1 recheck after real network switch, got %d rounds", rounds)
	}
	if rem := p.NextCheckRemainingSec(getNow()); rem != 180 {
		t.Fatalf("healthy interface check moved the scheduled round, got %d seconds left", rem)
	}
}

func TestProbeConnectivityGuardRollsBackMassOutage(t *testing.T) {
	now := time.Unix(1700000000, 0)
	opts := AutoSelectOptions{
		Outbounds: outboundRefs("n1", "n2", "n3"),
	}.normalized()

	scorer := newScorer([]string{"n1", "n2", "n3"}, opts)
	scorer.recordSample("n1", 40, nil, now)
	scorer.recordSample("n2", 50, nil, now)
	scorer.recordSample("n3", 60, nil, now)
	active, _ := scorer.evaluate(now, nil)
	if active != "n1" {
		t.Fatalf("expected n1 active initially, got %s", active)
	}

	var offlineFlag atomic.Bool
	offlineFlag.Store(true)

	prober := newProber(opts, scorer, newPassiveTracker(defaultSiteStickyTTL), nil, nil, nil, nil)
	prober.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		return 0, errTestFail // 100% failure (e.g. airplane mode / tunnel outage)
	}
	prober.connectivityCheckFn = func(ctx context.Context) bool {
		return !offlineFlag.Load()
	}

	prober.runProbeBatch(context.Background(), []string{"n1", "n2", "n3"}, now.Add(10*time.Second))

	if !prober.IsLocalOffline() {
		t.Fatalf("expected prober to mark localOffline=true when all probes fail and connectivity fails")
	}
	if _, fails, _ := scorer.sampleCounts("n1"); fails != 0 {
		t.Fatalf("expected 0 recorded failures during local outage immunity, got %d", fails)
	}
	if activeAfter := scorer.activeTagSnapshot(); activeAfter != "n1" {
		t.Fatalf("expected active node n1 preserved during outage, got %s", activeAfter)
	}
}

func TestProberStreamingEarlyReadyWithoutWaitingSlowMembers(t *testing.T) {
	opts := AutoSelectOptions{
		Outbounds:     outboundRefs("dead-node", "fast-node"),
		CheckInterval: badoption.Duration(300 * time.Second),
	}.normalized()

	scorer := newScorer([]string{"dead-node", "fast-node"}, opts)
	prober := newProber(opts, scorer, nil, urltest.NewHistoryStorage(), nil, nil, nil)

	fastReturned := make(chan struct{})
	slowCanFinish := make(chan struct{})

	prober.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		if tag == "fast-node" {
			close(fastReturned)
			return 120, nil
		}
		// dead-node blocks until signaled
		select {
		case <-slowCanFinish:
			return 0, errTestFail
		case <-ctx.Done():
			return 0, ctx.Err()
		}
	}

	batchDone := make(chan struct{})
	go func() {
		prober.runProbeBatch(context.Background(), []string{"dead-node", "fast-node"}, time.Now())
		close(batchDone)
	}()

	// Wait for fast-node to return
	select {
	case <-fastReturned:
	case <-time.After(2 * time.Second):
		t.Fatalf("timed out waiting for fast probe")
	}

	// Give a moment for early progress goroutine
	time.Sleep(20 * time.Millisecond)

	// Verify that fast-node is ALREADY the active node even though slowCanFinish has NOT been closed!
	if active := scorer.activeTagSnapshot(); active != "fast-node" {
		t.Fatalf("expected streaming prober to activate fast-node early while slow node is still running, got %q", active)
	}

	// Release slow node to finish batch
	close(slowCanFinish)

	select {
	case <-batchDone:
	case <-time.After(2 * time.Second):
		t.Fatalf("timed out waiting for batch to finish")
	}

	// Still fast-node
	if active := scorer.activeTagSnapshot(); active != "fast-node" {
		t.Fatalf("expected fast-node still active after batch completion, got %q", active)
	}
}

func TestProberBatchAtomicToleranceNoStaleMidBatchSwitch(t *testing.T) {
	now := time.Unix(1700000000, 0)
	tol := uint16(30)
	opts := AutoSelectOptions{
		Outbounds: outboundRefs("node-a", "node-b"),
		Tolerance: &tol,
	}.normalized()

	scorer := newScorer([]string{"node-a", "node-b"}, opts)
	scorer.recordSample("node-a", 80, nil, now)
	scorer.recordSample("node-b", 120, nil, now)
	if active, _ := scorer.evaluate(now, nil); active != "node-a" {
		t.Fatalf("expected node-a active initially, got %q", active)
	}

	prober := newProber(opts, scorer, nil, urltest.NewHistoryStorage(), nil, nil, nil)
	var switchCount atomic.Int64
	prober.onSwitchFn = func() {
		switchCount.Add(1)
	}

	aFinished := make(chan struct{})
	releaseB := make(chan struct{})
	prober.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		if tag == "node-a" {
			defer close(aFinished)
			return 180, nil
		}
		select {
		case <-releaseB:
			return 220, nil
		case <-ctx.Done():
			return 0, ctx.Err()
		}
	}

	batchDone := make(chan struct{})
	go func() {
		prober.runProbeBatch(context.Background(), []string{"node-a", "node-b"}, now.Add(10*time.Second))
		close(batchDone)
	}()

	select {
	case <-aFinished:
	case <-time.After(2 * time.Second):
		t.Fatalf("timed out waiting for node-a probe")
	}
	time.Sleep(20 * time.Millisecond)

	// While node-b has not completed this round (stale delay=120ms vs node-a=180ms),
	// active node-a MUST NOT switch prematurely.
	if active := scorer.activeTagSnapshot(); active != "node-a" {
		t.Fatalf("expected no stale mid-batch switch away from node-a, got %q", active)
	}

	close(releaseB)
	select {
	case <-batchDone:
	case <-time.After(2 * time.Second):
		t.Fatalf("timed out waiting for batch completion")
	}

	if active := scorer.activeTagSnapshot(); active != "node-a" {
		t.Fatalf("expected node-a (180ms < 220ms) to stay active after full round, got %q", active)
	}
	if switchCount.Load() != 0 {
		t.Fatalf("expected 0 switches across round, got %d", switchCount.Load())
	}
}

func TestProberTwoPhaseStartupSplitsTop8ThenRemaining(t *testing.T) {
	tags := []string{"n0", "n1", "n2", "n3", "n4", "n5", "n6", "n7", "n8", "n9", "n10", "n11"}
	opts := AutoSelectOptions{
		Outbounds:     outboundRefs(tags...),
		SelectionMode: SelectionModeLatency,
		CheckInterval: badoption.Duration(300 * time.Second),
	}.normalized()

	scorer := newScorer(tags, opts)
	now := time.Unix(1700000000, 0)
	// Seed cached delays where slow nodes are first in order and fast nodes sit later.
	for i, tag := range tags {
		scorer.recordSample(tag, uint16(500-i*20), nil, now)
	}
	// Make n11 active initially
	scorer.activeTag = "n11"

	prober := newProber(opts, scorer, nil, urltest.NewHistoryStorage(), nil, nil, nil)
	var mu sync.Mutex
	var batches [][]string
	batch1Done := make(chan struct{}, 1)
	batch2Done := make(chan struct{}, 1)
	var batchCounter atomic.Int64

	prober.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		mu.Lock()
		if len(batches) == 0 {
			batches = append(batches, nil)
		}
		curIdx := int(batchCounter.Load())
		for len(batches) <= curIdx {
			batches = append(batches, nil)
		}
		batches[curIdx] = append(batches[curIdx], tag)
		mu.Unlock()
		return 60, nil
	}

	phase1, phase2 := prober.startupPhases()
	if len(phase1) != probeConcurrency || len(phase2) != len(tags)-probeConcurrency {
		t.Fatalf("expected phase split 8 / 4, got %d / %d", len(phase1), len(phase2))
	}
	if phase1[0] != "n11" {
		t.Fatalf("expected active node n11 first in phase1, got %v", phase1)
	}

	prober.runProbeBatch(context.Background(), phase1, now.Add(time.Second))
	batchCounter.Add(1)
	close(batch1Done)
	prober.runProbeBatch(context.Background(), phase2, now.Add(2*time.Second))
	close(batch2Done)
	<-batch1Done
	<-batch2Done

	mu.Lock()
	defer mu.Unlock()
	if len(batches) != 2 || len(batches[0]) != 8 || len(batches[1]) != 4 {
		t.Fatalf("expected 2 batches of 8 and 4 probes, got %v", batches)
	}
	seen := map[string]bool{}
	for _, b := range batches {
		for _, tag := range b {
			seen[tag] = true
		}
	}
	if len(seen) != len(tags) {
		t.Fatalf("expected all %d unique nodes probed across two phases, got %d", len(tags), len(seen))
	}
}

func TestProberCommitsCompletedResultsOnBatchDeadlineExceeded(t *testing.T) {
	now := time.Unix(1700000000, 0)
	opts := AutoSelectOptions{
		Outbounds: outboundRefs("n1", "n2", "n3"),
	}.normalized()
	hist := urltest.NewHistoryStorage()
	s := newScorer([]string{"n1", "n2", "n3"}, opts)
	p := newProber(opts, s, nil, hist, nil, nil, nil)
	p.nowFn = func() time.Time { return now }

	p.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		switch tag {
		case "n1":
			return 45, nil
		case "n2":
			return 70, nil
		default:
			<-ctx.Done()
			return 0, ctx.Err()
		}
	}

	batchCtx, cancel := context.WithTimeout(context.Background(), 120*time.Millisecond)
	defer cancel()

	delays := p.runProbeBatch(batchCtx, []string{"n1", "n2", "n3"}, now)
	if delays["n1"] != 45 || delays["n2"] != 70 {
		t.Fatalf("expected completed probes n1=45 and n2=70 preserved on deadline, got %v", delays)
	}
	total1, fails1, delay1 := s.sampleCounts("n1")
	total2, fails2, delay2 := s.sampleCounts("n2")
	total3, fails3, _ := s.sampleCounts("n3")
	if total1 != 1 || fails1 != 0 || delay1 != 45 {
		t.Fatalf("expected n1 recorded cleanly, got total=%d fails=%d delay=%d", total1, fails1, delay1)
	}
	if total2 != 1 || fails2 != 0 || delay2 != 70 {
		t.Fatalf("expected n2 recorded cleanly, got total=%d fails=%d delay=%d", total2, fails2, delay2)
	}
	if total3 != 0 || fails3 != 0 {
		t.Fatalf("expected deadline-canceled n3 not falsely marked failed, got total=%d fails=%d", total3, fails3)
	}
	if p.LastCheckTime().IsZero() {
		t.Fatalf("expected LastCheckTime to update when completed probes commit")
	}
}

func TestProberDefersInterfaceUpdatedAfterOfflineRecovery(t *testing.T) {
	cur := time.Unix(1_700_000_000, 0)
	var mu sync.Mutex
	getNow := func() time.Time {
		mu.Lock()
		defer mu.Unlock()
		return cur
	}
	advance := func(d time.Duration) {
		mu.Lock()
		cur = cur.Add(d)
		mu.Unlock()
	}

	opts := AutoSelectOptions{
		Outbounds: outboundRefs("n1", "n2"),
	}.normalized()
	s := newScorer([]string{"n1", "n2"}, opts)
	p := newProber(opts, s, nil, nil, nil, nil, nil)
	p.nowFn = getNow

	var probeRounds atomic.Int64
	doneCh := make(chan struct{}, 10)
	p.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		if tag == "n1" {
			probeRounds.Add(1)
			select {
			case doneCh <- struct{}{}:
			default:
			}
		}
		return 40, nil
	}

	p.Start(context.Background())
	defer p.Close()

	// Drain initial startup probe.
	select {
	case <-doneCh:
	case <-time.After(2 * time.Second):
		t.Fatalf("timed out waiting for startup probe")
	}

	// The callback precedes commit. Set the offline flag only after startup has published its state.
	p.probeMu.Lock()
	p.probeMu.Unlock()
	// Simulate post-offline state inside the 15s debounce window (with 120ms remaining).
	p.localOffline.Store(true)
	advance(minInterfaceDebounce - 120*time.Millisecond)
	p.InterfaceUpdated(context.Background())

	// Should not fire immediately before 120ms remaining elapses, then must fire via pendingInterfaceTimer.
	if rounds := probeRounds.Load(); rounds != 1 {
		t.Fatalf("expected no immediate probe while inside debounce window, got %d rounds", rounds)
	}
	select {
	case <-doneCh:
	case <-time.After(2 * time.Second):
		t.Fatalf("timed out waiting for deferred post-offline recovery probe")
	}
	if rounds := probeRounds.Load(); rounds != 2 {
		t.Fatalf("expected deferred recovery probe to run once, got %d rounds", rounds)
	}
}

func TestProberTriggerUrgentProbeRespectsCooldown(t *testing.T) {
	cur := time.Unix(1_700_000_000, 0)
	var mu sync.Mutex
	getNow := func() time.Time {
		mu.Lock()
		defer mu.Unlock()
		return cur
	}
	advance := func(d time.Duration) {
		mu.Lock()
		cur = cur.Add(d)
		mu.Unlock()
	}

	opts := AutoSelectOptions{
		Outbounds: outboundRefs("n1", "n2"),
	}.normalized()
	s := newScorer([]string{"n1", "n2"}, opts)
	p := newProber(opts, s, nil, nil, nil, nil, nil)
	p.nowFn = getNow
	p.mu.Lock()
	p.started = true
	p.ctx = context.Background()
	p.mu.Unlock()
	defer p.Close()

	var probeRounds atomic.Int64
	doneCh := make(chan struct{}, 10)
	p.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		if tag == "n2" {
			probeRounds.Add(1)
			select {
			case doneCh <- struct{}{}:
			default:
			}
		}
		return 50, nil
	}

	if !p.TriggerUrgentProbe("n2") {
		t.Fatalf("expected first TriggerUrgentProbe to run")
	}
	select {
	case <-doneCh:
	case <-time.After(2 * time.Second):
		t.Fatalf("timed out waiting for first urgent probe")
	}

	advance(5 * time.Second)
	if p.TriggerUrgentProbe("n2") {
		t.Fatalf("expected TriggerUrgentProbe inside 10s cooldown to be rejected")
	}

	advance(5 * time.Second)
	if !p.TriggerUrgentProbe("n2") {
		t.Fatalf("expected TriggerUrgentProbe after 10s cooldown to run")
	}
	select {
	case <-doneCh:
	case <-time.After(2 * time.Second):
		t.Fatalf("timed out waiting for post-cooldown urgent probe")
	}
	if rounds := probeRounds.Load(); rounds != 2 {
		t.Fatalf("expected 2 urgent probe rounds total, got %d", rounds)
	}
}

func TestProberDeviceWakeProbesLightweightSubsetWithCooldown(t *testing.T) {
	cur := time.Unix(1_700_000_000, 0)
	var mu sync.Mutex
	getNow := func() time.Time {
		mu.Lock()
		defer mu.Unlock()
		return cur
	}
	advance := func(d time.Duration) {
		mu.Lock()
		cur = cur.Add(d)
		mu.Unlock()
	}

	tags := []string{"n1", "n2", "n3", "n4", "n5"}
	opts := AutoSelectOptions{
		Outbounds:     outboundRefs(tags...),
		SelectionMode: SelectionModeLatency,
		CheckInterval: badoption.Duration(300 * time.Second),
	}.normalized()
	s := newScorer(tags, opts)
	s.recordSample("n1", 80, nil, cur)
	s.recordSample("n2", 120, nil, cur)
	s.evaluate(cur, nil)

	p := newProber(opts, s, nil, urltest.NewHistoryStorage(), nil, nil, nil)
	p.nowFn = getNow
	p.mu.Lock()
	p.started = true
	p.ctx = context.Background()
	p.nextCheckAt = cur.Add(300 * time.Second)
	p.mu.Unlock()
	defer p.Close()

	var failTopThree atomic.Bool
	var probedMu sync.Mutex
	var probedTags []string
	var switchCount atomic.Int64
	batchDone := make(chan struct{}, 10)
	p.onSwitchFn = func() {
		switchCount.Add(1)
	}
	p.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		probedMu.Lock()
		probedTags = append(probedTags, tag)
		probedMu.Unlock()
		if failTopThree.Load() && (tag == "n1" || tag == "n2" || tag == "n3") {
			return 0, errTestFail
		}
		if tag == "n2" {
			return 20, nil
		}
		if tag == "n4" {
			return 40, nil
		}
		if tag == "n5" {
			return 90, nil
		}
		return 60, nil
	}
	p.onPersistFn = func() {
		select {
		case batchDone <- struct{}{}:
		default:
		}
	}

	// 1. Device wake probes ONLY active node n1 when healthy, never pre-switches or resets 300s schedule.
	if !p.OnDeviceWake() {
		t.Fatalf("expected OnDeviceWake to trigger active health verification")
	}
	deadlineWait := time.Now().Add(2 * time.Second)
	for time.Now().Before(deadlineWait) {
		if !p.IsChecking() {
			probedMu.Lock()
			c := len(probedTags)
			probedMu.Unlock()
			if c > 0 {
				break
			}
		}
		time.Sleep(10 * time.Millisecond)
	}
	p.probeMu.Lock()
	p.probeMu.Unlock()

	probedMu.Lock()
	gotProbed := append([]string(nil), probedTags...)
	probedTags = nil
	probedMu.Unlock()
	if len(gotProbed) != 1 || gotProbed[0] != "n1" {
		t.Fatalf("expected OnDeviceWake when active healthy to probe ONLY n1, got %v", gotProbed)
	}
	if s.activeTagSnapshot() != "n1" || switchCount.Load() != 0 {
		t.Fatalf("expected wake check not to pre-switch healthy n1 before 300s, active=%q switches=%d", s.activeTagSnapshot(), switchCount.Load())
	}
	if rem := p.NextCheckRemainingSec(cur); rem != 300 {
		t.Fatalf("expected 300s periodic countdown untouched on healthy wake check, got %ds", rem)
	}

	// 2. Call within 30s cooldown must be rejected.
	advance(10 * time.Second)
	if p.OnDeviceWake() {
		t.Fatalf("expected OnDeviceWake within 30s cooldown to be suppressed")
	}

	// 3. Past 30s cooldown when active n1 fails -> probes backups and fails over to healthy n4.
	advance(25 * time.Second)
	failTopThree.Store(true)
	if !p.OnDeviceWake() {
		t.Fatalf("expected OnDeviceWake past cooldown to trigger")
	}
	select {
	case <-batchDone:
	case <-time.After(2 * time.Second):
		t.Fatalf("timed out waiting for wake full-group fallback probe")
	}
	p.probeMu.Lock()
	p.probeMu.Unlock()
	if s.activeTagSnapshot() != "n4" {
		t.Fatalf("expected wake verification to fail over to healthy n4 when active n1 died, got %q", s.activeTagSnapshot())
	}
}

func TestProberActiveBlipConfirmationPreventsFalseSwitchWhenTrafficRecent(t *testing.T) {
	now := time.Unix(1_700_000_000, 0)
	opts := AutoSelectOptions{
		Outbounds:     outboundRefs("n1", "n2"),
		SelectionMode: SelectionModePriority,
	}.normalized()
	s := newScorer([]string{"n1", "n2"}, opts)
	s.recordSample("n1", 40, nil, now)
	s.recordSample("n2", 80, nil, now)
	s.evaluate(now, nil)

	p := newProber(opts, s, nil, nil, nil, nil, nil)
	p.nowFn = func() time.Time { return now }
	p.recentTrafficSuccessFn = func(tag string, _ time.Time) bool {
		return tag == "n1"
	}

	var n1Attempts atomic.Int32
	var forceFailBoth atomic.Bool
	p.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		if tag == "n1" {
			attempt := n1Attempts.Add(1)
			if forceFailBoth.Load() || attempt == 1 {
				return 0, errTestFail
			}
			return 45, nil
		}
		return 80, nil
	}

	// Single probe blip on active node with recent real traffic -> confirms immediately and keeps n1 active!
	p.runProbeBatch(context.Background(), []string{"n1", "n2"}, now.Add(5*time.Second))
	if n1Attempts.Load() != 2 {
		t.Fatalf("expected confirmation retry on n1 blip, got %d attempts", n1Attempts.Load())
	}
	if s.activeTagSnapshot() != "n1" {
		t.Fatalf("expected n1 to stay active after confirmation probe passed, got %q", s.activeTagSnapshot())
	}

	// When both initial probe AND confirmation probe fail -> must fail over to n2 immediately!
	forceFailBoth.Store(true)
	p.runProbeBatch(context.Background(), []string{"n1", "n2"}, now.Add(15*time.Second))
	if s.activeTagSnapshot() != "n2" {
		t.Fatalf("expected immediate failover to n2 when confirmation probe also failed, got %q", s.activeTagSnapshot())
	}
}

func TestScheduledAllFailedRoundRetriedOnlyOnce(t *testing.T) {
	now := time.Now()
	names := []string{"a", "b", "c"}
	cfg := AutoSelectOptions{Outbounds: outboundRefs(names...), CheckInterval: badoption.Duration(300 * time.Second)}.normalized()
	s := newScorer(names, cfg)
	for _, name := range names {
		s.recordSample(name, 60, nil, now)
	}
	s.evaluate(now, nil)
	p := newProber(cfg, s, nil, nil, nil, nil, nil)
	p.nowFn = func() time.Time { return now }
	p.checkTicker = time.NewTicker(cfg.checkInterval)
	defer p.checkTicker.Stop()
	var attempts atomic.Int32
	p.probeFn = func(context.Context, string) (uint16, error) {
		attempts.Add(1)
		return 0, errTestFail
	}
	p.runProbeBatch(context.Background(), names, now)
	if attempts.Load() != 2*int32(len(names)) || s.activeTagSnapshot() != "a" {
		t.Fatal("failed members must be retried once in-round without jumping to a dead backup")
	}
	if _, fails, _ := s.sampleCounts("a"); fails == 0 || p.NextCheckRemainingSec(now) != 300 {
		t.Fatal("confirmed failure must be recorded and restore normal cadence")
	}
	p.probeFn = func(context.Context, string) (uint16, error) { return 66, nil }
	p.runProbeBatch(context.Background(), names, now.Add(time.Second))
	if !s.isCurrentActiveHealthy() {
		t.Fatal("recovery lost")
	}
}
