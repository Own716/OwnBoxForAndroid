package loadbalance

import (
	"context"
	"crypto/sha256"
	"encoding/binary"
	"io"
	"math/rand"
	"net"
	"slices"
	"sort"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	urltestPkg "libcore/protocol/urltest"

	"golang.org/x/net/publicsuffix"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/adapter/outbound"
	"github.com/sagernet/sing-box/common/interrupt"
	"github.com/sagernet/sing-box/common/urltest"
	C "github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing/common"
	E "github.com/sagernet/sing/common/exceptions"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
	"github.com/sagernet/sing/common/x/list"
	"github.com/sagernet/sing/service"
	"github.com/sagernet/sing/service/pause"
)

const TypeLoadBalance = "loadbalance"

type LoadBalanceOptions struct {
	option.URLTestOutboundOptions
	Strategy string                   `json:"strategy,omitempty"`
	Default  option.OutboundReference `json:"default,omitzero"`
}

func RegisterLoadBalance(registry *outbound.Registry) {
	outbound.Register[LoadBalanceOptions](registry, TypeLoadBalance, NewLoadBalance)
}

var (
	_ adapter.Outbound                 = (*LoadBalance)(nil)
	_ adapter.OutboundGroup            = (*LoadBalance)(nil)
	_ adapter.ConnectionHandler        = (*LoadBalance)(nil)
	_ adapter.PacketConnectionHandler  = (*LoadBalance)(nil)
	_ adapter.InterfaceUpdateListener  = (*LoadBalance)(nil)
	_ adapter.Referrer                 = (*LoadBalance)(nil)
	_ urltestPkg.StrategyGroupController = (*LoadBalance)(nil)
)

const (
	lbMinInterfaceDebounce   = 15 * time.Second
	lbMinWakeProbeCooldown   = 30 * time.Second
	lbMinUrgentProbeCooldown = 10 * time.Second
)

type nodeStats struct {
	consecutiveFails atomic.Int32
	lastFailTime     atomic.Int64 // UnixMilli
	noRespFails      atomic.Int32
	lastNoRespTime   atomic.Int64 // UnixMilli
	lastDataAtMs     atomic.Int64 // UnixMilli
	totalDials       atomic.Int64
	successDials     atomic.Int64
	latencyEmaMs     atomic.Int64
}

func (s *nodeStats) recordDialSuccess() {
	s.consecutiveFails.Store(0)
	s.totalDials.Add(1)
	s.successDials.Add(1)
}

func (s *nodeStats) updateLatencyEma(latencyMs int64) {
	if latencyMs <= 0 {
		return
	}
	old := s.latencyEmaMs.Load()
	if old <= 0 {
		s.latencyEmaMs.Store(latencyMs)
	} else {
		newEma := (old*8 + latencyMs*2) / 10
		s.latencyEmaMs.Store(newEma)
	}
}

func (s *nodeStats) recordSuccess(latencyMs int64) {
	s.recordDialSuccess()
	s.noRespFails.Store(0)
	s.updateLatencyEma(latencyMs)
}

func (s *nodeStats) recordLiveData(nowMs int64) {
	if s == nil || nowMs <= 0 {
		return
	}
	for {
		prev := s.lastDataAtMs.Load()
		if nowMs <= prev {
			return
		}
		if s.lastDataAtMs.CompareAndSwap(prev, nowMs) {
			return
		}
	}
}

func (s *nodeStats) hasRecentLiveData(nowMs, windowMs int64) bool {
	if s == nil || windowMs <= 0 {
		return false
	}
	last := s.lastDataAtMs.Load()
	return last > 0 && nowMs-last <= windowMs
}

func (s *nodeStats) recordTrafficSuccess(latencyMs, nowMs int64) {
	s.consecutiveFails.Store(0)
	s.noRespFails.Store(0)
	s.recordLiveData(nowMs)
	s.updateLatencyEma(latencyMs)
}

func (s *nodeStats) recordFailure() {
	s.consecutiveFails.Add(1)
	s.totalDials.Add(1)
	s.lastFailTime.Store(time.Now().UnixMilli())
}

func (s *nodeStats) recordNoRespFailure(nowMs int64) int32 {
	fails := s.noRespFails.Add(1)
	s.lastNoRespTime.Store(nowMs)
	return fails
}

const virtualNodesPerPhysicalNode = 160

type ringEntry struct {
	hash    uint32
	nodeIdx int
}

type consistentHashRing struct {
	entries []ringEntry
}

func hash32(key string) uint32 {
	h := sha256.Sum256([]byte(key))
	return binary.BigEndian.Uint32(h[:4])
}

func newConsistentHashRing(tags []string) *consistentHashRing {
	n := len(tags)
	if n == 0 {
		return nil
	}
	totalVirtual := n * virtualNodesPerPhysicalNode
	entries := make([]ringEntry, 0, totalVirtual)
	for idx, tag := range tags {
		for v := 0; v < virtualNodesPerPhysicalNode; v++ {
			vKey := tag + "#v" + strconv.Itoa(v)
			entries = append(entries, ringEntry{
				hash:    hash32(vKey),
				nodeIdx: idx,
			})
		}
	}
	slices.SortFunc(entries, func(a, b ringEntry) int {
		if a.hash < b.hash {
			return -1
		} else if a.hash > b.hash {
			return 1
		}
		return a.nodeIdx - b.nodeIdx
	})
	return &consistentHashRing{entries: entries}
}

func (r *consistentHashRing) getCandidates(destHash uint32, n int, isDegraded func(int) bool) []int {
	if r == nil || len(r.entries) == 0 || n <= 0 {
		return nil
	}
	pos := sort.Search(len(r.entries), func(i int) bool {
		return r.entries[i].hash >= destHash
	})
	if pos >= len(r.entries) {
		pos = 0
	}

	seen := make([]bool, n)
	healthy := make([]int, 0, n)
	degraded := make([]int, 0, n)
	visitedCount := 0

	totalEntries := len(r.entries)
	for i := 0; i < totalEntries && visitedCount < n; i++ {
		entryIdx := (pos + i) % totalEntries
		nodeIdx := r.entries[entryIdx].nodeIdx
		if nodeIdx >= 0 && nodeIdx < n && !seen[nodeIdx] {
			seen[nodeIdx] = true
			visitedCount++
			if isDegraded(nodeIdx) {
				degraded = append(degraded, nodeIdx)
			} else {
				healthy = append(healthy, nodeIdx)
			}
		}
	}

	if visitedCount < n {
		for i := 0; i < n; i++ {
			if !seen[i] {
				seen[i] = true
				if isDegraded(i) {
					degraded = append(degraded, i)
				} else {
					healthy = append(healthy, i)
				}
			}
		}
	}

	if len(healthy) == 0 {
		return degraded
	}
	return append(healthy, degraded...)
}

type LoadBalance struct {
	outbound.Adapter
	ctx                          context.Context
	router                       adapter.Router
	outbound                     adapter.OutboundManager
	connection                   adapter.ConnectionManager
	history                      *urltest.HistoryStorage
	pause                        pause.Manager
	pauseCallback                *list.Element[pause.Callback]
	wakePauseCallback            *list.Element[pause.Callback]
	logger                       log.ContextLogger
	tags                         []string
	strategy                     string
	link                         string
	interval                     time.Duration
	tolerance                    uint16
	idleTimeout                  time.Duration
	stallTimeout                 time.Duration
	interruptExternalConnections bool
	outbounds                    []adapter.Outbound
	counter                      uint64
	activeConns                  []*atomic.Int64
	stats                        []*nodeStats
	interruptGroup               *interrupt.Group
	ring                         *consistentHashRing
	ticker                       *time.Ticker
	close                        chan struct{}
	started                      bool
	lastActive                   common.TypedValue[time.Time]
	checking                     atomic.Bool
	access                       sync.Mutex
	stickyMu                     sync.RWMutex
	stickySessions               map[string]stickyEntry
	lastSelectedIdx              atomic.Int32
	manualMu                     sync.RWMutex
	manualTag                    string
	metaMu                       sync.RWMutex
	probeMeta                    map[string]urltestPkg.ProbeMeta
	lastCheckTime                time.Time
	lastInterfaceAt              time.Time
	hadRealInterfaceUpdate       bool
	pendingInterfaceTimer        *time.Timer
	pendingInterfaceCtx          context.Context
	lastWakeProbeAt              time.Time
	lastUrgentProbeAt            time.Time
	nowFn                        func() time.Time
	checkFn                      func(ctx context.Context)
	checkDoneMu                  sync.Mutex
	checkDoneCh                  chan struct{}
}

func NewLoadBalance(ctx context.Context, router adapter.Router, logger log.ContextLogger, tag string, options LoadBalanceOptions) (adapter.Outbound, error) {
	tags, err := urltestPkg.BindOutboundReferences(ctx, options.Outbounds)
	if err != nil {
		return nil, err
	}
	if options.Default.Tag != "" {
		if err = adapter.BindOutboundReference(ctx, options.Default, nil); err != nil {
			return nil, E.Cause(err, "default")
		}
	}
	interval := time.Duration(options.Interval)
	if interval == 0 {
		interval = C.DefaultURLTestInterval
	}
	idleTimeout := time.Duration(options.IdleTimeout)
	if idleTimeout == 0 {
		idleTimeout = C.DefaultURLTestIdleTimeout
	}
	link := options.URL
	if link == "" {
		link = urltestPkg.DefaultCFURL
	}
	lb := &LoadBalance{
		Adapter:                      outbound.NewAdapter(TypeLoadBalance, tag, []string{N.NetworkTCP, N.NetworkUDP}, tags),
		ctx:                          ctx,
		router:                       router,
		outbound:                     service.FromContext[adapter.OutboundManager](ctx),
		connection:                   service.FromContext[adapter.ConnectionManager](ctx),
		history:                      service.PtrFromContext[urltest.HistoryStorage](ctx),
		pause:                        service.FromContext[pause.Manager](ctx),
		logger:                       logger,
		tags:                         tags,
		strategy:                     options.Strategy,
		link:                         link,
		interval:                     interval,
		tolerance:                    options.Tolerance,
		idleTimeout:                  idleTimeout,
		stallTimeout:                 urltestPkg.DefaultFirstByteStallTimeout,
		interruptExternalConnections: options.InterruptExistConnections,
		interruptGroup:               interrupt.NewGroup(),
		stickySessions:               make(map[string]stickyEntry),
		close:                        make(chan struct{}),
		nowFn:                        time.Now,
	}
	lb.lastSelectedIdx.Store(-1)
	return lb, nil
}

func (s *LoadBalance) References() ([]string, []string) {
	return s.tags, nil
}

func (s *LoadBalance) All() []string {
	return s.tags
}

func (s *LoadBalance) PinnedOutbound() string {
	s.manualMu.RLock()
	defer s.manualMu.RUnlock()
	return s.manualTag
}

func (s *LoadBalance) pinnedIndex() int {
	pinned := s.PinnedOutbound()
	if pinned == "" {
		return -1
	}
	for i, t := range s.tags {
		if t == pinned && i < len(s.outbounds) {
			return i
		}
	}
	return -1
}

func (s *LoadBalance) PinOutbound(tag string) bool {
	if tag == "" {
		s.manualMu.Lock()
		s.manualTag = ""
		s.manualMu.Unlock()
		if s.router != nil {
			s.router.ResetNetwork()
		}
		if s.interruptExternalConnections && s.interruptGroup != nil {
			s.interruptGroup.Interrupt(true)
		}
		if s.history != nil {
			s.history.NotifyUpdated()
		}
		return true
	}
	foundIdx := -1
	for i, t := range s.tags {
		if t == tag && i < len(s.outbounds) {
			foundIdx = i
			break
		}
	}
	if foundIdx < 0 {
		return false
	}
	if foundIdx < len(s.stats) && s.stats[foundIdx] != nil {
		s.stats[foundIdx].consecutiveFails.Store(0)
		s.stats[foundIdx].noRespFails.Store(0)
	}
	s.manualMu.Lock()
	s.manualTag = tag
	s.manualMu.Unlock()
	s.lastSelectedIdx.Store(int32(foundIdx))
	if s.router != nil {
		s.router.ResetNetwork()
	}
	if s.interruptExternalConnections && s.interruptGroup != nil {
		s.interruptGroup.Interrupt(true)
	}
	if s.history != nil {
		s.history.NotifyUpdated()
	}
	return true
}

func (s *LoadBalance) RecordExternalLatency(memberTag string, delay uint16, link string) {
	if memberTag == "" || delay == 0 || !urltestPkg.SameProbeHost(s.link, link) {
		return
	}
	active := s.PinnedOutbound()
	if active == "" {
		active = s.inspectActiveTag()
	}
	if active == "" {
		return
	}
	matches := active == memberTag
	if !matches && s.outbound != nil {
		if ob, ok := s.outbound.Outbound(active); ok && ob != nil {
			matches = urltestPkg.ResolveOutboundRealTag(s.outbound, ob, N.NetworkTCP) == memberTag
		}
	}
	if !matches {
		return
	}
	now := s.now()
	urltestPkg.MergeProbeMeta(&s.metaMu, &s.probeMeta, map[string]urltestPkg.ProbeMeta{
		memberTag: {
			Delay:     delay,
			CheckedAt: now,
		},
	})
	if s.history != nil {
		s.history.StoreURLTestHistory(memberTag, &adapter.URLTestHistory{
			Time:  now,
			Delay: delay,
		})
		s.history.NotifyUpdated()
	}
}

func (s *LoadBalance) inspectActiveTag() string {
	if pinned := s.PinnedOutbound(); pinned != "" {
		return pinned
	}
	if last := int(s.lastSelectedIdx.Load()); last >= 0 && last < len(s.tags) {
		return s.tags[last]
	}
	if s.isLeastPing() {
		candidates := s.candidateIndices(nil, M.Socksaddr{})
		if len(candidates) > 0 && candidates[0] < len(s.tags) {
			return s.tags[candidates[0]]
		}
	}
	return ""
}

func (s *LoadBalance) Now() string {
	if active := s.inspectActiveTag(); active != "" {
		return active
	}
	if len(s.tags) > 0 {
		return s.tags[0]
	}
	return ""
}

func (s *LoadBalance) Selected(network string) adapter.Outbound {
	tag := s.Now()
	for i, t := range s.tags {
		if t == tag && i < len(s.outbounds) {
			return s.outbounds[i]
		}
	}
	if len(s.outbounds) > 0 {
		return s.outbounds[0]
	}
	return nil
}

func (s *LoadBalance) AttachConnection(closer io.Closer) func() {
	s.Touch()
	return s.interruptGroup.Add(closer, true)
}

func (s *LoadBalance) URLTest(ctx context.Context) (map[string]uint16, error) {
	if s.checking.Swap(true) {
		return make(map[string]uint16), nil
	}
	doneCh := make(chan struct{})
	s.checkDoneMu.Lock()
	s.checkDoneCh = doneCh
	s.checkDoneMu.Unlock()
	defer func() {
		close(doneCh)
		s.checkDoneMu.Lock()
		if s.checkDoneCh == doneCh {
			s.checkDoneCh = nil
		}
		s.checkDoneMu.Unlock()
		s.checking.Store(false)
	}()

	result, meta := urltestPkg.URLTestOutboundsWithMeta(ctx, s.outbound, s.history, s.logger, s.outbounds, s.link, s.interval, true)
	urltestPkg.MergeProbeMeta(&s.metaMu, &s.probeMeta, meta)
	s.metaMu.Lock()
	s.lastCheckTime = s.now()
	s.metaMu.Unlock()
	for i, detour := range s.outbounds {
		if detour == nil {
			continue
		}
		tag := detour.Tag()
		if delay, ok := result[tag]; ok && delay > 0 {
			if i < len(s.stats) && s.stats[i] != nil {
				s.stats[i].recordSuccess(int64(delay))
			}
		} else if len(result) > 0 && i < len(s.stats) && s.stats[i] != nil {
			s.stats[i].recordFailure()
			if s.stats[i].consecutiveFails.Load() >= 2 {
				s.invalidateStickyForNode(i)
				s.resetFailedOutbound(i)
			}
		}
	}
	return result, nil
}

func (s *LoadBalance) LastCheckTime() time.Time {
	s.metaMu.RLock()
	defer s.metaMu.RUnlock()
	return s.lastCheckTime
}

func (s *LoadBalance) GroupSnapshot() urltestPkg.GroupSnapshot {
	snap := urltestPkg.GroupSnapshot{
		GroupTag:     s.Tag(),
		StrategyType: s.strategy,
		ActiveTag:    s.inspectActiveTag(),
		PinnedTag:    s.PinnedOutbound(),
		Checking:     s.checking.Load(),
	}
	if last := s.LastCheckTime(); !last.IsZero() {
		snap.LastCheckMs = last.UnixMilli()
	}
	meta := urltestPkg.CopyMetaLocked(&s.metaMu, s.probeMeta)
	snap.Members = urltestPkg.BuildMemberSnapshots(s.ctx, s.outbound, s.history, s.tags, meta)
	return snap
}

func (s *LoadBalance) CheckAndSnapshot(ctx context.Context) urltestPkg.GroupSnapshot {
	if ctx == nil {
		ctx = s.ctx
	}
	s.checkDoneMu.Lock()
	ch := s.checkDoneCh
	s.checkDoneMu.Unlock()
	if ch != nil {
		select {
		case <-ch:
		case <-ctx.Done():
			return s.GroupSnapshot()
		}
		if !s.LastCheckTime().IsZero() && time.Since(s.LastCheckTime()) < 2*time.Second {
			return s.GroupSnapshot()
		}
	}
	_, _ = s.URLTest(ctx)
	return s.GroupSnapshot()
}

func (s *LoadBalance) isLeastPing() bool {
	return s.strategy == "leastPing" || s.strategy == "least_ping"
}

func (s *LoadBalance) now() time.Time {
	if s != nil && s.nowFn != nil {
		return s.nowFn()
	}
	return time.Now()
}

func (s *LoadBalance) isClosed() bool {
	if s.close == nil {
		return false
	}
	select {
	case <-s.close:
		return true
	default:
		return false
	}
}

func (s *LoadBalance) runCheck(ctx context.Context) {
	if ctx == nil {
		ctx = s.ctx
		if ctx == nil {
			ctx = context.Background()
		}
	}
	if s.checkFn != nil {
		s.checkFn(ctx)
		return
	}
	checkCtx, cancel := context.WithTimeout(ctx, 15*time.Second)
	defer cancel()
	_, _ = s.URLTest(checkCtx)
}

func (s *LoadBalance) CheckOutbounds() {
	s.runCheck(s.ctx)
}

func (s *LoadBalance) invalidateStickyForNode(idx int) {
	s.stickyMu.Lock()
	defer s.stickyMu.Unlock()
	for k, v := range s.stickySessions {
		if v.nodeIdx == idx {
			delete(s.stickySessions, k)
		}
	}
}

func (s *LoadBalance) resetFailedOutbound(idx int) {
	if idx < 0 || idx >= len(s.outbounds) || s.outbounds[idx] == nil {
		return
	}
	urltestPkg.ResetFailedOutbound(s.ctx, s.outbounds[idx])
}

func (s *LoadBalance) triggerUrgentCheck() bool {
	now := s.now()
	s.access.Lock()
	if !s.started || s.isClosed() {
		s.access.Unlock()
		return false
	}
	if !s.lastUrgentProbeAt.IsZero() && now.Sub(s.lastUrgentProbeAt) < lbMinUrgentProbeCooldown {
		s.access.Unlock()
		return false
	}
	s.lastUrgentProbeAt = now
	s.access.Unlock()
	go s.CheckOutbounds()
	return true
}

const lbLiveDataStallExemptMs int64 = 6000

func (s *LoadBalance) onNodePassiveFailure(idx int) {
	nowMs := s.now().UnixMilli()
	if idx >= 0 && idx < len(s.stats) && s.stats[idx] != nil {
		if s.stats[idx].hasRecentLiveData(nowMs, lbLiveDataStallExemptMs) {
			return
		}
		fails := s.stats[idx].recordNoRespFailure(nowMs)
		if fails >= 2 {
			s.invalidateStickyForNode(idx)
			s.resetFailedOutbound(idx)
			if s.router != nil {
				s.router.ResetNetwork()
			}
			s.triggerUrgentCheck()
		}
	}
}

func (s *LoadBalance) onNodePassiveStall(idx int) {
	if idx < 0 || idx >= len(s.stats) || s.stats[idx] == nil {
		return
	}
	if s.stats[idx].hasRecentLiveData(s.now().UnixMilli(), lbLiveDataStallExemptMs) {
		return
	}
	s.triggerUrgentCheck()
}

func (s *LoadBalance) InterfaceUpdated(ctx context.Context) {
	now := s.now()
	s.access.Lock()
	if !s.started || s.isClosed() {
		s.access.Unlock()
		return
	}
	if !s.lastInterfaceAt.IsZero() && now.Sub(s.lastInterfaceAt) < lbMinInterfaceDebounce {
		paused := s.pause != nil && s.pause.IsPaused()
		if paused || s.hadRealInterfaceUpdate {
			remaining := lbMinInterfaceDebounce - now.Sub(s.lastInterfaceAt)
			if remaining < 50*time.Millisecond {
				remaining = 50 * time.Millisecond
			}
			s.pendingInterfaceCtx = ctx
			if s.pendingInterfaceTimer == nil {
				s.pendingInterfaceTimer = time.AfterFunc(remaining, func() {
					s.access.Lock()
					if !s.started || s.isClosed() {
						s.pendingInterfaceTimer = nil
						s.pendingInterfaceCtx = nil
						s.access.Unlock()
						return
					}
					s.pendingInterfaceTimer = nil
					deferredCtx := s.ctx
					if deferredCtx == nil {
						deferredCtx = s.pendingInterfaceCtx
					}
					s.pendingInterfaceCtx = nil
					s.lastInterfaceAt = s.now()
					s.hadRealInterfaceUpdate = true
					s.access.Unlock()
					s.runCheck(deferredCtx)
				})
			}
		}
		s.access.Unlock()
		return
	}
	if s.pendingInterfaceTimer != nil {
		s.pendingInterfaceTimer.Stop()
		s.pendingInterfaceTimer = nil
	}
	s.pendingInterfaceCtx = nil
	s.lastInterfaceAt = now
	s.hadRealInterfaceUpdate = true
	baseCtx := s.ctx
	if baseCtx == nil {
		baseCtx = ctx
	}
	s.access.Unlock()
	go s.runCheck(baseCtx)
}

func (s *LoadBalance) OnDeviceWake() bool {
	now := s.now()
	lastCheck := s.LastCheckTime()
	s.access.Lock()
	if !s.started || s.isClosed() {
		s.access.Unlock()
		return false
	}
	if (!s.lastWakeProbeAt.IsZero() && now.Sub(s.lastWakeProbeAt) < lbMinWakeProbeCooldown) ||
		(!lastCheck.IsZero() && now.Sub(lastCheck) < lbMinWakeProbeCooldown) {
		s.access.Unlock()
		return false
	}
	s.lastWakeProbeAt = now
	baseCtx := s.ctx
	s.access.Unlock()
	go s.runCheck(baseCtx)
	return true
}

func (s *LoadBalance) PerformUpdateCheck() {
	if s.isLeastPing() {
		go s.CheckOutbounds()
	}
}

func (s *LoadBalance) Touch() {
	if !s.started || !s.isLeastPing() {
		return
	}
	s.access.Lock()
	defer s.access.Unlock()
	if s.ticker != nil {
		s.lastActive.Store(time.Now())
		return
	}
	if s.interval <= 0 {
		return
	}
	ticker := time.NewTicker(s.interval)
	s.ticker = ticker
	if s.pause != nil {
		s.pauseCallback = pause.RegisterTicker(s.pause, ticker, s.interval, nil)
	}
	go s.loopCheck(ticker, s.close)
}

func (s *LoadBalance) loopCheck(ticker *time.Ticker, closeChan <-chan struct{}) {
	for {
		select {
		case <-closeChan:
			return
		case <-ticker.C:
		}
		if s.idleTimeout > 0 && time.Since(s.lastActive.Load()) > s.idleTimeout {
			s.access.Lock()
			if s.ticker == ticker {
				s.ticker.Stop()
				s.ticker = nil
				if s.pause != nil && s.pauseCallback != nil {
					s.pause.UnregisterCallback(s.pauseCallback)
					s.pauseCallback = nil
				}
			}
			s.access.Unlock()
			return
		}
		s.CheckOutbounds()
	}
}

func (s *LoadBalance) Start(stage adapter.StartStage, scope *adapter.Scope) error {
	switch stage {
	case adapter.StartStateStart:
		s.outbounds = make([]adapter.Outbound, 0, len(s.tags))
		s.activeConns = make([]*atomic.Int64, len(s.tags))
		s.stats = make([]*nodeStats, len(s.tags))
		for i, tag := range s.tags {
			detour, loaded := s.outbound.Outbound(tag)
			if !loaded {
				return E.New("outbound ", i, " not found: ", tag)
			}
			s.outbounds = append(s.outbounds, detour)
			s.activeConns[i] = new(atomic.Int64)
			s.stats[i] = new(nodeStats)
		}
		s.ring = newConsistentHashRing(s.tags)
	case adapter.StartStateStarted:
		s.access.Lock()
		s.started = true
		s.lastActive.Store(s.now())
		s.lastInterfaceAt = s.now()
		if s.pause != nil && s.wakePauseCallback == nil {
			s.wakePauseCallback = s.pause.RegisterCallback(func(event int) {
				if event == pause.EventDeviceWake || event == pause.EventNetworkWake {
					go s.OnDeviceWake()
				}
			})
		}
		if s.interval > 0 && s.isLeastPing() {
			go s.CheckOutbounds()
		}
		s.access.Unlock()
		scope.Add(s.Close)
	}
	return nil
}

func (s *LoadBalance) Close() error {
	var pauseCb, wakeCb *list.Element[pause.Callback]
	s.access.Lock()
	if s.pendingInterfaceTimer != nil {
		s.pendingInterfaceTimer.Stop()
		s.pendingInterfaceTimer = nil
	}
	s.pendingInterfaceCtx = nil
	if s.ticker != nil {
		s.ticker.Stop()
		s.ticker = nil
		pauseCb = s.pauseCallback
		s.pauseCallback = nil
	}
	wakeCb = s.wakePauseCallback
	s.wakePauseCallback = nil
	if s.close != nil {
		select {
		case <-s.close:
		default:
			close(s.close)
		}
	}
	s.access.Unlock()
	if s.pause != nil {
		if pauseCb != nil {
			s.pause.UnregisterCallback(pauseCb)
		}
		if wakeCb != nil {
			s.pause.UnregisterCallback(wakeCb)
		}
	}
	if s.interruptGroup != nil {
		s.interruptGroup.Interrupt(true)
	}
	return nil
}

func extractRootDomain(fqdn string) string {
	s := strings.TrimSpace(strings.ToLower(fqdn))
	s = strings.TrimSuffix(s, ".")
	if s == "" {
		return ""
	}
	if host, _, err := net.SplitHostPort(s); err == nil {
		s = host
	} else if idx := strings.IndexByte(s, ':'); idx != -1 {
		s = s[:idx]
	}

	root, err := publicsuffix.EffectiveTLDPlusOne(s)
	if err == nil && root != "" {
		return root
	}
	return s
}

type stickyEntry struct {
	nodeIdx    int
	lastAccess int64 // UnixMilli
	expireAt   int64 // UnixMilli
}

func (s *LoadBalance) isStickyEnabled() bool {
	return s.strategy == "consistent_hash" || s.strategy == "consistentHash"
}

func destinationKey(ctx context.Context, dest M.Socksaddr) string {
	var domain string
	if dest.Fqdn != "" {
		domain = dest.Fqdn
	} else if ctx != nil {
		if inCtx := adapter.ContextFrom(ctx); inCtx != nil && inCtx.Domain != "" {
			domain = inCtx.Domain
		}
	}
	if domain != "" {
		root := extractRootDomain(domain)
		if root != "" {
			return root
		}
		return strings.ToLower(domain)
	}
	if dest.IsIP() {
		addr := dest.Addr
		if addr.Is4() {
			b := addr.As4()
			return net.IPv4(b[0], b[1], b[2], 0).String() + "/24"
		} else if addr.Is6() {
			b := addr.As16()
			return net.IP{b[0], b[1], b[2], b[3], b[4], b[5], 0, 0, 0, 0, 0, 0, 0, 0, 0, 0}.String() + "/48"
		}
		return addr.String()
	}
	s := dest.String()
	if s != "" && s != "0.0.0.0:0" && s != "[::]:0" {
		return s
	}
	return ""
}

func hashDestination(ctx context.Context, dest M.Socksaddr) uint32 {
	key := destinationKey(ctx, dest)
	if key != "" {
		return hash32(key)
	}
	return 0
}

func (s *LoadBalance) getStickySession(key string, now int64) (int, bool) {
	s.stickyMu.Lock()
	defer s.stickyMu.Unlock()
	if s.stickySessions == nil {
		return 0, false
	}
	entry, ok := s.stickySessions[key]
	if !ok || now > entry.expireAt {
		if ok {
			delete(s.stickySessions, key)
		}
		return 0, false
	}
	if entry.nodeIdx < 0 || entry.nodeIdx >= len(s.outbounds) {
		return 0, false
	}
	entry.lastAccess = now
	entry.expireAt = now + 5*60*1000
	s.stickySessions[key] = entry
	return entry.nodeIdx, true
}

func (s *LoadBalance) setStickySession(key string, nodeIdx int) {
	if key == "" || nodeIdx < 0 || nodeIdx >= len(s.outbounds) {
		return
	}
	now := s.now().UnixMilli()
	s.stickyMu.Lock()
	defer s.stickyMu.Unlock()
	if s.stickySessions == nil {
		s.stickySessions = make(map[string]stickyEntry)
	}
	if len(s.stickySessions) >= 1024 {
		for k, v := range s.stickySessions {
			if now > v.expireAt {
				delete(s.stickySessions, k)
			}
		}
		if len(s.stickySessions) >= 1024 {
			var oldestKey string
			var oldestTime int64 = 1<<62 - 1
			for k, v := range s.stickySessions {
				if v.lastAccess < oldestTime {
					oldestTime = v.lastAccess
					oldestKey = k
				}
			}
			if oldestKey != "" {
				delete(s.stickySessions, oldestKey)
			}
		}
	}
	s.stickySessions[key] = stickyEntry{
		nodeIdx:    nodeIdx,
		lastAccess: now,
		expireAt:   now + 5*60*1000,
	}
}

func (s *LoadBalance) isNodeDegraded(idx int, now int64) bool {
	if idx < 0 || idx >= len(s.stats) || s.stats[idx] == nil {
		return false
	}
	st := s.stats[idx]
	fails := st.consecutiveFails.Load()
	lastFail := st.lastFailTime.Load()
	if fails >= 2 && now-lastFail < 10_000 {
		return true
	}
	noResp := st.noRespFails.Load()
	lastNoResp := st.lastNoRespTime.Load()
	return noResp >= 2 && now-lastNoResp < 30_000
}

func (s *LoadBalance) candidateIndices(ctx context.Context, dest M.Socksaddr) []int {
	n := len(s.outbounds)
	if n == 0 {
		n = len(s.tags)
	}
	if n == 0 {
		return nil
	}
	indices := make([]int, n)
	for i := 0; i < n; i++ {
		indices[i] = i
	}
	now := s.now().UnixMilli()

	var result []int
	switch s.strategy {
	case "failover":
		healthy := make([]int, 0, n)
		degraded := make([]int, 0, n)
		for i := 0; i < n; i++ {
			if s.isNodeDegraded(i, now) {
				degraded = append(degraded, i)
			} else {
				healthy = append(healthy, i)
			}
		}
		if len(healthy) == 0 {
			result = indices
		} else {
			result = append(healthy, degraded...)
		}

	case "stable":
		scores := make([]int64, n)
		for i := 0; i < n; i++ {
			var total, success, fails, lastFail, latency int64
			if i < len(s.stats) && s.stats[i] != nil {
				total = s.stats[i].totalDials.Load()
				success = s.stats[i].successDials.Load()
				fails = int64(s.stats[i].consecutiveFails.Load())
				lastFail = s.stats[i].lastFailTime.Load()
				latency = s.stats[i].latencyEmaMs.Load()
			}
			var successRate int64 = 100
			if total > 0 {
				successRate = (success * 100) / total
			}
			var failPenalty int64 = 0
			if fails > 0 && now-lastFail < 60_000 {
				failPenalty = fails * 200
			}
			if latency <= 0 && s.history != nil && i < len(s.tags) {
				if h := s.history.LoadURLTestHistory(s.tags[i]); h != nil && h.Delay > 0 {
					latency = int64(h.Delay)
				}
			}
			if latency <= 0 {
				latency = 50
			}
			scores[i] = (successRate * 10) - failPenalty - (latency / 5)
		}
		res := make([]int, n)
		copy(res, indices)
		slices.SortStableFunc(res, func(a, b int) int {
			sa := scores[a]
			sb := scores[b]
			if sa > sb {
				return -1
			} else if sa < sb {
				return 1
			}
			return 0
		})
		result = res

	case "leastPing", "least_ping":
		healthy := make([]int, 0, n)
		degraded := make([]int, 0, n)
		for i := 0; i < n; i++ {
			if s.isNodeDegraded(i, now) {
				degraded = append(degraded, i)
			} else {
				healthy = append(healthy, i)
			}
		}
		if len(healthy) == 0 {
			healthy = indices
			degraded = nil
		}
		latencies := make([]int64, n)
		for _, i := range indices {
			var l int64
			if s.history != nil {
				if i < len(s.tags) {
					if h := s.history.LoadURLTestHistory(s.tags[i]); h != nil && h.Delay > 0 {
						l = int64(h.Delay)
					}
				}
				if l <= 0 && i < len(s.outbounds) && s.outbounds[i] != nil {
					if h := s.history.LoadURLTestHistory(s.outbounds[i].Tag()); h != nil && h.Delay > 0 {
						l = int64(h.Delay)
					}
				}
			}
			if l <= 0 && i < len(s.stats) && s.stats[i] != nil {
				l = s.stats[i].latencyEmaMs.Load()
			}
			if l <= 0 {
				l = 9999
			}
			latencies[i] = l
		}

		slices.SortStableFunc(healthy, func(a, b int) int {
			la := latencies[a]
			lb := latencies[b]
			if la < lb {
				return -1
			} else if la > lb {
				return 1
			}
			return 0
		})

		// 滞后容差（Hysteresis Tolerance）保护：
		// 若当前活跃节点依然健康且有测速，仅在最优候选节点比当前活跃节点快超过 s.tolerance 时才允许切换到首位，
		// 避免 1ms 微小抖动导致策略组频繁颠簸断流。
		currentIdx := int(s.lastSelectedIdx.Load())
		if currentIdx >= 0 && currentIdx < n && len(healthy) > 1 && s.tolerance > 0 {
			bestIdx := healthy[0]
			if bestIdx != currentIdx {
				currentDelay := latencies[currentIdx]
				bestDelay := latencies[bestIdx]
				if currentDelay < 9999 && currentDelay <= bestDelay+int64(s.tolerance) {
					// 优势未超出容差，保持当前活跃节点优先
					for pos, idx := range healthy {
						if idx == currentIdx {
							copy(healthy[1:pos+1], healthy[0:pos])
							healthy[0] = currentIdx
							break
						}
					}
				}
			}
		}

		if len(healthy) > 0 {
			s.lastSelectedIdx.Store(int32(healthy[0]))
		}
		result = append(healthy, degraded...)

	case "leastLoad", "least_load":
		healthy := make([]int, 0, n)
		degraded := make([]int, 0, n)
		for i := 0; i < n; i++ {
			if s.isNodeDegraded(i, now) {
				degraded = append(degraded, i)
			} else {
				healthy = append(healthy, i)
			}
		}
		if len(healthy) == 0 {
			healthy = indices
			degraded = nil
		}
		hn := len(healthy)
		rotated := make([]int, hn)
		start := int(atomic.AddUint64(&s.counter, 1) % uint64(hn))
		for i := 0; i < hn; i++ {
			rotated[i] = healthy[(start+i)%hn]
		}
		slices.SortStableFunc(rotated, func(a, b int) int {
			var ca, cb int64
			if a < len(s.activeConns) && s.activeConns[a] != nil {
				ca = s.activeConns[a].Load()
			}
			if b < len(s.activeConns) && s.activeConns[b] != nil {
				cb = s.activeConns[b].Load()
			}
			if ca < cb {
				return -1
			} else if ca > cb {
				return 1
			}
			return 0
		})
		result = append(rotated, degraded...)

	case "consistent_hash", "consistentHash":
		if s.ring == nil && len(s.tags) > 0 {
			s.ring = newConsistentHashRing(s.tags)
		}
		if s.ring != nil {
			var h uint32
			hasDest := dest.Fqdn != "" || dest.IsIP()
			if !hasDest && ctx != nil {
				if inCtx := adapter.ContextFrom(ctx); inCtx != nil && inCtx.Domain != "" {
					hasDest = true
				}
			}
			if hasDest {
				h = hashDestination(ctx, dest)
			}
			if h == 0 {
				h = uint32(atomic.AddUint64(&s.counter, 1))
			}
			result = s.ring.getCandidates(h, n, func(idx int) bool {
				return s.isNodeDegraded(idx, now)
			})
		} else {
			result = indices
		}

	case "random":
		healthy := make([]int, 0, n)
		degraded := make([]int, 0, n)
		for i := 0; i < n; i++ {
			if s.isNodeDegraded(i, now) {
				degraded = append(degraded, i)
			} else {
				healthy = append(healthy, i)
			}
		}
		if len(healthy) == 0 {
			healthy = indices
			degraded = nil
		}
		hn := len(healthy)
		start := rand.Intn(hn)
		rotated := make([]int, hn)
		for i := 0; i < hn; i++ {
			rotated[i] = healthy[(start+i)%hn]
		}
		result = append(rotated, degraded...)

	case "round_robin", "roundRobin":
		fallthrough
	default:
		healthy := make([]int, 0, n)
		degraded := make([]int, 0, n)
		for i := 0; i < n; i++ {
			if s.isNodeDegraded(i, now) {
				degraded = append(degraded, i)
			} else {
				healthy = append(healthy, i)
			}
		}
		if len(healthy) == 0 {
			healthy = indices
			degraded = nil
		}
		hn := len(healthy)
		rotated := make([]int, hn)
		start := int(atomic.AddUint64(&s.counter, 1) % uint64(hn))
		for i := 0; i < hn; i++ {
			rotated[i] = healthy[(start+i)%hn]
		}
		result = append(rotated, degraded...)
	}

	if s.isStickyEnabled() {
		destKey := destinationKey(ctx, dest)
		if destKey != "" && len(result) > 1 {
			if stickyIdx, ok := s.getStickySession(destKey, now); ok {
				for i, idx := range result {
					if idx == stickyIdx && !s.isNodeDegraded(idx, now) {
						if i > 0 {
							copy(result[1:i+1], result[0:i])
							result[0] = stickyIdx
						}
						break
					}
				}
			}
		}
	}
	return result
}

type trackedConn struct {
	net.Conn
	onClose func()
	closed  atomic.Bool
}

func (c *trackedConn) Close() error {
	if c.closed.CompareAndSwap(false, true) {
		if c.onClose != nil {
			c.onClose()
		}
	}
	if c.Conn != nil {
		return c.Conn.Close()
	}
	return nil
}

func (c *trackedConn) ReaderReplaceable() bool {
	return true
}

func (c *trackedConn) WriterReplaceable() bool {
	return true
}

func (c *trackedConn) Upstream() any {
	return c.Conn
}

func (c *trackedConn) SyscallConn() (syscall.RawConn, error) {
	syscallConn, isSyscallConn := c.Conn.(syscall.Conn)
	if !isSyscallConn {
		return nil, syscall.EINVAL
	}
	return syscallConn.SyscallConn()
}

func (s *LoadBalance) recordDialOutcomeSuccess(ctx context.Context, idx int, destination M.Socksaddr) {
	s.lastSelectedIdx.Store(int32(idx))
	if idx < len(s.stats) && s.stats[idx] != nil {
		s.stats[idx].recordDialSuccess()
	}
	if s.isStickyEnabled() {
		destKey := destinationKey(ctx, destination)
		if destKey != "" {
			s.setStickySession(destKey, idx)
		}
	}
}

func (s *LoadBalance) recordDialOutcomeFailure(idx int) {
	if idx < len(s.stats) && s.stats[idx] != nil {
		s.stats[idx].recordFailure()
		if s.stats[idx].consecutiveFails.Load() >= 2 {
			s.invalidateStickyForNode(idx)
			s.resetFailedOutbound(idx)
		}
	}
}

func (s *LoadBalance) DialContext(ctx context.Context, network string, destination M.Socksaddr) (net.Conn, error) {
	destination = urltestPkg.RewriteSniffedDestination(ctx, destination)
	ctx = urltestPkg.MarkSniffOverrideConsumed(ctx)
	s.Touch()
	pinnedIdx := s.pinnedIndex()
	var indices []int
	if pinnedIdx >= 0 {
		indices = []int{pinnedIdx}
	} else {
		indices = s.candidateIndices(ctx, destination)
	}
	n := len(indices)
	if n == 0 {
		return nil, E.New("no outbounds available")
	}
	var lastErr error
	for i, idx := range indices {
		candidate := s.outbounds[idx]
		var (
			conn net.Conn
			err  error
		)
		if i < n-1 {
			timeout := 3500 * time.Millisecond
			if s.isLeastPing() {
				timeout = 2500 * time.Millisecond
				if idx < len(s.stats) && s.stats[idx] != nil {
					ema := s.stats[idx].latencyEmaMs.Load()
					if ema > 0 {
						dynamic := time.Duration(ema*3) * time.Millisecond
						if dynamic < 2000*time.Millisecond {
							timeout = 2000 * time.Millisecond
						} else if dynamic > 4500*time.Millisecond {
							timeout = 4500 * time.Millisecond
						} else {
							timeout = dynamic
						}
					}
					if s.stats[idx].consecutiveFails.Load() > 0 {
						if timeout > 2000*time.Millisecond {
							timeout = 2000 * time.Millisecond
						}
					}
				}
			}
			candidateCtx, cancel := context.WithTimeout(ctx, timeout)
			conn, err = candidate.DialContext(candidateCtx, network, destination)
			cancel()
		} else {
			conn, err = candidate.DialContext(ctx, network, destination)
		}
		if err == nil {
			s.recordDialOutcomeSuccess(ctx, idx, destination)
			if conn == nil {
				return nil, nil
			}
			if (s.strategy == "leastLoad" || s.strategy == "least_load") && idx < len(s.activeConns) && s.activeConns[idx] != nil {
				s.activeConns[idx].Add(1)
				conn = &trackedConn{
					Conn: conn,
					onClose: func() {
						val := s.activeConns[idx].Add(-1)
						if val < 0 {
							s.activeConns[idx].Store(0)
						}
					},
				}
			}
			nodeIdx := idx
			pc := urltestPkg.NewPassiveConn(conn, func(ttfb time.Duration) {
				if nodeIdx >= 0 && nodeIdx < len(s.stats) && s.stats[nodeIdx] != nil {
					s.stats[nodeIdx].recordTrafficSuccess(ttfb.Milliseconds(), s.now().UnixMilli())
				}
			}, func() {
				s.onNodePassiveFailure(nodeIdx)
			}, func() {
				s.onNodePassiveStall(nodeIdx)
			}, s.stallTimeout, s.nowFn)
			pc.SetOnActivity(func(_ int) {
				if nodeIdx >= 0 && nodeIdx < len(s.stats) && s.stats[nodeIdx] != nil {
					s.stats[nodeIdx].recordLiveData(s.now().UnixMilli())
				}
			})
			conn = pc
			return s.interruptGroup.NewConn(conn, interrupt.IsExternalConnectionFromContext(ctx)), nil
		}
		s.recordDialOutcomeFailure(idx)
		lastErr = err
	}
	return nil, lastErr
}

type trackedPacketConn struct {
	net.PacketConn
	onClose func()
	closed  atomic.Bool
}

func (c *trackedPacketConn) Close() error {
	if c.closed.CompareAndSwap(false, true) {
		if c.onClose != nil {
			c.onClose()
		}
	}
	if c.PacketConn != nil {
		return c.PacketConn.Close()
	}
	return nil
}

func (c *trackedPacketConn) ReaderReplaceable() bool {
	return true
}

func (c *trackedPacketConn) WriterReplaceable() bool {
	return true
}

func (c *trackedPacketConn) Upstream() any {
	return c.PacketConn
}

func (c *trackedPacketConn) SyscallConn() (syscall.RawConn, error) {
	syscallConn, isSyscallConn := c.PacketConn.(syscall.Conn)
	if !isSyscallConn {
		return nil, syscall.EINVAL
	}
	return syscallConn.SyscallConn()
}

func (s *LoadBalance) ListenPacket(ctx context.Context, destination M.Socksaddr) (net.PacketConn, error) {
	origDest := destination
	destination = urltestPkg.RewriteSniffedDestination(ctx, destination)
	ctx = urltestPkg.MarkSniffOverrideConsumed(ctx)
	s.Touch()
	pinnedIdx := s.pinnedIndex()
	var indices []int
	if pinnedIdx >= 0 {
		indices = []int{pinnedIdx}
	} else {
		indices = s.candidateIndices(ctx, destination)
	}
	n := len(indices)
	if n == 0 {
		return nil, E.New("no outbounds available")
	}
	var lastErr error
	for i, idx := range indices {
		candidate := s.outbounds[idx]
		var (
			conn net.PacketConn
			err  error
		)
		if i < n-1 {
			timeout := 3500 * time.Millisecond
			if s.isLeastPing() {
				timeout = 2500 * time.Millisecond
				if idx < len(s.stats) && s.stats[idx] != nil {
					ema := s.stats[idx].latencyEmaMs.Load()
					if ema > 0 {
						dynamic := time.Duration(ema*3) * time.Millisecond
						if dynamic < 2000*time.Millisecond {
							timeout = 2000 * time.Millisecond
						} else if dynamic > 4500*time.Millisecond {
							timeout = 4500 * time.Millisecond
						} else {
							timeout = dynamic
						}
					}
					if s.stats[idx].consecutiveFails.Load() > 0 {
						if timeout > 2000*time.Millisecond {
							timeout = 2000 * time.Millisecond
						}
					}
				}
			}
			candidateCtx, cancel := context.WithTimeout(ctx, timeout)
			conn, err = candidate.ListenPacket(candidateCtx, destination)
			if err != nil && destination != origDest && strings.Contains(err.Error(), "domain destination is not supported") {
				conn, err = candidate.ListenPacket(candidateCtx, origDest)
			}
			cancel()
		} else {
			conn, err = candidate.ListenPacket(ctx, destination)
			if err != nil && destination != origDest && strings.Contains(err.Error(), "domain destination is not supported") {
				conn, err = candidate.ListenPacket(ctx, origDest)
			}
		}
		if err == nil {
			s.recordDialOutcomeSuccess(ctx, idx, destination)
			if conn == nil {
				return nil, nil
			}
			if (s.strategy == "leastLoad" || s.strategy == "least_load") && idx < len(s.activeConns) && s.activeConns[idx] != nil {
				s.activeConns[idx].Add(1)
				conn = &trackedPacketConn{
					PacketConn: conn,
					onClose: func() {
						val := s.activeConns[idx].Add(-1)
						if val < 0 {
							s.activeConns[idx].Store(0)
						}
					},
				}
			}
			nodeIdx := idx
			// Monitor UDP TTFB and active byte flow without treating one-way/fallback packet closes
			// as node blackhole failures.
			ppc := urltestPkg.NewPassivePacketConn(conn, func(ttfb time.Duration) {
				if nodeIdx >= 0 && nodeIdx < len(s.stats) && s.stats[nodeIdx] != nil {
					s.stats[nodeIdx].recordTrafficSuccess(ttfb.Milliseconds(), s.now().UnixMilli())
				}
			}, nil, nil, 0, s.nowFn)
			ppc.SetOnActivity(func(_ int) {
				if nodeIdx >= 0 && nodeIdx < len(s.stats) && s.stats[nodeIdx] != nil {
					s.stats[nodeIdx].recordLiveData(s.now().UnixMilli())
				}
			})
			conn = ppc
			return s.interruptGroup.NewPacketConn(conn, interrupt.IsExternalConnectionFromContext(ctx)), nil
		}
		s.recordDialOutcomeFailure(idx)
		lastErr = err
	}
	return nil, lastErr
}

func (s *LoadBalance) NewConnection(ctx context.Context, conn net.Conn, metadata adapter.InboundContext, onClose N.CloseHandlerFunc) {
	ctx = interrupt.ContextWithIsExternalConnection(ctx, true)
	s.connection.NewConnection(ctx, s, conn, metadata, onClose)
}

func (s *LoadBalance) NewPacketConnection(ctx context.Context, conn N.PacketConn, metadata adapter.InboundContext, onClose N.CloseHandlerFunc) {
	ctx = interrupt.ContextWithIsExternalConnection(ctx, true)
	s.connection.NewPacketConnection(ctx, s, conn, metadata, onClose)
}
