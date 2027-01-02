package autoselect

import (
	"context"
	"errors"
	"sync"
	"sync/atomic"
	"time"

	customUrltest "libcore/protocol/urltest"

	"github.com/sagernet/sing-box/adapter"
	singUrltest "github.com/sagernet/sing-box/common/urltest"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing/common/batch"
	N "github.com/sagernet/sing/common/network"
	"github.com/sagernet/sing/common/x/list"
	"github.com/sagernet/sing/service/pause"
)

const (
	probeConcurrency        = 8
	minProbeConcurrency     = 1
	maxProbeConcurrency     = 16
	probeTimeout            = 5 * time.Second
	minInterfaceDebounce    = 15 * time.Second
	minWakeProbeCooldown    = 30 * time.Second
	recentTrafficBlipWindow = 30 * time.Second
)

type probeOutcome struct {
	tag   string
	delay uint16
	err   error
}

type probeBatchOptions struct {
	verifyOnly              bool
	startup                 bool
	confirmActiveBlip       bool
	deferOptimizationIfBusy bool
}

type prober struct {
	ctx              context.Context
	cfg              normalizedConfig
	scorer           *scorer
	passive          *passiveTracker
	history          *singUrltest.HistoryStorage
	pauseMgr         pause.Manager
	logger           log.Logger
	link             string
	getOutFn         func(tag string) adapter.Outbound
	onSwitchFn       func()
	onPersistFn      func()
	onProbeSuccessFn func(tag string)

	// Injectable hooks for deterministic unit testing
	probeFn                func(ctx context.Context, tag string) (uint16, error)
	connectivityCheckFn    func(ctx context.Context) bool
	recentTrafficSuccessFn func(tag string, now time.Time) bool
	isBulkTransferActiveFn func(tag string, now time.Time) bool
	nowFn                  func() time.Time

	checking     atomic.Bool
	localOffline atomic.Bool

	probeMu                sync.Mutex
	mu                     sync.Mutex
	started                bool
	closed                 bool
	closeCh                chan struct{}
	cancelFn               context.CancelFunc
	lastCheckAt            time.Time
	nextCheckAt            time.Time
	lastInterfaceAt        time.Time
	lastUrgentProbeAt      time.Time
	lastWakeProbeAt        time.Time
	hadRealInterfaceUpdate bool
	pendingInterfaceTimer  *time.Timer
	pendingInterfaceCtx    context.Context
	checkDoneMu            sync.Mutex
	checkDoneCh            chan struct{}
	checkingAll            bool

	massFailurePending bool // protected by probeMu
	checkTicker        *time.Ticker
	rotateTicker       *time.Ticker
	pauseCallbacks     []*list.Element[pause.Callback]
}

func newProber(
	cfg normalizedConfig,
	s *scorer,
	passive *passiveTracker,
	history *singUrltest.HistoryStorage,
	pauseMgr pause.Manager,
	logger log.Logger,
	getOutFn func(tag string) adapter.Outbound,
) *prober {
	link := cfg.url
	if link == "" {
		link = customUrltest.DefaultCFURL
	}
	p := &prober{
		cfg:      cfg,
		scorer:   s,
		passive:  passive,
		history:  history,
		pauseMgr: pauseMgr,
		logger:   logger,
		link:     link,
		getOutFn: getOutFn,
		nowFn:    time.Now,
		closeCh:  make(chan struct{}),
	}
	p.probeFn = p.defaultProbe
	p.connectivityCheckFn = p.defaultConnectivityCheck
	return p
}

func (p *prober) now() time.Time {
	if p != nil && p.nowFn != nil {
		return p.nowFn()
	}
	return time.Now()
}

func (p *prober) IsChecking() bool     { return p.checking.Load() }
func (p *prober) IsLocalOffline() bool { return p.localOffline.Load() }

func (p *prober) LastCheckTime() time.Time {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.lastCheckAt
}

func (p *prober) NextCheckRemainingSec(now time.Time) int {
	p.mu.Lock()
	next := p.nextCheckAt
	p.mu.Unlock()
	if next.IsZero() {
		return int(p.cfg.checkInterval.Seconds())
	}
	rem := int(next.Sub(now).Seconds())
	if rem < 0 {
		return 0
	}
	return rem
}

func (p *prober) allTargets() []string {
	if p.scorer == nil {
		return nil
	}
	p.scorer.mu.RLock()
	defer p.scorer.mu.RUnlock()
	return append([]string(nil), p.scorer.order...)
}

func (p *prober) effectiveConcurrency() int {
	if p != nil && p.cfg.probeConcurrency > 0 {
		return p.cfg.probeConcurrency
	}
	return probeConcurrency
}

func (p *prober) effectiveProbeTimeout() time.Duration {
	if p != nil && p.cfg.probeTimeout > 0 {
		return p.cfg.probeTimeout
	}
	return probeTimeout
}

func (p *prober) startupPhases() ([]string, []string) {
	if p.scorer == nil {
		return nil, nil
	}
	return p.scorer.startupPhaseSplit(p.effectiveConcurrency())
}

func (p *prober) resetCheckScheduleLocked(now time.Time) {
	p.nextCheckAt = now.Add(p.cfg.checkInterval)
	if p.checkTicker != nil {
		p.checkTicker.Reset(p.cfg.checkInterval)
	}
}

func (p *prober) Start(parent context.Context) {
	p.mu.Lock()
	if p.started || p.closed {
		p.mu.Unlock()
		return
	}
	p.started = true
	if parent == nil {
		parent = context.Background()
	}
	ctx, cancel := context.WithCancel(parent)
	p.ctx = ctx
	p.cancelFn = cancel
	now := p.now()
	// Suppress immediate startup interface-update echoes so cold start only probes once.
	p.lastInterfaceAt = now
	p.nextCheckAt = now.Add(p.cfg.checkInterval)
	closeCh := p.closeCh
	initialDelay := 200 * time.Millisecond
	if p.scorer != nil && p.scorer.hasWarmState() {
		initialDelay = 300 * time.Millisecond
	}
	p.mu.Unlock()

	p.startSchedulers(ctx)

	go func() {
		timer := time.NewTimer(initialDelay)
		defer timer.Stop()
		select {
		case <-closeCh:
			return
		case <-ctx.Done():
			return
		case <-timer.C:
		}
		phase1, phase2 := p.startupPhases()
		startupOpts := probeBatchOptions{
			confirmActiveBlip:       true,
			deferOptimizationIfBusy: true,
		}
		if p.cfg.selectionMode == SelectionModeLatency {
			// Order warm candidates first but let all workers share one decision.
			startupOpts.startup = true
			p.runProbeBatchWithOpts(ctx, append(phase1, phase2...), time.Time{}, startupOpts)
			return
		}
		p.runProbeBatchWithOpts(ctx, phase1, time.Time{}, startupOpts)
		if len(phase2) > 0 && ctx.Err() == nil {
			p.runProbeBatchWithOpts(ctx, phase2, time.Time{}, startupOpts)
		}
	}()
}

func (p *prober) Touch() {
	p.mu.Lock()
	started := p.started
	hasTickers := p.checkTicker != nil
	ctx := p.ctx
	p.mu.Unlock()
	if started && !hasTickers {
		p.startSchedulers(ctx)
	}
}

func (p *prober) startSchedulers(ctx context.Context) {
	p.mu.Lock()
	if p.closed || p.checkTicker != nil {
		p.mu.Unlock()
		return
	}

	registerTicker := func(d time.Duration) *time.Ticker {
		t := time.NewTicker(d)
		if p.pauseMgr != nil {
			cb := pause.RegisterTicker(p.pauseMgr, t, d, nil)
			p.pauseCallbacks = append(p.pauseCallbacks, cb)
		}
		return t
	}

	p.checkTicker = registerTicker(p.cfg.checkInterval)
	if p.cfg.balanceEnabled && p.cfg.balanceMode == BalanceModeTimedRotation {
		p.rotateTicker = registerTicker(p.cfg.balanceInterval)
	}
	if p.pauseMgr != nil {
		cb := p.pauseMgr.RegisterCallback(func(event int) {
			if event == pause.EventDeviceWake || event == pause.EventNetworkWake {
				go p.OnDeviceWake()
			}
		})
		p.pauseCallbacks = append(p.pauseCallbacks, cb)
	}
	p.nextCheckAt = p.now().Add(p.cfg.checkInterval)

	checkT := p.checkTicker
	rotT := p.rotateTicker
	closeCh := p.closeCh
	p.mu.Unlock()

	if checkT != nil {
		go func() {
			for {
				select {
				case <-closeCh:
					return
				case <-checkT.C:
					if p.cfg.selectionMode == SelectionModeLatency {
						p.runScheduledLatencyCheck(ctx)
						continue
					}
					p.runProbeBatchWithOpts(ctx, p.allTargets(), time.Time{}, probeBatchOptions{
						confirmActiveBlip:       true,
						deferOptimizationIfBusy: true,
					})
				}
			}
		}()
	}

	if rotT != nil {
		go func() {
			for {
				select {
				case <-closeCh:
					return
				case <-rotT.C:
					p.scorer.advanceRotation(p.now(), p.passive)
				}
			}
		}()
	}
}

func (p *prober) Close() {
	p.mu.Lock()
	if p.closed {
		p.mu.Unlock()
		return
	}
	p.closed = true
	close(p.closeCh)
	if p.cancelFn != nil {
		p.cancelFn()
	}
	for _, t := range []*time.Ticker{p.checkTicker, p.rotateTicker} {
		if t != nil {
			t.Stop()
		}
	}
	pauseCallbacks := p.pauseCallbacks
	p.pauseCallbacks = nil
	p.checkTicker = nil
	p.rotateTicker = nil
	if p.pendingInterfaceTimer != nil {
		p.pendingInterfaceTimer.Stop()
		p.pendingInterfaceTimer = nil
	}
	p.pendingInterfaceCtx = nil
	p.mu.Unlock()

	for _, cb := range pauseCallbacks {
		if p.pauseMgr != nil && cb != nil {
			p.pauseMgr.UnregisterCallback(cb)
		}
	}
}

func (p *prober) isClosed() bool {
	p.mu.Lock()
	closed := p.closed
	p.mu.Unlock()
	return closed
}

const minUrgentProbeCooldown = 10 * time.Second

func (p *prober) InterfaceUpdated(ctx context.Context) {
	now := p.now()
	p.mu.Lock()
	if p.closed {
		p.mu.Unlock()
		return
	}
	if !p.lastInterfaceAt.IsZero() && now.Sub(p.lastInterfaceAt) < minInterfaceDebounce {
		if p.localOffline.Load() || p.hadRealInterfaceUpdate {
			remaining := minInterfaceDebounce - now.Sub(p.lastInterfaceAt)
			if remaining < 50*time.Millisecond {
				remaining = 50 * time.Millisecond
			}
			p.pendingInterfaceCtx = ctx
			if p.pendingInterfaceTimer == nil {
				p.pendingInterfaceTimer = time.AfterFunc(remaining, func() {
					p.mu.Lock()
					if p.closed {
						p.pendingInterfaceTimer = nil
						p.pendingInterfaceCtx = nil
						p.mu.Unlock()
						return
					}
					p.pendingInterfaceTimer = nil
					deferredCtx := p.ctx
					if deferredCtx == nil {
						deferredCtx = p.pendingInterfaceCtx
					}
					p.pendingInterfaceCtx = nil
					p.lastInterfaceAt = p.now()
					p.hadRealInterfaceUpdate = true
					p.mu.Unlock()

					if deferredCtx == nil {
						deferredCtx = context.Background()
					}
					p.checkAfterInterfaceChange(deferredCtx)
				})
			}
		}
		p.mu.Unlock()
		return
	}
	if p.pendingInterfaceTimer != nil {
		p.pendingInterfaceTimer.Stop()
		p.pendingInterfaceTimer = nil
	}
	p.pendingInterfaceCtx = nil
	p.lastInterfaceAt = now
	p.hadRealInterfaceUpdate = true
	baseCtx := p.ctx
	p.mu.Unlock()

	if baseCtx == nil {
		baseCtx = ctx
	}
	go func() {
		p.checkAfterInterfaceChange(baseCtx)
	}()
}

func (p *prober) checkAfterInterfaceChange(ctx context.Context) {
	if p.cfg.selectionMode == SelectionModeLatency && !p.localOffline.Load() && p.scorer.isCurrentActiveHealthy() {
		p.verifyActiveHealth(ctx, p.scorer.activeTagSnapshot())
		return
	}
	p.runProbeBatchWithOpts(ctx, p.allTargets(), time.Time{}, probeBatchOptions{
		confirmActiveBlip:       true,
		deferOptimizationIfBusy: true,
	})
}

func (p *prober) TriggerUrgentProbe(focusTag string) bool {
	if p == nil {
		return false
	}
	now := p.now()
	p.mu.Lock()
	if p.closed || !p.started {
		p.mu.Unlock()
		return false
	}
	if !p.lastUrgentProbeAt.IsZero() && now.Sub(p.lastUrgentProbeAt) < minUrgentProbeCooldown {
		p.mu.Unlock()
		return false
	}
	p.lastUrgentProbeAt = now
	baseCtx := p.ctx
	p.mu.Unlock()

	if baseCtx == nil {
		baseCtx = context.Background()
	}
	go func() {
		p.verifyActiveHealth(baseCtx, focusTag)
	}()
	return true
}

func (p *prober) OnDeviceWake() bool {
	if p == nil {
		return false
	}
	now := p.now()
	p.mu.Lock()
	if p.closed || !p.started {
		p.mu.Unlock()
		return false
	}
	if (!p.lastWakeProbeAt.IsZero() && now.Sub(p.lastWakeProbeAt) < minWakeProbeCooldown) ||
		(!p.lastCheckAt.IsZero() && now.Sub(p.lastCheckAt) < minWakeProbeCooldown) {
		p.mu.Unlock()
		return false
	}
	p.lastWakeProbeAt = now
	baseCtx := p.ctx
	p.mu.Unlock()

	if baseCtx == nil {
		baseCtx = context.Background()
	}
	activeTag := ""
	if p.scorer != nil {
		activeTag = p.scorer.activeTagSnapshot()
	}
	go func() {
		if activeTag != "" {
			p.verifyActiveHealth(baseCtx, activeTag)
			return
		}
		p.runProbeBatchWithOpts(baseCtx, p.allTargets(), time.Time{}, probeBatchOptions{
			confirmActiveBlip:       true,
			deferOptimizationIfBusy: true,
		})
	}()
	return true
}

func (p *prober) ProbePinnedMemberAsync(tag string) {
	if p == nil || tag == "" {
		return
	}
	p.mu.Lock()
	if p.closed || !p.started {
		p.mu.Unlock()
		return
	}
	baseCtx := p.ctx
	p.mu.Unlock()
	if baseCtx == nil {
		baseCtx = context.Background()
	}
	go p.probePinnedMember(baseCtx, tag)
}

func (p *prober) probePinnedMember(ctx context.Context, tag string) {
	if p == nil || tag == "" || ctx.Err() != nil || p.isClosed() {
		return
	}
	if p.scorer == nil || p.scorer.pinned() != tag {
		return
	}
	delay, err := p.probeFn(ctx, tag)
	if p.isClosed() || ctx.Err() != nil || p.scorer.pinned() != tag {
		return
	}
	now := p.now()
	ok := p.scorer.recordPinnedProbeResult(tag, delay, err, now)
	if ok {
		if p.onProbeSuccessFn != nil {
			p.onProbeSuccessFn(tag)
		}
		if p.history != nil {
			p.history.StoreURLTestHistory(tag, &adapter.URLTestHistory{
				Time:  now,
				Delay: delay,
			})
		}
	} else if p.history != nil {
		p.history.DeleteURLTestHistory(tag)
	}
	if p.history != nil {
		p.history.NotifyUpdated()
	}
	if p.onPersistFn != nil {
		p.onPersistFn()
	}
}

func (p *prober) CheckAllNow(ctx context.Context) {
	if ctx == nil {
		ctx = p.ctx
		if ctx == nil {
			ctx = context.Background()
		}
	}
	if p.cfg.selectionMode == SelectionModeLatency {
		p.checkDoneMu.Lock()
		done, full := p.checkDoneCh, p.checkingAll
		p.checkDoneMu.Unlock()
		if done != nil && full {
			select {
			case <-ctx.Done():
			case <-done:
			}
			return
		}
	}
	p.runProbeBatch(ctx, p.allTargets(), time.Time{})
}

func (p *prober) defaultProbe(ctx context.Context, tag string) (uint16, error) {
	if p.getOutFn == nil {
		return 0, errors.New("outbound manager unavailable")
	}
	ob := p.getOutFn(tag)
	if ob == nil {
		return 0, errors.New("outbound not found")
	}
	return customUrltest.ProbeOutbound(ctx, ob, p.link, p.effectiveProbeTimeout())
}

// Called under probeMu. Preserve the last known carrier across a transient
// network handover. One full retry uses the existing scheduler; a second
// failed round is applied normally. Never reschedule while locally offline.
func (p *prober) deferMassFailure(ctx context.Context, total, succeeded int, now time.Time) bool {
	if succeeded > 0 {
		p.massFailurePending = false
		return false
	}
	if total < 2 {
		return false
	}
	offline := p.connectivityCheckFn != nil && !p.connectivityCheckFn(ctx)
	p.localOffline.Store(offline)
	p.mu.Lock()
	defer p.mu.Unlock()
	if offline {
		p.massFailurePending = false
		p.resetCheckScheduleLocked(now)
		return true
	}
	if p.massFailurePending || p.checkTicker == nil || p.closed || !p.scorer.isCurrentActiveHealthy() {
		return false
	}
	p.massFailurePending = true
	retry := min(8*time.Second, p.cfg.checkInterval)
	if retry <= 0 {
		retry = 8 * time.Second
	}
	p.nextCheckAt = p.now().Add(retry)
	p.checkTicker.Reset(retry)
	return true
}

func (p *prober) defaultConnectivityCheck(ctx context.Context) bool {
	return p.pauseMgr == nil || !p.pauseMgr.IsPaused()
}

func (p *prober) runProbeBatch(ctx context.Context, targets []string, now time.Time) map[string]uint16 {
	return p.runProbeBatchWithOpts(ctx, targets, now, probeBatchOptions{
		confirmActiveBlip:       true,
		deferOptimizationIfBusy: false,
	})
}

func (p *prober) runProbeBatchWithOptions(ctx context.Context, targets []string, now time.Time, confirmActiveBlip bool) map[string]uint16 {
	return p.runProbeBatchWithOpts(ctx, targets, now, probeBatchOptions{
		confirmActiveBlip:       confirmActiveBlip,
		deferOptimizationIfBusy: false,
	})
}

func (p *prober) runProbeBatchWithOpts(ctx context.Context, targets []string, now time.Time, opts probeBatchOptions) map[string]uint16 {
	if len(targets) == 0 {
		return nil
	}
	if ctx == nil {
		ctx = context.Background()
	}

	p.probeMu.Lock()
	defer p.probeMu.Unlock()

	if opts.startup && !p.LastCheckTime().IsZero() {
		return nil // manual full check already finished before the startup timer
	}
	return p.runProbeBatchLocked(ctx, targets, now, opts)
}

func (p *prober) beginCheckingLocked(full bool) chan struct{} {
	p.checkDoneMu.Lock()
	doneCh := make(chan struct{})
	p.checkDoneCh = doneCh
	p.checkingAll = full
	p.checking.Store(true)
	p.checkDoneMu.Unlock()
	return doneCh
}

func (p *prober) endCheckingLocked(doneCh chan struct{}) {
	p.checking.Store(false)
	p.checkDoneMu.Lock()
	close(doneCh)
	if p.checkDoneCh == doneCh {
		p.checkDoneCh = nil
	}
	p.checkDoneMu.Unlock()
}

// verifyActiveHealth probes only the current active node so wake/anomaly checks never trigger
// pre-interval latency optimization switches or reset the periodic check timer when active is healthy.
// Only when the active node fails verification does it probe backups and fail over.
func (p *prober) verifyActiveHealth(ctx context.Context, focusTag string) {
	if ctx == nil {
		ctx = context.Background()
	}

	p.probeMu.Lock()
	defer p.probeMu.Unlock()

	if ctx.Err() != nil || p.isClosed() {
		return
	}

	activeTag := ""
	if p.scorer != nil {
		activeTag = p.scorer.activeTagSnapshot()
	}
	if activeTag == "" {
		activeTag = focusTag
	}
	if activeTag == "" {
		p.runProbeBatchLocked(ctx, p.allTargets(), time.Time{}, probeBatchOptions{
			confirmActiveBlip:       true,
			deferOptimizationIfBusy: true,
		})
		return
	}

	doneCh := p.beginCheckingLocked(false)
	defer p.endCheckingLocked(doneCh)

	if p.cfg.selectionMode == SelectionModeLatency {
		if focusTag != "" && activeTag != focusTag {
			return
		}
		p.runLatencyRound(ctx, p.allTargets(), time.Time{}, activeTag, probeBatchOptions{verifyOnly: true})
		return
	}

	delay, err := p.probeFn(ctx, activeTag)
	if (err != nil || delay == 0) && p.recentTrafficSuccessFn != nil && p.recentTrafficSuccessFn(activeTag, p.now()) && ctx.Err() == nil {
		delay, err = p.probeFn(ctx, activeTag)
	}
	if p.isClosed() {
		return
	}
	deadlineExceeded := errors.Is(ctx.Err(), context.DeadlineExceeded)
	if ctx.Err() != nil && !deadlineExceeded {
		return
	}
	if deadlineExceeded && err != nil &&
		(errors.Is(err, context.DeadlineExceeded) || errors.Is(err, context.Canceled)) {
		return
	}

	now := p.now()
	if err == nil && delay > 0 {
		p.massFailurePending = false
		p.localOffline.Store(false)
		p.scorer.recordSample(activeTag, delay, nil, now)
		if p.onProbeSuccessFn != nil {
			p.onProbeSuccessFn(activeTag)
		}
		if p.history != nil {
			p.history.StoreURLTestHistory(activeTag, &adapter.URLTestHistory{
				Time:  now,
				Delay: delay,
			})
			p.history.NotifyUpdated()
		}
		return
	}

	// Active node failed health verification: collect backup targets and fail over to a healthy node.
	allTargets := p.allTargets()
	others := make([]string, 0, len(allTargets))
	seen := map[string]bool{activeTag: true}
	for _, t := range allTargets {
		if t != "" && !seen[t] {
			seen[t] = true
			others = append(others, t)
		}
	}

	if len(others) == 0 {
		if p.connectivityCheckFn != nil && !p.connectivityCheckFn(ctx) {
			p.localOffline.Store(true)
			return
		}
		p.localOffline.Store(false)
		p.scorer.recordSample(activeTag, delay, err, now)
		if p.history != nil {
			p.history.DeleteURLTestHistory(activeTag)
			p.history.NotifyUpdated()
		}
		if p.onPersistFn != nil {
			p.onPersistFn()
		}
		return
	}

	var earlyMu sync.Mutex
	recordedEarly := make(map[string]bool, len(others)+1)
	var activeFailureRecorded atomic.Bool

	b, _ := batch.New[probeOutcome](ctx, batch.WithConcurrencyNum[probeOutcome](p.effectiveConcurrency()))
	for _, tag := range others {
		memberTag := tag
		b.Go(memberTag, func() (probeOutcome, error) {
			bDelay, bErr := p.probeFn(ctx, memberTag)
			if bErr != nil || bDelay == 0 {
				return probeOutcome{tag: memberTag, delay: bDelay, err: bErr}, nil
			}
			if activeFailureRecorded.CompareAndSwap(false, true) {
				failNow := p.now()
				earlyMu.Lock()
				recordedEarly[activeTag] = true
				earlyMu.Unlock()
				p.scorer.recordSample(activeTag, delay, err, failNow)
				if p.history != nil {
					p.history.DeleteURLTestHistory(activeTag)
				}
			}
			earlyMu.Lock()
			recordedEarly[memberTag] = true
			earlyMu.Unlock()
			p.recordProbeProgress(memberTag, bDelay, p.now())
			return probeOutcome{tag: memberTag, delay: bDelay, err: bErr}, nil
		})
	}
	resMap, _ := b.WaitAndGetResult()
	if p.isClosed() {
		return
	}
	deadlineExceeded = errors.Is(ctx.Err(), context.DeadlineExceeded)
	if ctx.Err() != nil && !deadlineExceeded {
		return
	}

	finishNow := p.now()
	outcomes := make([]probeOutcome, 0, len(others)+1)
	outcomes = append(outcomes, probeOutcome{tag: activeTag, delay: delay, err: err})
	successCount := 0
	for _, tag := range others {
		if r, ok := resMap[tag]; ok && r.Err == nil {
			out := r.Value
			if deadlineExceeded && out.err != nil &&
				(errors.Is(out.err, context.DeadlineExceeded) || errors.Is(out.err, context.Canceled)) {
				continue
			}
			outcomes = append(outcomes, out)
			if out.err == nil && out.delay > 0 {
				successCount++
			}
		}
	}

	if p.deferMassFailure(ctx, len(outcomes), successCount, finishNow) {
		return
	}
	p.localOffline.Store(false)

	p.mu.Lock()
	p.lastCheckAt = finishNow
	p.resetCheckScheduleLocked(finishNow)
	p.mu.Unlock()

	for _, out := range outcomes {
		earlyMu.Lock()
		alreadyRecorded := recordedEarly[out.tag]
		earlyMu.Unlock()
		if alreadyRecorded {
			continue
		}
		p.scorer.recordSample(out.tag, out.delay, out.err, finishNow)
		if out.err == nil && out.delay > 0 && p.onProbeSuccessFn != nil {
			p.onProbeSuccessFn(out.tag)
		}
		if p.history != nil {
			if out.err == nil && out.delay > 0 {
				p.history.StoreURLTestHistory(out.tag, &adapter.URLTestHistory{
					Time:  finishNow,
					Delay: out.delay,
				})
			} else {
				p.history.DeleteURLTestHistory(out.tag)
			}
		}
	}

	_, _, switched, _ := p.scorer.evaluateWithTransition(finishNow, p.passive)
	if p.history != nil {
		p.history.NotifyUpdated()
	}
	if switched && p.onSwitchFn != nil {
		p.onSwitchFn()
	}
	if p.onPersistFn != nil {
		p.onPersistFn()
	}
}

func (p *prober) runProbeBatchLocked(ctx context.Context, targets []string, now time.Time, opts probeBatchOptions) map[string]uint16 {
	if len(targets) == 0 || ctx.Err() != nil {
		return nil
	}

	// Deduplicate targets while preserving order, placing the active node first so failover reacts early.
	uniq := make([]string, 0, len(targets))
	seen := make(map[string]bool, len(targets))
	for _, tag := range targets {
		if tag != "" && !seen[tag] {
			seen[tag] = true
			uniq = append(uniq, tag)
		}
	}
	if len(uniq) == 0 {
		return nil
	}
	activeAtStart := p.scorer.activeTagSnapshot()
	if activeAtStart != "" {
		for idx, tag := range uniq {
			if tag == activeAtStart && idx > 0 {
				copy(uniq[1:idx+1], uniq[0:idx])
				uniq[0] = activeAtStart
				break
			}
		}
	}

	doneCh := p.beginCheckingLocked(true)
	defer p.endCheckingLocked(doneCh)

	if p.cfg.selectionMode == SelectionModeLatency {
		return p.runLatencyRound(ctx, uniq, now, activeAtStart, opts)
	}

	var earlyMu sync.Mutex
	recordedEarly := make(map[string]bool, len(uniq))
	var activeFailedInRound atomic.Bool
	var activeFailureMu sync.Mutex
	var activeFailureErr error
	var activeFailureRecorded atomic.Bool

	b, _ := batch.New[probeOutcome](ctx, batch.WithConcurrencyNum[probeOutcome](p.effectiveConcurrency()))
	for _, tag := range uniq {
		memberTag := tag
		b.Go(memberTag, func() (probeOutcome, error) {
			delay, err := p.probeFn(ctx, memberTag)
			if (err != nil || delay == 0) && opts.confirmActiveBlip && memberTag == activeAtStart && activeAtStart != "" &&
				p.recentTrafficSuccessFn != nil && p.recentTrafficSuccessFn(memberTag, p.now()) && ctx.Err() == nil {
				delay, err = p.probeFn(ctx, memberTag)
			}
			if err != nil || delay == 0 {
				if memberTag == activeAtStart && activeAtStart != "" {
					activeFailureMu.Lock()
					activeFailureErr = err
					activeFailureMu.Unlock()
					activeFailedInRound.Store(true)
				}
				return probeOutcome{tag: memberTag, delay: delay, err: err}, nil
			}
			allowEarlyPromotion := !p.scorer.isCurrentActiveHealthy() || activeFailedInRound.Load()
			if allowEarlyPromotion {
				if activeFailedInRound.Load() && activeAtStart != "" && activeFailureRecorded.CompareAndSwap(false, true) {
					activeFailureMu.Lock()
					afErr := activeFailureErr
					activeFailureMu.Unlock()
					failNow := p.now()
					earlyMu.Lock()
					recordedEarly[activeAtStart] = true
					earlyMu.Unlock()
					p.scorer.recordSample(activeAtStart, 0, afErr, failNow)
					if p.history != nil {
						p.history.DeleteURLTestHistory(activeAtStart)
					}
				}
				earlyMu.Lock()
				recordedEarly[memberTag] = true
				earlyMu.Unlock()
				p.recordProbeProgress(memberTag, delay, p.now())
			}
			return probeOutcome{tag: memberTag, delay: delay, err: err}, nil
		})
	}
	resMap, _ := b.WaitAndGetResult()
	if p.isClosed() {
		return nil
	}
	deadlineExceeded := errors.Is(ctx.Err(), context.DeadlineExceeded)
	if ctx.Err() != nil && !deadlineExceeded {
		return nil
	}

	if now.IsZero() {
		now = p.now()
	}

	outcomes := make([]probeOutcome, 0, len(uniq))
	successCount := 0
	delays := make(map[string]uint16, len(uniq))
	for _, tag := range uniq {
		if r, ok := resMap[tag]; ok && r.Err == nil {
			out := r.Value
			if deadlineExceeded && out.err != nil &&
				(errors.Is(out.err, context.DeadlineExceeded) || errors.Is(out.err, context.Canceled)) {
				continue
			}
			outcomes = append(outcomes, out)
			if out.err == nil && out.delay > 0 {
				successCount++
				delays[tag] = out.delay
			}
		}
	}
	if len(outcomes) == 0 {
		return nil
	}

	if p.deferMassFailure(ctx, len(outcomes), successCount, now) {
		return delays
	}
	p.localOffline.Store(false)

	p.mu.Lock()
	p.lastCheckAt = now
	p.resetCheckScheduleLocked(now)
	p.mu.Unlock()

	for _, out := range outcomes {
		earlyMu.Lock()
		alreadyRecorded := recordedEarly[out.tag]
		earlyMu.Unlock()
		if alreadyRecorded {
			continue
		}
		p.scorer.recordSample(out.tag, out.delay, out.err, now)
		if out.err == nil && out.delay > 0 && p.onProbeSuccessFn != nil {
			p.onProbeSuccessFn(out.tag)
		}
		if p.history != nil {
			if out.err == nil && out.delay > 0 {
				p.history.StoreURLTestHistory(out.tag, &adapter.URLTestHistory{
					Time:  now,
					Delay: out.delay,
				})
			} else {
				p.history.DeleteURLTestHistory(out.tag)
			}
		}
	}

	activeAtEnd := p.scorer.activeTagSnapshot()
	deferSwitch := opts.deferOptimizationIfBusy &&
		activeAtEnd != "" &&
		p.scorer.isCurrentActiveHealthy() &&
		p.isBulkTransferActiveFn != nil &&
		p.isBulkTransferActiveFn(activeAtEnd, now)
	switched := false
	if !deferSwitch {
		_, _, switched, _ = p.scorer.evaluateWithTransition(now, p.passive)
	}
	if p.history != nil {
		p.history.NotifyUpdated()
	}
	if switched && p.onSwitchFn != nil {
		p.onSwitchFn()
	}
	if p.onPersistFn != nil {
		p.onPersistFn()
	}
	return delays
}

func (p *prober) recordProbeProgress(tag string, delay uint16, now time.Time) {
	if delay == 0 {
		return
	}
	if now.IsZero() {
		now = p.now()
	}
	p.scorer.recordSample(tag, delay, nil, now)
	if p.onProbeSuccessFn != nil {
		p.onProbeSuccessFn(tag)
	}
	if p.history != nil {
		p.history.StoreURLTestHistory(tag, &adapter.URLTestHistory{
			Time:  now,
			Delay: delay,
		})
	}
	_, _, switched, _ := p.scorer.evaluateWithTransition(now, p.passive)
	if p.history != nil {
		p.history.NotifyUpdated()
	}
	if switched && p.onSwitchFn != nil {
		p.onSwitchFn()
	}
}

var _ = N.NetworkTCP
