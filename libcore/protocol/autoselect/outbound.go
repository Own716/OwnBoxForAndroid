package autoselect

import (
	"context"
	"errors"
	"net"
	"slices"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	customUrltest "libcore/protocol/urltest"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/adapter/outbound"
	"github.com/sagernet/sing-box/common/interrupt"
	singUrltest "github.com/sagernet/sing-box/common/urltest"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing/common"
	E "github.com/sagernet/sing/common/exceptions"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
	"github.com/sagernet/sing/service"
	"github.com/sagernet/sing/service/pause"
)

var (
	_ adapter.Outbound                      = (*AutoSelect)(nil)
	_ adapter.IPOnlyOutbound                = (*AutoSelect)(nil)
	_ adapter.ConnectionHandler             = (*AutoSelect)(nil)
	_ adapter.PacketConnectionHandler       = (*AutoSelect)(nil)
	_ adapter.InterfaceUpdateListener       = (*AutoSelect)(nil)
	_ adapter.Referrer                      = (*AutoSelect)(nil)
	_ customUrltest.StrategyGroupController = (*AutoSelect)(nil)
)

// RegisterAutoSelect registers the unified autoselect outbound type with sing-box.
func RegisterAutoSelect(registry *outbound.Registry) {
	outbound.Register(registry, TypeAutoSelect, func(ctx context.Context, router adapter.Router, logger log.ContextLogger, tag string, options AutoSelectOptions) (adapter.Outbound, error) {
		return NewAutoSelect(ctx, router, logger, tag, options)
	})
}

const (
	bulkTransferWindowSec = 4
	bulkTransferMinBytes  = 64 * 1024
	liveDataStallExempt   = 6 * time.Second
)

type dialFailState struct {
	count      int
	lastFailAt time.Time
}

type nodeTransferMeter struct {
	mu         sync.Mutex
	bucketSec  [bulkTransferWindowSec]int64
	bucketByte [bulkTransferWindowSec]int64
	lastDataAt time.Time
}

func (m *nodeTransferMeter) record(now time.Time, n int) {
	if m == nil || n <= 0 {
		return
	}
	if now.IsZero() {
		now = time.Now()
	}
	sec := now.Unix()
	idx := int(sec % bulkTransferWindowSec)
	if idx < 0 {
		idx += bulkTransferWindowSec
	}
	m.mu.Lock()
	if now.After(m.lastDataAt) {
		m.lastDataAt = now
	}
	if m.bucketSec[idx] != sec {
		m.bucketSec[idx] = sec
		m.bucketByte[idx] = 0
	}
	m.bucketByte[idx] += int64(n)
	m.mu.Unlock()
}

func (m *nodeTransferMeter) recentBytes(now time.Time) int64 {
	if m == nil {
		return 0
	}
	if now.IsZero() {
		now = time.Now()
	}
	sec := now.Unix()
	cutoff := sec - bulkTransferWindowSec + 1
	var total int64
	m.mu.Lock()
	for i := 0; i < bulkTransferWindowSec; i++ {
		if m.bucketSec[i] >= cutoff && m.bucketSec[i] <= sec {
			total += m.bucketByte[i]
		}
	}
	m.mu.Unlock()
	return total
}

func (m *nodeTransferMeter) lastActive() time.Time {
	if m == nil {
		return time.Time{}
	}
	m.mu.Lock()
	ts := m.lastDataAt
	m.mu.Unlock()
	return ts
}

type AutoSelect struct {
	outbound.Adapter
	ctx        context.Context
	router     adapter.Router
	outbound   adapter.OutboundManager
	connection adapter.ConnectionManager
	logger     log.Logger
	cfg        normalizedConfig
	tags       []string

	outboundsMu sync.RWMutex
	outbounds   map[string]adapter.Outbound

	scorer             *scorer
	passive            *passiveTracker
	prober             *prober
	history            *singUrltest.HistoryStorage
	interruptGroup     *interrupt.Group
	dialFailMu         sync.Mutex
	saveMu             sync.Mutex
	lastSavedState     persistedGroupState
	hasLastSavedState  bool
	dialFails          map[string]dialFailState
	noRespFails        map[string]dialFailState
	lastTrafficMu      sync.RWMutex
	lastTrafficSuccess map[string]time.Time
	transferMu         sync.RWMutex
	transferMeters     map[string]*nodeTransferMeter
	stallTimeout       time.Duration
	nowFn              func() time.Time
	initialDelays      map[string]uint16
	deferredScorerInit bool
	started            atomic.Bool
	closed             atomic.Bool
}

func NewAutoSelect(ctx context.Context, router adapter.Router, logger log.ContextLogger, tag string, options AutoSelectOptions) (*AutoSelect, error) {
	if len(options.Outbounds) == 0 {
		return nil, E.New("missing autoselect outbounds")
	}
	outboundMgr := service.FromContext[adapter.OutboundManager](ctx)
	if outboundMgr == nil {
		return nil, E.New("missing outbound manager")
	}
	tags, err := customUrltest.BindOutboundReferences(ctx, options.Outbounds)
	if err != nil {
		return nil, err
	}
	hasParamOutbound := slices.ContainsFunc(options.Outbounds, func(ref option.OutboundReference) bool {
		return len(ref.Parameters) > 0
	})

	history := service.PtrFromContext[singUrltest.HistoryStorage](ctx)
	if history == nil {
		history = singUrltest.NewHistoryStorage()
	}

	cfg := options.normalized()
	hasParamTier := false
	if len(options.Tiers) > 0 {
		boundTiers := make([][]string, len(options.Tiers))
		for i, tierRefs := range options.Tiers {
			if len(tierRefs) == 0 {
				continue
			}
			boundTiers[i] = make([]string, len(tierRefs))
			for j, ref := range tierRefs {
				if len(ref.Parameters) > 0 {
					hasParamTier = true
				}
				if err := adapter.BindOutboundReference(ctx, ref, &boundTiers[i][j]); err != nil {
					return nil, E.Cause(err, "tiers[", i, "][", j, "]")
				}
			}
		}
		cfg.tiers = boundTiers
	}

	var passive *passiveTracker
	if cfg.learnFromConnections || cfg.siteTTL > 0 {
		passive = newPassiveTracker(cfg.siteTTL)
		passive.siteOnly = !cfg.learnFromConnections
	}

	var initialDelays map[string]uint16
	if len(options.InitialDelays) > 0 {
		initialDelays = make(map[string]uint16, len(options.InitialDelays))
		for memberTag, delay := range options.InitialDelays {
			initialDelays[memberTag] = delay
		}
	}

	// Share the exact backing slice `tags` with Adapter.Dependencies() so
	// OutboundManager.resolveReferences() updates both in place before Start().
	g := &AutoSelect{
		Adapter:            outbound.NewAdapter(TypeAutoSelect, tag, []string{N.NetworkTCP, N.NetworkUDP}, tags),
		ctx:                ctx,
		router:             router,
		outbound:           outboundMgr,
		connection:         service.FromContext[adapter.ConnectionManager](ctx),
		logger:             logger,
		cfg:                cfg,
		tags:               tags,
		outbounds:          make(map[string]adapter.Outbound, len(tags)),
		passive:            passive,
		history:            history,
		interruptGroup:     interrupt.NewGroup(),
		dialFails:          make(map[string]dialFailState),
		noRespFails:        make(map[string]dialFailState),
		lastTrafficSuccess: make(map[string]time.Time),
		transferMeters:     make(map[string]*nodeTransferMeter, len(tags)),
		stallTimeout:       customUrltest.DefaultFirstByteStallTimeout,
		nowFn:              time.Now,
		initialDelays:      initialDelays,
	}

	if hasParamOutbound || hasParamTier {
		g.deferredScorerInit = true
		g.scorer = newScorer(nil, cfg)
	} else {
		g.initScorerState()
	}

	pauseMgr := service.FromContext[pause.Manager](ctx)
	g.prober = newProber(cfg, g.scorer, g.passive, history, pauseMgr, logger, g.outboundByTag)
	g.prober.onSwitchFn = func() {
		g.onActiveNodeSwitched()
		go g.saveState()
	}
	g.prober.onProbeSuccessFn = func(tag string) {
		g.resetDialFail(tag)
		g.resetNoRespFail(tag)
		if g.passive != nil {
			g.passive.ClearNodeFailure(tag)
		}
	}
	g.prober.onPersistFn = g.saveState
	g.prober.recentTrafficSuccessFn = g.hasRecentTrafficSuccess
	g.prober.isBulkTransferActiveFn = g.isBulkTransferActive
	return g, nil
}

func (g *AutoSelect) initScorerState() {
	g.resolveOutboundsLocked()
	g.scorer = newScorer(g.tags, g.cfg)
	g.scorer.liveData = g.hasRecentLiveData
	now := g.now()
	validMembers := make(map[string]bool, len(g.tags))
	for _, memberTag := range g.tags {
		if memberTag != "" {
			validMembers[memberTag] = true
		}
	}

	persistedLoaded := false
	if persisted, ok := loadPersistedGroupState(g.cfg.cacheKey, now); ok {
		modeMatches := persisted.SelectionMode == g.cfg.selectionMode ||
			(persisted.SelectionMode == "" && g.cfg.selectionMode == SelectionModeLatency)
		activeToRestore := ""
		if modeMatches {
			activeToRestore = persisted.ActiveTag
			if g.cfg.selectionMode == SelectionModeLatency {
				if validMembers[persisted.LastGoodTag] {
					g.scorer.lastGoodTag = persisted.LastGoodTag
					activeToRestore = persisted.LastGoodTag
				}
				if validMembers[persisted.FastestTag] && persisted.Delays[persisted.FastestTag] > 0 {
					g.scorer.fastestTag = persisted.FastestTag
					activeToRestore = persisted.FastestTag
				}
			}
		}
		persistedLoaded = g.scorer.restorePersisted(activeToRestore, persisted.Delays, now)
		if g.history != nil {
			for memberTag, delay := range persisted.Delays {
				if delay > 0 && validMembers[memberTag] {
					g.history.StoreURLTestHistory(memberTag, &adapter.URLTestHistory{
						Time:  now,
						Delay: delay,
					})
				}
			}
		}
		if g.cfg.siteTTL == 0 && len(persisted.Sites) > 0 {
			persisted.Sites = nil
			savePersistedGroupState(g.cfg.cacheKey, persisted)
		} else if modeMatches && g.passive != nil && len(persisted.Sites) > 0 {
			g.passive.ImportSites(persisted.Sites, validMembers, now)
		}
		g.saveMu.Lock()
		g.lastSavedState = clonePersistedGroupState(persisted)
		g.hasLastSavedState = true
		g.saveMu.Unlock()
	}

	if len(g.initialDelays) > 0 {
		for memberTag, delay := range g.initialDelays {
			if delay > 0 && (!persistedLoaded || !g.scorer.hasMemberDelay(memberTag)) {
				g.scorer.recordSample(memberTag, delay, nil, now)
				if g.history != nil {
					g.history.StoreURLTestHistory(memberTag, &adapter.URLTestHistory{
						Time:  now,
						Delay: delay,
					})
				}
			}
		}
	}

	// Fill any remaining un-seeded members from sing-box's runtime HistoryStorage.
	if g.history != nil {
		seededDelays := make(map[string]uint16)
		for _, memberTag := range g.tags {
			if h := g.history.LoadURLTestHistory(memberTag); h != nil && h.Delay > 0 && now.Sub(h.Time) <= persistedMaxAge {
				seededDelays[memberTag] = h.Delay
			}
		}
		if len(seededDelays) > 0 && g.scorer.activeTagSnapshot() == "" {
			g.scorer.restorePersisted("", seededDelays, now)
		}
	}

	if g.scorer.activeTagSnapshot() == "" {
		g.scorer.evaluate(now, g.passive)
	}
	if g.prober != nil {
		g.prober.scorer = g.scorer
		g.prober.cfg = g.cfg
	}
}

func (g *AutoSelect) now() time.Time {
	if g.nowFn != nil {
		return g.nowFn()
	}
	return time.Now()
}

func (g *AutoSelect) resolveOutboundsLocked() error {
	g.outboundsMu.Lock()
	defer g.outboundsMu.Unlock()
	for _, memberTag := range g.tags {
		if ob, loaded := g.outbound.Outbound(memberTag); loaded {
			g.outbounds[memberTag] = ob
		}
	}
	return nil
}

func (g *AutoSelect) outboundByTag(tag string) adapter.Outbound {
	g.outboundsMu.RLock()
	ob, known := g.outbounds[tag]
	g.outboundsMu.RUnlock()
	if known {
		return ob
	}
	if loaded, ok := g.outbound.Outbound(tag); ok {
		g.outboundsMu.Lock()
		if current, known := g.outbounds[tag]; known {
			loaded = current
		} else {
			g.outbounds[tag] = loaded
		}
		g.outboundsMu.Unlock()
		return loaded
	}
	return nil
}

// The router decides whether to discard resolved IPs before AutoSelect chooses
// a site-specific member or retries a failed dial. Preserve IPs if any eligible
// fallback needs them. Do not expose Selected: that would bypass our dialer.
func (g *AutoSelect) IPOnly(metadata *adapter.InboundContext) bool {
	return needsResolvedIP(g, metadata, 0)
}

func needsResolvedIP(ob adapter.Outbound, metadata *adapter.InboundContext, depth int) bool {
	if ob == nil || !common.Contains(ob.Network(), metadata.Network) {
		return false
	}
	if depth >= 16 {
		return true
	}
	switch member := ob.(type) {
	case *AutoSelect:
		if tag := member.PinnedOutbound(); tag != "" {
			return needsResolvedIP(member.outboundByTag(tag), metadata, depth+1)
		}
		for _, tag := range member.tags {
			if needsResolvedIP(member.outboundByTag(tag), metadata, depth+1) {
				return true
			}
		}
	case adapter.OutboundGroup:
		return needsResolvedIP(member.Selected(metadata.Network), metadata, depth+1)
	case adapter.FlowOutbound:
		return true
	case adapter.IPOnlyOutbound:
		return member.IPOnly(metadata)
	}
	return false
}

func (g *AutoSelect) Start(stage adapter.StartStage, scope *adapter.Scope) error {
	switch stage {
	case adapter.StartStateStart:
		seen := make(map[string]bool, len(g.tags))
		for _, memberTag := range g.tags {
			if seen[memberTag] {
				return E.New("duplicate tag in outbound group[", g.Tag(), "]: ", memberTag)
			}
			seen[memberTag] = true
		}
		g.outboundsMu.Lock()
		for _, memberTag := range g.tags {
			detour, loaded := g.outbound.Outbound(memberTag)
			if !loaded {
				g.outboundsMu.Unlock()
				return E.New("outbound ", memberTag, " not found")
			}
			g.outbounds[memberTag] = detour
		}
		g.outboundsMu.Unlock()
		if g.deferredScorerInit {
			g.initScorerState()
			g.deferredScorerInit = false
		}
	case adapter.StartStateStarted:
		if g.closed.Load() {
			return nil
		}
		g.started.Store(true)
		g.prober.Start(g.ctx)
		if scope != nil {
			scope.Add(g.Close)
		}
	}
	return nil
}

const (
	persistedSkipMaxDelayDiff uint16 = 15
	persistedSkipMaxAge              = 15 * time.Minute
)

func (g *AutoSelect) saveState() {
	g.saveStateWithMode(false)
}

func (g *AutoSelect) saveStateWithMode(force bool) {
	if g == nil || g.cfg.cacheKey == "" || g.scorer == nil {
		return
	}
	g.saveMu.Lock()
	defer g.saveMu.Unlock()
	state := g.scorer.exportState()
	now := g.now()
	if g.passive != nil {
		state.Sites = g.passive.ExportSites(now)
	}
	state.SavedAtMs = now.UnixMilli()
	if !force && shouldSkipPersistedWrite(g.lastSavedState, state, g.hasLastSavedState, persistedSkipMaxDelayDiff, persistedSkipMaxAge) {
		return
	}
	savePersistedGroupState(g.cfg.cacheKey, state)
	g.lastSavedState = clonePersistedGroupState(state)
	g.hasLastSavedState = true
}

func (g *AutoSelect) Close() error {
	if g.closed.Swap(true) {
		return nil
	}
	g.started.Store(false)
	g.saveStateWithMode(true)
	if g.prober != nil {
		g.prober.Close()
	}
	return nil
}

func (g *AutoSelect) Touch() {
	if g.prober != nil {
		g.prober.Touch()
	}
}

// RemoveMembers updates selection and probe targets together. The original
// dependency slice belongs to sing-box and must remain immutable after Start.
// Return true only when the active carrier was removed.
func (g *AutoSelect) RemoveMembers(removed map[string]bool) bool {
	s := g.scorer
	s.mu.Lock()
	g.outboundsMu.Lock()
	before := len(s.order)
	s.order = slices.DeleteFunc(s.order, func(tag string) bool {
		if !removed[tag] {
			return false
		}
		delete(s.members, tag)
		// An old probe queue must not reload this entry from the manager.
		g.outbounds[tag] = nil
		return true
	})
	g.outboundsMu.Unlock()
	if len(s.order) == before {
		s.mu.Unlock()
		return false
	}
	if removed[s.pinnedTag] {
		s.pinnedTag = ""
	}
	if removed[s.fastestTag] {
		s.fastestTag = ""
	}
	if removed[s.lastGoodTag] {
		s.lastGoodTag = ""
	}
	switched := removed[s.activeTag]
	if switched {
		s.activeTag = ""
		s.evaluateLocked(g.now())
	}
	s.mu.Unlock()
	g.passive.removeMembers(removed)
	go g.saveStateWithMode(true)
	return switched
}

func (g *AutoSelect) All() []string {
	return g.prober.allTargets()
}

func (g *AutoSelect) References() ([]string, []string) {
	return append([]string(nil), g.tags...), nil
}

func (g *AutoSelect) Now() string {
	return g.scorer.activeTagSnapshot()
}

func (g *AutoSelect) PerformUpdateCheck() {
	if g.cfg.selectionMode == SelectionModeLatency && g.started.Load() {
		return // only completed probe rounds can optimize a live carrier
	}
	g.scorer.evaluate(g.now(), g.passive)
}

func (g *AutoSelect) URLTest(ctx context.Context) (map[string]uint16, error) {
	results := g.prober.runProbeBatch(ctx, g.All(), time.Time{})
	return results, nil
}

func (g *AutoSelect) InterfaceUpdated(ctx context.Context) {
	if g.started.Load() && g.prober != nil {
		g.prober.InterfaceUpdated(ctx)
	}
}

func (g *AutoSelect) OnDeviceWake() {
	if g.started.Load() && g.prober != nil {
		g.prober.OnDeviceWake()
	}
}

func (g *AutoSelect) meterFor(tag string) *nodeTransferMeter {
	if g == nil || tag == "" {
		return nil
	}
	g.transferMu.RLock()
	m := g.transferMeters[tag]
	g.transferMu.RUnlock()
	if m != nil {
		return m
	}
	g.transferMu.Lock()
	if g.transferMeters == nil {
		g.transferMeters = make(map[string]*nodeTransferMeter)
	}
	if m = g.transferMeters[tag]; m == nil {
		m = &nodeTransferMeter{}
		g.transferMeters[tag] = m
	}
	g.transferMu.Unlock()
	return m
}

func (g *AutoSelect) recordTrafficActivity(tag string, now time.Time, n int) {
	if tag == "" || n <= 0 {
		return
	}
	if now.IsZero() {
		now = g.now()
	}
	if m := g.meterFor(tag); m != nil {
		m.record(now, n)
	}
}

func (g *AutoSelect) hasRecentLiveData(tag string, now time.Time, window time.Duration) bool {
	if tag == "" || window <= 0 {
		return false
	}
	if now.IsZero() {
		now = g.now()
	}
	g.transferMu.RLock()
	m := g.transferMeters[tag]
	g.transferMu.RUnlock()
	if m == nil {
		return false
	}
	ts := m.lastActive()
	return !ts.IsZero() && now.Sub(ts) <= window
}

func (g *AutoSelect) isBulkTransferActive(tag string, now time.Time) bool {
	if tag == "" {
		return false
	}
	if now.IsZero() {
		now = g.now()
	}
	g.transferMu.RLock()
	m := g.transferMeters[tag]
	g.transferMu.RUnlock()
	if m == nil {
		return false
	}
	return m.recentBytes(now) >= bulkTransferMinBytes
}

func (g *AutoSelect) recordTrafficSuccess(tag string, now time.Time) {
	if tag == "" {
		return
	}
	if now.IsZero() {
		now = g.now()
	}
	g.lastTrafficMu.Lock()
	g.lastTrafficSuccess[tag] = now
	g.lastTrafficMu.Unlock()
}

func (g *AutoSelect) hasRecentTrafficSuccess(tag string, now time.Time) bool {
	if tag == "" {
		return false
	}
	if now.IsZero() {
		now = g.now()
	}
	if g.hasRecentLiveData(tag, now, recentTrafficBlipWindow) {
		return true
	}
	g.lastTrafficMu.RLock()
	ts, ok := g.lastTrafficSuccess[tag]
	g.lastTrafficMu.RUnlock()
	return ok && !ts.IsZero() && now.Sub(ts) <= recentTrafficBlipWindow
}

func (g *AutoSelect) onPassiveStall(tag string) {
	if tag == "" || !g.started.Load() || g.prober == nil {
		return
	}
	if tag != g.scorer.activeTagSnapshot() {
		return
	}
	if g.hasRecentLiveData(tag, g.now(), liveDataStallExempt) {
		return
	}
	g.prober.TriggerUrgentProbe(tag)
}

func (g *AutoSelect) PinnedOutbound() string {
	return g.scorer.pinned()
}

func (g *AutoSelect) PinOutbound(tag string) bool {
	if tag == ClearLearnedControlTag {
		if g.passive != nil {
			g.passive.ClearLearned()
		}
		g.saveStateWithMode(true)
		if g.history != nil {
			g.history.NotifyUpdated()
		}
		return true
	}

	ok := g.scorer.pin(tag, g.now())
	if !ok {
		return false
	}
	if tag == "" {
		g.scorer.evaluate(g.now(), g.passive)
	} else {
		g.dialFailMu.Lock()
		delete(g.dialFails, tag)
		delete(g.noRespFails, tag)
		g.dialFailMu.Unlock()
	}
	if g.router != nil {
		g.router.ResetNetwork()
	}
	g.handleSwitchInterrupt()
	if tag != "" && g.started.Load() && g.prober != nil {
		g.prober.ProbePinnedMemberAsync(tag)
	}
	go g.saveStateWithMode(true)
	if g.history != nil {
		g.history.NotifyUpdated()
	}
	return true
}

func (g *AutoSelect) resetFailedOutbound(tag string) {
	if tag == "" {
		return
	}
	ob := g.outboundByTag(tag)
	if g.cfg.interruptOnSwitch {
		customUrltest.ResetFailedOutbound(g.ctx, ob)
	} else if keeper, ok := ob.(adapter.IdleConnectionKeeper); ok {
		// A transport reset can also close healthy multiplexed streams.
		keeper.CloseIdleConnections()
	}
}

func (g *AutoSelect) onActiveNodeSwitched() {
	prevTag, _, reason := g.scorer.lastTransition()
	isFailover := strings.Contains(reason, "failover") || reason == "dial recovered"
	if isFailover && prevTag != "" {
		g.resetFailedOutbound(prevTag)
	}
	if g.router != nil {
		g.router.ResetNetwork()
	}
	g.handleSwitchInterrupt()
}

func (g *AutoSelect) handleSwitchInterrupt() {
	if g.cfg.interruptOnSwitch && g.interruptGroup != nil {
		g.interruptGroup.Interrupt(true)
	}
}

func (g *AutoSelect) siteHostFromContext(ctx context.Context, destination M.Socksaddr) string {
	if ctx != nil {
		if meta := adapter.ContextFrom(ctx); meta != nil && meta.Domain != "" {
			return meta.Domain
		}
	}
	if destination.Fqdn != "" {
		return destination.Fqdn
	}
	if destination.Addr.IsValid() {
		return destination.Addr.String()
	}
	return ""
}

func withAttemptTimeout(ctx context.Context, apply bool) (context.Context, context.CancelFunc) {
	if !apply {
		return ctx, nil
	}
	if deadline, hasDeadline := ctx.Deadline(); !hasDeadline || time.Until(deadline) > defaultFastFailoverTimeout {
		return context.WithTimeout(ctx, defaultFastFailoverTimeout)
	}
	return ctx, nil
}

func (g *AutoSelect) isActiveFailureConfirmed(active string, now time.Time, threshold int) bool {
	if g.cfg.selectionMode == SelectionModeLatency && g.started.Load() && g.prober != nil {
		return false
	}
	if g.isDialRecentlyFailed(active, now, threshold) {
		return true
	}
	// When prober is running, passive no-response counts trigger verifyActiveHealth rather than
	// switching active before probe confirmation.
	if !g.started.Load() || g.prober == nil {
		return g.isNoRespRecentlyFailed(active, now, threshold) || g.isPassiveRecentlyFailed(active, now, threshold)
	}
	return false
}

func (g *AutoSelect) candidateFailurePredicate(now time.Time, threshold int) func(tag string) bool {
	activeTag := g.scorer.activeTagSnapshot()
	return func(tag string) bool {
		if g.isDialRecentlyFailed(tag, now, threshold) {
			return true
		}
		if tag == activeTag && g.started.Load() && g.prober != nil {
			return false
		}
		return g.isNoRespRecentlyFailed(tag, now, threshold)
	}
}

func (g *AutoSelect) promoteOnDialSuccess(tag string) {
	now := g.now()
	hadDialFail := g.resetDialFail(tag)
	if g.cfg.selectionMode == SelectionModeLatency && g.started.Load() {
		// Lazy transports can open a socket without reaching the destination.
		// Wait for the first response or a verified probe before promoting it.
		return
	}
	threshold := g.failureThreshold()
	if g.isNoRespRecentlyFailed(tag, now, threshold) {
		return
	}
	if !hadDialFail && g.isPassiveRecentlyFailed(tag, now, threshold) {
		return
	}
	if g.scorer.promoteRecoveredNode(tag, now, func(active string) bool {
		return g.isActiveFailureConfirmed(active, now, threshold)
	}) {
		g.onActiveNodeSwitched()
		if g.history != nil {
			g.history.NotifyUpdated()
		}
	}
}

func (g *AutoSelect) promoteOnTrafficSuccess(tag string) {
	now := g.now()
	threshold := g.failureThreshold()
	if g.scorer.promoteRecoveredNode(tag, now, func(active string) bool {
		return g.isActiveFailureConfirmed(active, now, threshold)
	}) {
		g.onActiveNodeSwitched()
		if g.history != nil {
			g.history.NotifyUpdated()
		}
	}
}

func (g *AutoSelect) wrapDialConn(ctx context.Context, conn net.Conn, tag, siteHost string) net.Conn {
	recordTopologyMember(ctx, g.Tag(), tag)
	g.promoteOnDialSuccess(tag)
	nodeTag := tag
	destHost := siteHost
	pc := newPassiveConnWithStall(conn, func(ttfb time.Duration) {
		now := g.now()
		g.recordTrafficSuccess(nodeTag, now)
		g.resetNoRespFail(nodeTag)
		g.scorer.recordTrafficVerified(nodeTag, ttfb, now)
		if g.passive != nil {
			g.passive.RecordSuccess(nodeTag, destHost, ttfb)
		}
		g.promoteOnTrafficSuccess(nodeTag)
	}, func() {
		g.onPassiveFailure(nodeTag, destHost)
	}, func() {
		g.onPassiveStall(nodeTag)
	}, g.stallTimeout, g.nowFn)
	pc.SetOnActivity(func(n int) {
		g.recordTrafficActivity(nodeTag, g.now(), n)
	})
	conn = pc
	if g.interruptGroup != nil {
		conn = g.interruptGroup.NewConn(conn, interrupt.IsExternalConnectionFromContext(ctx))
	}
	return conn
}

func (g *AutoSelect) wrapDialPacketConn(ctx context.Context, pConn net.PacketConn, tag, siteHost string) net.PacketConn {
	recordTopologyMember(ctx, g.Tag(), tag)
	g.promoteOnDialSuccess(tag)
	nodeTag := tag
	destHost := siteHost
	// UDP connections frequently experience legitimate one-way/fallback closes; monitor TTFB and live
	// throughput without treating unanswered UDP closes or quiet intervals as node blackhole failures.
	ppc := newPassivePacketConn(pConn, func(ttfb time.Duration) {
		now := g.now()
		g.recordTrafficSuccess(nodeTag, now)
		g.resetNoRespFail(nodeTag)
		g.scorer.recordTrafficVerified(nodeTag, ttfb, now)
		if g.passive != nil {
			g.passive.RecordSuccess(nodeTag, destHost, ttfb)
		}
		g.promoteOnTrafficSuccess(nodeTag)
	}, nil, g.nowFn)
	ppc.SetOnActivity(func(n int) {
		g.recordTrafficActivity(nodeTag, g.now(), n)
	})
	pConn = ppc
	if g.interruptGroup != nil {
		pConn = g.interruptGroup.NewPacketConn(pConn, interrupt.IsExternalConnectionFromContext(ctx))
	}
	return pConn
}

type dialRaceCandidate struct {
	tag string
	ob  adapter.Outbound
}

func (g *AutoSelect) dialColdStartRace(
	ctx context.Context,
	network string,
	destination M.Socksaddr,
	candidates []dialRaceCandidate,
	siteHost string,
	now time.Time,
) (net.Conn, error) {
	type raceResult struct {
		tag  string
		conn net.Conn
		err  error
	}
	raceCtx, cancelRace := context.WithCancel(ctx)
	results := make(chan raceResult, len(candidates))
	var wg sync.WaitGroup

	for i, cand := range candidates {
		wg.Add(1)
		go func(idx int, c dialRaceCandidate) {
			defer wg.Done()
			if idx > 0 {
				timer := time.NewTimer(time.Duration(idx) * 150 * time.Millisecond)
				select {
				case <-raceCtx.Done():
					timer.Stop()
					return
				case <-timer.C:
				}
			}
			if raceCtx.Err() != nil {
				return
			}
			attemptCtx, cancelAttempt := withAttemptTimeout(raceCtx, len(candidates) > 1)
			conn, err := c.ob.DialContext(attemptCtx, network, destination)
			if cancelAttempt != nil {
				cancelAttempt()
			}
			if err != nil && raceCtx.Err() != nil {
				if conn != nil {
					_ = conn.Close()
				}
				return
			}
			results <- raceResult{tag: c.tag, conn: conn, err: err}
		}(i, cand)
	}

	go func() {
		wg.Wait()
		close(results)
	}()

	var lastErr error
	for res := range results {
		if res.err == nil && res.conn != nil {
			cancelRace()
			go func() {
				for late := range results {
					if late.conn != nil {
						_ = late.conn.Close()
					}
				}
			}()
			return g.wrapDialConn(ctx, res.conn, res.tag, siteHost), nil
		}
		if res.err != nil {
			lastErr = res.err
			if ctx.Err() == nil && countDialFailure(res.err) {
				g.onDialAttemptFailed(res.tag, siteHost, now)
			}
		}
	}
	cancelRace()
	return nil, lastErr
}

func (g *AutoSelect) DialContext(ctx context.Context, network string, destination M.Socksaddr) (net.Conn, error) {
	g.Touch()
	if ctx == nil {
		ctx = g.ctx
	}
	destination = customUrltest.RewriteSniffedDestination(ctx, destination)
	ctx = customUrltest.MarkSniffOverrideConsumed(ctx)
	now := g.now()
	siteHost := g.siteHostFromContext(ctx, destination)
	threshold := g.failureThreshold()
	candidates, allRecentlyFailed := g.scorer.candidateOrderWithFailures(normalizeSiteKey(siteHost), now, g.passive, g.candidateFailurePredicate(now, threshold))
	maxAttempts := len(candidates)
	if maxAttempts > 6 {
		maxAttempts = 6
	}
	if allRecentlyFailed && maxAttempts > 2 {
		maxAttempts = 2
	}
	if g.PinnedOutbound() != "" {
		maxAttempts = 1
	}

	var lastErr error
	attempts := 0
	// Happy-Eyeballs cold-start race across top 3 candidates when no node is verified yet.
	if g.PinnedOutbound() == "" && !g.scorer.hasAnyVerifiedHealthy() && len(candidates) >= 2 {
		raceCandidates := make([]dialRaceCandidate, 0, 3)
		for _, tag := range candidates {
			ob := g.outboundByTag(tag)
			if ob == nil || !common.Contains(ob.Network(), network) {
				continue
			}
			raceCandidates = append(raceCandidates, dialRaceCandidate{tag: tag, ob: ob})
			if len(raceCandidates) >= 3 || len(raceCandidates) >= maxAttempts {
				break
			}
		}
		if len(raceCandidates) >= 2 {
			conn, err := g.dialColdStartRace(ctx, network, destination, raceCandidates, siteHost, now)
			if err == nil && conn != nil {
				return conn, nil
			}
			if err != nil {
				lastErr = err
			}
			if ctx.Err() != nil {
				if lastErr != nil {
					return nil, lastErr
				}
				return nil, ctx.Err()
			}
			racedSet := make(map[string]bool, len(raceCandidates))
			for _, rc := range raceCandidates {
				racedSet[rc.tag] = true
			}
			remaining := make([]string, 0, len(candidates))
			for _, tag := range candidates {
				if !racedSet[tag] {
					remaining = append(remaining, tag)
				}
			}
			candidates = remaining
			attempts = len(raceCandidates)
		}
	}

	for _, tag := range candidates {
		if attempts >= maxAttempts {
			break
		}
		if ctx.Err() != nil {
			if lastErr != nil {
				return nil, lastErr
			}
			return nil, ctx.Err()
		}
		ob := g.outboundByTag(tag)
		if ob == nil || !common.Contains(ob.Network(), network) {
			continue
		}
		attempts++

		attemptCtx, cancel := withAttemptTimeout(ctx, attempts < maxAttempts && len(candidates) > 1)
		conn, err := ob.DialContext(attemptCtx, network, destination)
		if cancel != nil {
			cancel()
		}
		if err == nil {
			return g.wrapDialConn(ctx, conn, tag, siteHost), nil
		}

		lastErr = err
		if ctx.Err() != nil {
			return nil, err
		}
		if countDialFailure(err) {
			g.onDialAttemptFailed(tag, siteHost, now)
		}
	}
	if lastErr == nil {
		return nil, errors.New("no available outbound in autoselect group")
	}
	return nil, lastErr
}

func (g *AutoSelect) ListenPacket(ctx context.Context, destination M.Socksaddr) (net.PacketConn, error) {
	g.Touch()
	if ctx == nil {
		ctx = g.ctx
	}
	origDest := destination
	destination = customUrltest.RewriteSniffedDestination(ctx, destination)
	ctx = customUrltest.MarkSniffOverrideConsumed(ctx)
	now := g.now()
	siteHost := g.siteHostFromContext(ctx, destination)
	threshold := g.failureThreshold()
	candidates, allRecentlyFailed := g.scorer.candidateOrderWithFailures(normalizeSiteKey(siteHost), now, g.passive, g.candidateFailurePredicate(now, threshold))
	maxAttempts := len(candidates)
	if maxAttempts > 6 {
		maxAttempts = 6
	}
	if allRecentlyFailed && maxAttempts > 2 {
		maxAttempts = 2
	}
	if g.PinnedOutbound() != "" {
		maxAttempts = 1
	}

	var lastErr error
	attempts := 0
	for _, tag := range candidates {
		if attempts >= maxAttempts {
			break
		}
		if ctx.Err() != nil {
			if lastErr != nil {
				return nil, lastErr
			}
			return nil, ctx.Err()
		}
		ob := g.outboundByTag(tag)
		if ob == nil || !common.Contains(ob.Network(), N.NetworkUDP) {
			continue
		}
		attempts++

		attemptCtx, cancel := withAttemptTimeout(ctx, attempts < maxAttempts && len(candidates) > 1)
		pConn, err := ob.ListenPacket(attemptCtx, destination)
		if err != nil && destination != origDest && strings.Contains(err.Error(), "domain destination is not supported") {
			pConn, err = ob.ListenPacket(attemptCtx, origDest)
		}
		if cancel != nil {
			cancel()
		}
		if err == nil {
			return g.wrapDialPacketConn(ctx, pConn, tag, siteHost), nil
		}

		lastErr = err
		if ctx.Err() != nil {
			return nil, err
		}
		if countDialFailure(err) {
			g.onDialAttemptFailed(tag, siteHost, now)
		}
	}
	if lastErr == nil {
		return nil, errors.New("no available packet outbound in autoselect group")
	}
	return nil, lastErr
}

func countDialFailure(err error) bool {
	var dnsErr *net.DNSError
	return !errors.Is(err, context.Canceled) && !(errors.As(err, &dnsErr) && dnsErr.IsNotFound)
}

func resetFailMapLocked(m map[string]dialFailState, tag string) bool {
	if tag == "" || m == nil {
		return false
	}
	st, ok := m[tag]
	delete(m, tag)
	return ok && st.count > 0
}

func recordFailMapLocked(m map[string]dialFailState, tag string, now time.Time) int {
	st := m[tag]
	if !st.lastFailAt.IsZero() && now.Sub(st.lastFailAt) > recentFailureWindow {
		st.count = 0
	}
	st.count++
	st.lastFailAt = now
	m[tag] = st
	return st.count
}

func isRecentFailMapLocked(m map[string]dialFailState, tag string, now time.Time, threshold int) bool {
	if tag == "" || m == nil {
		return false
	}
	st, ok := m[tag]
	if !ok || st.count < threshold {
		return false
	}
	if !st.lastFailAt.IsZero() && now.Sub(st.lastFailAt) > recentFailureWindow {
		delete(m, tag)
		return false
	}
	return true
}

func (g *AutoSelect) resetDialFail(tag string) bool {
	g.dialFailMu.Lock()
	defer g.dialFailMu.Unlock()
	return resetFailMapLocked(g.dialFails, tag)
}

func (g *AutoSelect) resetNoRespFail(tag string) bool {
	g.dialFailMu.Lock()
	defer g.dialFailMu.Unlock()
	return resetFailMapLocked(g.noRespFails, tag)
}

func (g *AutoSelect) failureThreshold() int {
	if g.cfg.selectionMode == SelectionModeFallback && g.cfg.fallbackMaxFails > 0 {
		return g.cfg.fallbackMaxFails
	}
	return 2
}

func (g *AutoSelect) isDialRecentlyFailed(tag string, now time.Time, threshold int) bool {
	g.dialFailMu.Lock()
	defer g.dialFailMu.Unlock()
	return isRecentFailMapLocked(g.dialFails, tag, now, threshold)
}

func (g *AutoSelect) isNoRespRecentlyFailed(tag string, now time.Time, threshold int) bool {
	g.dialFailMu.Lock()
	defer g.dialFailMu.Unlock()
	return isRecentFailMapLocked(g.noRespFails, tag, now, threshold)
}

func (g *AutoSelect) isDialOrNoRespRecentlyFailed(tag string, now time.Time, threshold int) bool {
	g.dialFailMu.Lock()
	defer g.dialFailMu.Unlock()
	return isRecentFailMapLocked(g.dialFails, tag, now, threshold) ||
		isRecentFailMapLocked(g.noRespFails, tag, now, threshold)
}

func (g *AutoSelect) isPassiveRecentlyFailed(tag string, now time.Time, threshold int) bool {
	if tag == "" || g.passive == nil {
		return false
	}
	_, _, consecFails := g.passive.NodeStats(tag, now)
	if consecFails < threshold {
		return false
	}
	lastFail := g.passive.LastFailureAt(tag)
	return lastFail.IsZero() || now.Sub(lastFail) <= recentFailureWindow
}

func (g *AutoSelect) isNodeRecentlyFailed(tag string, now time.Time) bool {
	if tag == "" {
		return false
	}
	threshold := g.failureThreshold()
	if g.isDialOrNoRespRecentlyFailed(tag, now, threshold) {
		return true
	}
	return g.isPassiveRecentlyFailed(tag, now, threshold)
}

func (g *AutoSelect) onPassiveFailure(tag, siteHost string) {
	now := g.now()
	g.dialFailMu.Lock()
	noRespCount := recordFailMapLocked(g.noRespFails, tag, now)
	g.dialFailMu.Unlock()

	passiveFails := 0
	if g.passive != nil {
		g.passive.RecordFailure(tag, siteHost)
		_, _, passiveFails = g.passive.NodeStats(tag, now)
	}
	threshold := g.failureThreshold()
	if (noRespCount >= threshold || passiveFails >= threshold) && tag == g.scorer.activeTagSnapshot() {
		if g.hasRecentLiveData(tag, now, liveDataStallExempt) {
			return
		}
		if g.started.Load() && g.prober != nil {
			g.prober.TriggerUrgentProbe(tag)
			return
		}
		switched := g.scorer.switchFromConnectionFailure(tag, "passive failover", now, g.passive, func(candTag string) bool {
			return g.isDialOrNoRespRecentlyFailed(candTag, now, threshold)
		})
		if switched {
			g.onActiveNodeSwitched()
			if g.history != nil {
				g.history.NotifyUpdated()
			}
		} else {
			g.resetFailedOutbound(tag)
		}
	}
}

func (g *AutoSelect) onDialAttemptFailed(tag, siteHost string, now time.Time) {
	passiveFails := 0
	if g.passive != nil {
		g.passive.RecordFailure(tag, siteHost)
		_, _, passiveFails = g.passive.NodeStats(tag, now)
	}
	g.dialFailMu.Lock()
	count := recordFailMapLocked(g.dialFails, tag, now)
	g.dialFailMu.Unlock()

	threshold := g.failureThreshold()
	if count >= threshold || passiveFails >= threshold {
		// A failing website is not proof that the entire carrier has failed.
		// Affected dials still try other members while the active probe runs.
		if g.cfg.selectionMode == SelectionModeLatency && g.started.Load() && g.prober != nil {
			if tag == g.scorer.activeTagSnapshot() {
				g.prober.TriggerUrgentProbe(tag)
			}
			return
		}
		if g.scorer.switchFromConnectionFailure(tag, "dial failover", now, g.passive, func(candTag string) bool {
			return g.isDialOrNoRespRecentlyFailed(candTag, now, threshold)
		}) {
			g.onActiveNodeSwitched()
			if g.history != nil {
				g.history.NotifyUpdated()
			}
		}
	}
}

func (g *AutoSelect) NewConnection(ctx context.Context, conn net.Conn, metadata adapter.InboundContext, onClose N.CloseHandlerFunc) {
	ctx, onClose = bindTopologyFlow(ctx, conn, g.Tag(), onClose)
	ctx = interrupt.ContextWithIsExternalConnection(ctx, true)
	if g.connection != nil {
		g.connection.NewConnection(ctx, g, conn, metadata, onClose)
		return
	}
	_ = conn.Close()
}

func (g *AutoSelect) NewPacketConnection(ctx context.Context, conn N.PacketConn, metadata adapter.InboundContext, onClose N.CloseHandlerFunc) {
	ctx, onClose = bindTopologyFlow(ctx, conn, g.Tag(), onClose)
	ctx = interrupt.ContextWithIsExternalConnection(ctx, true)
	if g.connection != nil {
		g.connection.NewPacketConnection(ctx, g, conn, metadata, onClose)
		return
	}
	_ = conn.Close()
}
