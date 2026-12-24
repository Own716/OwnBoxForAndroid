package autoselect

import (
	"sort"
	"sync"
	"sync/atomic"
	"time"
)

const (
	recentFailureWindow        = 45 * time.Second
	flapWindow                 = 10 * time.Minute
	flapFailCountThreshold     = 2
	flapRecoveryPassesRequired = 2
	flapFailbackCooldown       = 60 * time.Second
)

type memberState struct {
	tag               string
	index             int
	tier              int
	checkCount        int
	failCount         int
	consecutiveFails  int
	consecutivePasses int
	recentFailTimes   []time.Time
	lastFailAt        time.Time
	available         bool
	lastCheckedAt     time.Time
	lastDelay         uint16
	lastError         string
	lastResponseAt    time.Time
}

type scorer struct {
	mu            sync.RWMutex
	order         []string
	members       map[string]*memberState
	cfg           normalizedConfig
	hasTiers      bool
	tierCount     int
	activeTag     string
	prevActiveTag string
	pinnedTag     string
	lastSwitchAt  time.Time
	switchReason  string

	rotationIndex int
	lastRotateAt  time.Time
	connCounter   atomic.Uint64
	warmRestored  bool
	fastestTag    string // fastest measured member of the last completed latency round
	lastGoodTag   string // last automatic carrier with a real response
	liveData      func(string, time.Time, time.Duration) bool
}

func newScorer(order []string, cfg normalizedConfig) *scorer {
	cleanOrder := make([]string, 0, len(order))
	members := make(map[string]*memberState, len(order))
	tagTier := make(map[string]int, len(order))
	hasTiers := len(cfg.tiers) > 0
	tierCount := 0
	if hasTiers {
		tierCount = len(cfg.tiers) + 1
		for tierIdx, tierTags := range cfg.tiers {
			for _, t := range tierTags {
				if t == "" {
					continue
				}
				if _, exists := tagTier[t]; !exists {
					tagTier[t] = tierIdx
				}
			}
		}
	}
	for _, tag := range order {
		if tag == "" {
			continue
		}
		if _, exists := members[tag]; exists {
			continue
		}
		idx := len(cleanOrder)
		cleanOrder = append(cleanOrder, tag)
		tier := 0
		if hasTiers {
			if t, ok := tagTier[tag]; ok {
				tier = t
			} else {
				tier = len(cfg.tiers)
			}
		}
		members[tag] = &memberState{
			tag:   tag,
			index: idx,
			tier:  tier,
		}
	}
	return &scorer{
		order:     cleanOrder,
		members:   members,
		cfg:       cfg,
		hasTiers:  hasTiers,
		tierCount: tierCount,
	}
}

func recordFailureEventLocked(st *memberState, now time.Time) {
	if st == nil {
		return
	}
	if now.IsZero() {
		now = time.Now()
	}
	st.consecutivePasses = 0
	st.lastFailAt = now
	cutoff := now.Add(-flapWindow)
	pruned := st.recentFailTimes[:0]
	for _, ts := range st.recentFailTimes {
		if !ts.Before(cutoff) {
			pruned = append(pruned, ts)
		}
	}
	st.recentFailTimes = append(pruned, now)
}

func (s *scorer) isFlapGatedLocked(st *memberState, now time.Time) bool {
	if st == nil || len(st.recentFailTimes) == 0 {
		return false
	}
	if now.IsZero() {
		now = time.Now()
	}
	cutoff := now.Add(-flapWindow)
	pruned := st.recentFailTimes[:0]
	for _, ts := range st.recentFailTimes {
		if !ts.Before(cutoff) {
			pruned = append(pruned, ts)
		}
	}
	st.recentFailTimes = pruned
	if len(st.recentFailTimes) < flapFailCountThreshold {
		return false
	}
	if st.consecutivePasses < flapRecoveryPassesRequired ||
		(!st.lastFailAt.IsZero() && now.Sub(st.lastFailAt) < flapFailbackCooldown) {
		return true
	}
	st.recentFailTimes = nil
	return false
}

func (s *scorer) recordSample(tag string, delay uint16, err error, now time.Time) {
	s.mu.Lock()
	defer s.mu.Unlock()

	s.recordSampleLocked(tag, delay, err, now)
}

func (s *scorer) recordSampleLocked(tag string, delay uint16, err error, now time.Time) {
	st, ok := s.members[tag]
	if !ok {
		return
	}
	if now.IsZero() {
		now = time.Now()
	}

	okProbe := err == nil && delay > 0
	st.checkCount++
	st.lastCheckedAt = now
	if okProbe {
		st.consecutiveFails = 0
		st.consecutivePasses++
		st.available = true
		st.lastDelay = delay
		st.lastError = ""
		return
	}

	st.failCount++
	st.consecutiveFails++
	recordFailureEventLocked(st, now)
	if err != nil {
		st.lastError = err.Error()
	} else {
		st.lastError = "probe failed"
	}

	if s.cfg.selectionMode == SelectionModeFallback {
		maxFails := s.cfg.fallbackMaxFails
		if maxFails <= 0 {
			maxFails = 2
		}
		if st.consecutiveFails >= maxFails || !st.available {
			st.available = false
			st.lastDelay = 0
		}
		return
	}

	// Single probe failure marks the node unavailable immediately in latency/priority modes.
	st.available = false
	st.lastDelay = 0
}

func (s *scorer) recordTrafficVerified(tag string, ttfb time.Duration, now time.Time) {
	if tag == "" {
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()

	st, ok := s.members[tag]
	if !ok {
		return
	}
	if now.IsZero() {
		now = time.Now()
	}
	if s.cfg.selectionMode == SelectionModeLatency {
		// First response verifies reachability, never use its TTFB as a URLTest delay.
		st.lastResponseAt = now
		if tag == s.activeTag && s.pinnedTag == "" {
			s.lastGoodTag = tag
		}
		st.available = true
		st.consecutiveFails = 0
		st.lastError = ""
		return
	}
	if st.available && st.lastDelay > 0 {
		return
	}
	ms := ttfb.Milliseconds()
	if ms < 1 {
		ms = 1
	} else if ms > 65535 {
		ms = 65535
	}
	st.available = true
	st.lastDelay = uint16(ms)
	st.consecutiveFails = 0
	st.lastError = ""
	st.lastCheckedAt = now
}

func (s *scorer) sampleCounts(tag string) (total, fails int, lastDelay uint16) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	st, ok := s.members[tag]
	if !ok {
		return 0, 0, 0
	}
	return st.checkCount, st.failCount, st.lastDelay
}

func (s *scorer) pin(tag string, now time.Time) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	if now.IsZero() {
		now = time.Now()
	}
	if tag == "" {
		if s.pinnedTag != "" {
			s.pinnedTag = ""
			s.switchReason = "auto resumed"
		}
		return true
	}
	if _, ok := s.members[tag]; !ok {
		return false
	}
	s.pinnedTag = tag
	s.setActiveLocked(tag, "pinned", now)
	return true
}

func (s *scorer) setActiveLocked(tag, reason string, now time.Time) {
	if s.activeTag != tag {
		s.prevActiveTag = s.activeTag
		s.activeTag = tag
		s.lastSwitchAt = now
	}
	s.switchReason = reason
}

func (s *scorer) pinned() string {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.pinnedTag
}

func (s *scorer) activeTagSnapshot() string {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.activeTag
}

func (s *scorer) lastTransition() (prevTag, activeTag, reason string) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.prevActiveTag, s.activeTag, s.switchReason
}

func (s *scorer) isCurrentActiveHealthy() bool {
	s.mu.RLock()
	defer s.mu.RUnlock()
	if s.activeTag == "" {
		return false
	}
	st, ok := s.members[s.activeTag]
	return ok && st.available && (st.lastDelay > 0 || !st.lastResponseAt.IsZero())
}

func (s *scorer) hasMemberDelay(tag string) bool {
	s.mu.RLock()
	defer s.mu.RUnlock()
	st, ok := s.members[tag]
	return ok && st.available && st.lastDelay > 0
}

func (s *scorer) startupPhaseSplit(phase1Size int) ([]string, []string) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	if phase1Size <= 0 || len(s.order) <= phase1Size {
		return append([]string(nil), s.order...), nil
	}
	type cand struct {
		tag   string
		tier  int
		delay uint16
		index int
	}
	var phase1 []string
	if s.activeTag != "" {
		if _, ok := s.members[s.activeTag]; ok {
			phase1 = append(phase1, s.activeTag)
		}
	}
	rest := make([]cand, 0, len(s.order))
	for _, tag := range s.order {
		if tag == s.activeTag {
			continue
		}
		st := s.members[tag]
		rest = append(rest, cand{
			tag:   tag,
			tier:  st.tier,
			delay: st.lastDelay,
			index: st.index,
		})
	}
	sort.SliceStable(rest, func(i, j int) bool {
		if s.cfg.selectionMode == SelectionModePriority || s.cfg.selectionMode == SelectionModeFallback {
			if s.cfg.selectionMode == SelectionModePriority && s.hasTiers {
				if rest[i].tier != rest[j].tier {
					return rest[i].tier < rest[j].tier
				}
			}
			return rest[i].index < rest[j].index
		}
		if (rest[i].delay > 0) != (rest[j].delay > 0) {
			return rest[i].delay > 0
		}
		if rest[i].delay > 0 && rest[j].delay > 0 && rest[i].delay != rest[j].delay {
			return rest[i].delay < rest[j].delay
		}
		return rest[i].index < rest[j].index
	})
	var phase2 []string
	for _, c := range rest {
		if len(phase1) < phase1Size {
			phase1 = append(phase1, c.tag)
		} else {
			phase2 = append(phase2, c.tag)
		}
	}
	return phase1, phase2
}

func (s *scorer) recordLiveLatency(tag string, delay uint16, now time.Time) bool {
	if tag == "" || delay == 0 {
		return false
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.pinnedTag != "" {
		if s.pinnedTag != tag {
			return false
		}
	} else if s.activeTag != tag {
		return false
	}
	st, ok := s.members[tag]
	if !ok {
		return false
	}
	if now.IsZero() {
		now = time.Now()
	}
	st.lastDelay = delay
	st.available = true
	st.lastError = ""
	st.consecutiveFails = 0
	st.lastCheckedAt = now
	return true
}

func (s *scorer) recordPinnedProbeResult(tag string, delay uint16, err error, now time.Time) bool {
	if tag == "" {
		return false
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.pinnedTag != tag {
		return false
	}
	st, ok := s.members[tag]
	if !ok {
		return false
	}
	if now.IsZero() {
		now = time.Now()
	}
	st.lastCheckedAt = now
	if err == nil && delay > 0 {
		st.lastDelay = delay
		st.available = true
		st.lastError = ""
		st.consecutiveFails = 0
		return true
	}
	st.available = false
	st.lastDelay = 0
	if err != nil {
		st.lastError = err.Error()
	} else {
		st.lastError = "probe failed"
	}
	return false
}

func (s *scorer) restorePersisted(activeTag string, delays map[string]uint16, now time.Time) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	if now.IsZero() {
		now = time.Now()
	}
	restoredAny := false
	for tag, delay := range delays {
		if delay == 0 {
			continue
		}
		if st, ok := s.members[tag]; ok {
			st.lastCheckedAt = now
			st.consecutiveFails = 0
			st.available = true
			st.lastDelay = delay
			st.lastError = ""
			restoredAny = true
		}
	}
	if activeTag != "" {
		if st, ok := s.members[activeTag]; ok && (st.available || len(delays) == 0 || activeTag == s.lastGoodTag) {
			if activeTag == s.lastGoodTag {
				st.available = true
			}
			s.setActiveLocked(activeTag, "cached resume", now)
			restoredAny = true
		}
	}
	if restoredAny {
		s.warmRestored = true
	}
	return restoredAny
}

func (s *scorer) hasWarmState() bool {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.warmRestored || s.activeTag != ""
}

func (s *scorer) hasAnyVerifiedHealthy() bool {
	s.mu.RLock()
	defer s.mu.RUnlock()
	for _, st := range s.members {
		if st.available && (st.lastDelay > 0 || !st.lastResponseAt.IsZero()) {
			return true
		}
	}
	return false
}

func (s *scorer) exportState() persistedGroupState {
	s.mu.RLock()
	defer s.mu.RUnlock()
	delays := make(map[string]uint16, len(s.members))
	for tag, st := range s.members {
		if st.available && st.lastDelay > 0 {
			delays[tag] = st.lastDelay
		}
	}
	state := persistedGroupState{ActiveTag: s.activeTag, SelectionMode: s.cfg.selectionMode, Delays: delays}
	if s.cfg.selectionMode == SelectionModeLatency {
		if delays[s.fastestTag] > 0 {
			state.FastestTag = s.fastestTag
		}
		if st := s.members[s.lastGoodTag]; st != nil && st.available {
			state.LastGoodTag = s.lastGoodTag
		}
		if s.pinnedTag != "" || delays[s.activeTag] == 0 {
			state.ActiveTag = ""
		}
	}
	return state
}

func (s *scorer) evaluate(now time.Time, passive *passiveTracker) (string, string) {
	active, reason, _, _ := s.evaluateWithTransition(now, passive)
	return active, reason
}

func (s *scorer) evaluateWithTransition(now time.Time, _ *passiveTracker) (activeTag string, switchReason string, switched bool, isFailback bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.evaluateLocked(now)
}

type scoredEntryRef struct {
	st        *memberState
	delay     uint16
	available bool
}

func (s *scorer) evaluateLocked(now time.Time) (string, string, bool, bool) {
	if len(s.order) == 0 {
		return "", "", false, false
	}
	if now.IsZero() {
		now = time.Now()
	}

	if s.pinnedTag != "" {
		if _, ok := s.members[s.pinnedTag]; ok {
			changed := s.activeTag != s.pinnedTag
			s.setActiveLocked(s.pinnedTag, "pinned", now)
			return s.activeTag, s.switchReason, changed, false
		}
	}

	items := make([]scoredEntryRef, 0, len(s.order))
	var current *scoredEntryRef
	for _, tag := range s.order {
		st := s.members[tag]
		item := scoredEntryRef{
			st:        st,
			delay:     st.lastDelay,
			available: st.available,
		}
		items = append(items, item)
		if tag == s.activeTag {
			cp := item
			current = &cp
		}
	}

	if s.cfg.selectionMode == SelectionModeFallback {
		return s.evaluateFallbackLocked(now, items, current)
	}
	if s.cfg.selectionMode == SelectionModePriority {
		return s.evaluatePriorityLocked(now, items, current)
	}
	return s.evaluateLatencyLocked(now, items, current)
}

func (s *scorer) evaluateFallbackLocked(now time.Time, items []scoredEntryRef, current *scoredEntryRef) (string, string, bool, bool) {
	var firstHealthy *scoredEntryRef
	skipFlap := current != nil && current.available
	for i := range items {
		if items[i].available && (!skipFlap || items[i].st.tag == current.st.tag || !s.isFlapGatedLocked(items[i].st, now)) {
			firstHealthy = &items[i]
			break
		}
	}
	if firstHealthy == nil {
		firstHealthy = &items[0]
	}

	if current == nil || s.activeTag == "" {
		s.setActiveLocked(firstHealthy.st.tag, "fallback select", now)
		return s.activeTag, s.switchReason, true, false
	}

	if firstHealthy.st.tag == current.st.tag {
		return s.activeTag, s.switchReason, false, false
	}

	if !current.available {
		s.setActiveLocked(firstHealthy.st.tag, "fallback failover", now)
		return s.activeTag, s.switchReason, true, false
	}

	if s.cfg.fallbackAutoRevert && firstHealthy.st.index < current.st.index {
		s.setActiveLocked(firstHealthy.st.tag, "fallback auto-revert", now)
		return s.activeTag, s.switchReason, true, true
	}

	return s.activeTag, s.switchReason, false, false
}

func (s *scorer) evaluatePriorityLocked(now time.Time, items []scoredEntryRef, current *scoredEntryRef) (string, string, bool, bool) {
	if s.hasTiers {
		return s.evaluatePriorityTieredLocked(now, items, current)
	}
	var firstHealthy *scoredEntryRef
	skipFlap := current != nil && current.available
	for i := range items {
		if items[i].available && (!skipFlap || items[i].st.tag == current.st.tag || !s.isFlapGatedLocked(items[i].st, now)) {
			firstHealthy = &items[i]
			break
		}
	}

	if firstHealthy == nil {
		firstHealthy = &items[0]
	}

	if current == nil || s.activeTag == "" {
		s.setActiveLocked(firstHealthy.st.tag, "priority select", now)
		return s.activeTag, s.switchReason, true, false
	}

	if firstHealthy.st.tag == current.st.tag {
		return s.activeTag, s.switchReason, false, false
	}

	if !current.available {
		s.setActiveLocked(firstHealthy.st.tag, "priority failover", now)
		return s.activeTag, s.switchReason, true, false
	}

	// Higher-priority member is healthy: fail back immediately.
	if firstHealthy.st.index < current.st.index {
		s.setActiveLocked(firstHealthy.st.tag, "priority failback", now)
		return s.activeTag, s.switchReason, true, true
	}

	return s.activeTag, s.switchReason, false, false
}

func betterMeasuredDelay(a, b scoredEntryRef) bool {
	if (a.delay > 0) != (b.delay > 0) {
		return a.delay > 0
	}
	if a.delay != b.delay {
		return a.delay < b.delay
	}
	return a.st.index < b.st.index
}

func betterTieredFallback(a, b *scoredEntryRef) bool {
	if a.st.tier != b.st.tier {
		return a.st.tier < b.st.tier
	}
	if (a.delay > 0) != (b.delay > 0) {
		return a.delay > 0
	}
	if a.delay > 0 && b.delay > 0 && a.delay != b.delay {
		return a.delay < b.delay
	}
	return a.st.index < b.st.index
}

func (s *scorer) evaluatePriorityTieredLocked(now time.Time, items []scoredEntryRef, current *scoredEntryRef) (string, string, bool, bool) {
	skipFlap := current != nil && current.available
	bestTier := -1
	var bestInTier *scoredEntryRef
	for i := range items {
		it := &items[i]
		if !it.available {
			continue
		}
		if skipFlap && it.st.tag != current.st.tag && s.isFlapGatedLocked(it.st, now) {
			continue
		}
		t := it.st.tier
		if bestTier == -1 || t < bestTier ||
			(t == bestTier && betterMeasuredDelay(*it, *bestInTier)) {
			bestTier = t
			bestInTier = it
		}
	}

	if bestInTier == nil {
		var fallback *scoredEntryRef
		for i := range items {
			cand := &items[i]
			if fallback == nil || betterTieredFallback(cand, fallback) {
				fallback = cand
			}
		}
		if current == nil || s.activeTag == "" {
			s.setActiveLocked(fallback.st.tag, "priority select", now)
			return s.activeTag, s.switchReason, true, false
		}
		if fallback.st.tag == current.st.tag {
			return s.activeTag, s.switchReason, false, false
		}
		if !current.available && betterTieredFallback(fallback, current) {
			s.setActiveLocked(fallback.st.tag, "priority failover", now)
			return s.activeTag, s.switchReason, true, false
		}
		return s.activeTag, s.switchReason, false, false
	}

	if current == nil || s.activeTag == "" {
		s.setActiveLocked(bestInTier.st.tag, "priority select", now)
		return s.activeTag, s.switchReason, true, false
	}

	if bestInTier.st.tag == current.st.tag {
		return s.activeTag, s.switchReason, false, false
	}

	if !current.available {
		s.setActiveLocked(bestInTier.st.tag, "priority failover", now)
		return s.activeTag, s.switchReason, true, false
	}

	// Higher tier has a healthy node: fail back immediately.
	if bestTier < current.st.tier {
		s.setActiveLocked(bestInTier.st.tag, "priority failback", now)
		return s.activeTag, s.switchReason, true, true
	}

	if bestTier == current.st.tier {
		if bestInTier.delay == 0 {
			return s.activeTag, s.switchReason, false, false
		}
		if current.delay > 0 && int(current.delay)-int(bestInTier.delay) <= int(s.cfg.tolerance) {
			return s.activeTag, s.switchReason, false, false
		}
		s.setActiveLocked(bestInTier.st.tag, "tier best available", now)
		return s.activeTag, s.switchReason, true, false
	}

	return s.activeTag, s.switchReason, false, false
}

func (s *scorer) evaluateLatencyLocked(now time.Time, items []scoredEntryRef, current *scoredEntryRef) (string, string, bool, bool) {
	skipFlap := current != nil && current.available
	healthy := make([]scoredEntryRef, 0, len(items))
	for _, it := range items {
		if it.available && (!skipFlap || it.st.tag == current.st.tag || !s.isFlapGatedLocked(it.st, now)) {
			healthy = append(healthy, it)
		}
	}

	var best scoredEntryRef
	if len(healthy) > 0 {
		sort.SliceStable(healthy, func(i, j int) bool {
			return betterMeasuredDelay(healthy[i], healthy[j])
		})
		best = healthy[0]
	} else {
		fallbacks := append([]scoredEntryRef(nil), items...)
		sort.SliceStable(fallbacks, func(i, j int) bool {
			if (fallbacks[i].delay > 0) != (fallbacks[j].delay > 0) {
				return fallbacks[i].delay > 0
			}
			if fallbacks[i].delay > 0 && fallbacks[j].delay > 0 && fallbacks[i].delay != fallbacks[j].delay {
				return fallbacks[i].delay < fallbacks[j].delay
			}
			return fallbacks[i].st.index < fallbacks[j].st.index
		})
		best = fallbacks[0]
	}

	if current == nil || s.activeTag == "" {
		s.setActiveLocked(best.st.tag, "best available", now)
		return s.activeTag, s.switchReason, true, false
	}

	if best.st.tag == current.st.tag {
		return s.activeTag, s.switchReason, false, false
	}

	// Strictly enforce user tolerance when current node is healthy.
	// Never switch off a healthy node onto an unmeasured 0ms candidate.
	if current.available && best.available {
		if best.delay == 0 {
			return s.activeTag, s.switchReason, false, false
		}
		if current.delay > 0 && int(current.delay)-int(best.delay) <= int(s.cfg.tolerance) {
			return s.activeTag, s.switchReason, false, false
		}
	}

	reason := "best available"
	if !current.available {
		reason = "failover"
	}
	s.setActiveLocked(best.st.tag, reason, now)
	return s.activeTag, s.switchReason, true, false
}

func (s *scorer) failureThresholdLocked() int {
	if s.cfg.selectionMode == SelectionModeFallback && s.cfg.fallbackMaxFails > 0 {
		return s.cfg.fallbackMaxFails
	}
	return 2
}

// switchFromConnectionFailure rotates away from a node experiencing consecutive real connection failures
// without corrupting its pure active-probe delay or global availability state.
func (s *scorer) switchFromConnectionFailure(
	failedTag, reason string,
	now time.Time,
	passive *passiveTracker,
	isRecentlyFailed func(tag string) bool,
) bool {
	s.mu.Lock()
	defer s.mu.Unlock()

	if len(s.order) <= 1 || s.pinnedTag != "" || failedTag == "" || s.activeTag != failedTag {
		return false
	}
	if now.IsZero() {
		now = time.Now()
	}
	recordFailureEventLocked(s.members[failedTag], now)

	threshold := s.failureThresholdLocked()
	type cand struct {
		st          *memberState
		avail       bool
		consecFails int
	}
	candidates := make([]cand, 0, len(s.order)-1)
	for _, tag := range s.order {
		if tag == failedTag {
			continue
		}
		st := s.members[tag]
		consecFails := 0
		passiveRecentFail := false
		if passive != nil {
			_, _, consecFails = passive.NodeStats(tag, now)
			if consecFails >= threshold {
				lastFail := passive.LastFailureAt(tag)
				if lastFail.IsZero() || now.Sub(lastFail) <= recentFailureWindow {
					passiveRecentFail = true
				}
			}
		}
		dialRecentFail := isRecentlyFailed != nil && isRecentlyFailed(tag)
		if passiveRecentFail || dialRecentFail {
			continue
		}
		candidates = append(candidates, cand{
			st:          st,
			avail:       st.available,
			consecFails: consecFails,
		})
	}
	if len(candidates) == 0 {
		return false
	}

	sort.SliceStable(candidates, func(i, j int) bool {
		if candidates[i].avail != candidates[j].avail {
			return candidates[i].avail
		}
		if (candidates[i].consecFails >= threshold) != (candidates[j].consecFails >= threshold) {
			return candidates[i].consecFails < threshold
		}
		if s.cfg.selectionMode == SelectionModePriority || s.cfg.selectionMode == SelectionModeFallback {
			if s.cfg.selectionMode == SelectionModePriority && s.hasTiers {
				if candidates[i].st.tier != candidates[j].st.tier {
					return candidates[i].st.tier < candidates[j].st.tier
				}
			} else {
				return candidates[i].st.index < candidates[j].st.index
			}
		}
		if candidates[i].st.lastDelay != candidates[j].st.lastDelay {
			if (candidates[i].st.lastDelay > 0) != (candidates[j].st.lastDelay > 0) {
				return candidates[i].st.lastDelay > 0
			}
			return candidates[i].st.lastDelay < candidates[j].st.lastDelay
		}
		return candidates[i].st.index < candidates[j].st.index
	})

	chosen := candidates[0].st.tag
	if chosen == "" || chosen == s.activeTag {
		return false
	}
	s.setActiveLocked(chosen, reason, now)
	return true
}

// promoteRecoveredNode switches immediately to a node whose real connection just succeeded
// when the currently active node is failing or unavailable.
func (s *scorer) promoteRecoveredNode(
	tag string,
	now time.Time,
	isActiveRecentlyFailed func(activeTag string) bool,
) bool {
	s.mu.Lock()
	defer s.mu.Unlock()

	if tag == "" || s.pinnedTag != "" {
		return false
	}
	st, ok := s.members[tag]
	if !ok {
		return false
	}

	if s.activeTag == tag {
		return false
	}
	if now.IsZero() {
		now = time.Now()
	}

	activeSt := s.members[s.activeTag]
	activeFailing := activeSt == nil || !activeSt.available || (isActiveRecentlyFailed != nil && isActiveRecentlyFailed(s.activeTag))
	if !activeFailing {
		return false
	}

	st.consecutiveFails = 0
	st.lastError = ""
	st.available = true
	s.setActiveLocked(tag, "dial recovered", now)
	return true
}

func (s *scorer) verifiedPoolLocked(now time.Time, _ *passiveTracker) []string {
	type ranked struct {
		tag   string
		index int
		tier  int
		delay uint16
	}
	var healthy []ranked
	for _, tag := range s.order {
		st := s.members[tag]
		if st.available && st.lastDelay > 0 {
			healthy = append(healthy, ranked{
				tag:   tag,
				index: st.index,
				tier:  st.tier,
				delay: st.lastDelay,
			})
		}
	}
	if len(healthy) == 0 {
		if s.activeTag != "" {
			return []string{s.activeTag}
		}
		if len(s.order) > 0 {
			return []string{s.order[0]}
		}
		return nil
	}

	filterTopSpread := func(items []ranked) []string {
		sort.SliceStable(items, func(i, j int) bool {
			if items[i].delay != items[j].delay {
				return items[i].delay < items[j].delay
			}
			return items[i].index < items[j].index
		})
		threshold := int(items[0].delay) + int(s.cfg.tolerance)
		var pool []string
		for _, h := range items {
			if int(h.delay) <= threshold || len(pool) == 0 {
				pool = append(pool, h.tag)
			}
		}
		return pool
	}

	if s.cfg.selectionMode == SelectionModePriority {
		if s.hasTiers {
			minTier := healthy[0].tier
			for _, h := range healthy[1:] {
				if h.tier < minTier {
					minTier = h.tier
				}
			}
			tierHealthy := make([]ranked, 0, len(healthy))
			for _, h := range healthy {
				if h.tier == minTier {
					tierHealthy = append(tierHealthy, h)
				}
			}
			return filterTopSpread(tierHealthy)
		}
		sort.SliceStable(healthy, func(i, j int) bool {
			return healthy[i].index < healthy[j].index
		})
		out := make([]string, len(healthy))
		for i, h := range healthy {
			out[i] = h.tag
		}
		return out
	}

	return filterTopSpread(healthy)
}

func (s *scorer) advanceRotation(now time.Time, passive *passiveTracker) string {
	s.mu.Lock()
	defer s.mu.Unlock()
	if now.IsZero() {
		now = time.Now()
	}
	if s.cfg.selectionMode == SelectionModeLatency && s.pinnedTag != "" {
		return s.pinnedTag
	}
	pool := s.verifiedPoolLocked(now, passive)
	if len(pool) == 0 {
		return s.activeTag
	}
	s.rotationIndex = (s.rotationIndex + 1) % len(pool)
	s.lastRotateAt = now
	chosen := pool[s.rotationIndex]
	if chosen != s.activeTag {
		s.setActiveLocked(chosen, "rotation", now)
	}
	return chosen
}

func (s *scorer) pickConnectionCarrier(now time.Time, passive *passiveTracker) string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.pickConnectionCarrierLocked(now, passive)
}

func (s *scorer) pickConnectionCarrierLocked(now time.Time, passive *passiveTracker) string {
	if s.pinnedTag != "" {
		return s.pinnedTag
	}
	if !s.cfg.balanceEnabled {
		if s.activeTag == "" {
			s.evaluateLocked(now)
		}
		return s.activeTag
	}
	pool := s.verifiedPoolLocked(now, passive)
	if len(pool) == 0 {
		return s.activeTag
	}
	if s.cfg.balanceMode == BalanceModePerConnection {
		idx := (s.connCounter.Add(1) - 1) % uint64(len(pool))
		return pool[idx]
	}
	// timed_rotation
	if s.lastRotateAt.IsZero() {
		s.lastRotateAt = now
	} else if now.Sub(s.lastRotateAt) >= s.cfg.balanceInterval {
		s.rotationIndex = (s.rotationIndex + 1) % len(pool)
		s.lastRotateAt = now
		if pool[s.rotationIndex] != s.activeTag {
			s.setActiveLocked(pool[s.rotationIndex], "rotation", now)
		}
	}
	return pool[s.rotationIndex%len(pool)]
}

func (s *scorer) candidateOrder(siteKey string, now time.Time, passive *passiveTracker) []string {
	out, _ := s.candidateOrderWithFailures(siteKey, now, passive, nil)
	return out
}

func (s *scorer) candidateOrderWithFailures(
	siteKey string,
	now time.Time,
	passive *passiveTracker,
	isRecentlyFailed func(tag string) bool,
) ([]string, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()

	if now.IsZero() {
		now = time.Now()
	}
	if s.pinnedTag != "" {
		if _, ok := s.members[s.pinnedTag]; ok {
			return []string{s.pinnedTag}, false
		}
	}

	if s.activeTag == "" {
		s.evaluateLocked(now)
	}

	seen := make(map[string]bool, len(s.order))
	out := make([]string, 0, len(s.order))
	addUnique := func(tag string) {
		if tag != "" && !seen[tag] {
			if _, ok := s.members[tag]; ok {
				seen[tag] = true
				out = append(out, tag)
			}
		}
	}

	threshold := s.failureThresholdLocked()
	type ranked struct {
		tag        string
		index      int
		tier       int
		delay      uint16
		avail      bool
		avoid      bool
		recentFail bool
	}
	all := make([]ranked, 0, len(s.order))
	healthyMap := make(map[string]bool, len(s.order))
	recentFailMap := make(map[string]bool, len(s.order))
	allRecentlyFailed := len(s.order) > 0
	for _, tag := range s.order {
		st := s.members[tag]
		avoid := passive != nil && siteKey != "" && passive.ShouldAvoidSite(tag, siteKey, now)
		if st.available {
			healthyMap[tag] = true
		}
		passiveFail := false
		if passive != nil {
			_, _, cf := passive.NodeStats(tag, now)
			if cf >= threshold {
				lf := passive.LastFailureAt(tag)
				passiveFail = lf.IsZero() || now.Sub(lf) <= recentFailureWindow
			}
		}
		dialFail := isRecentlyFailed != nil && isRecentlyFailed(tag)
		rf := passiveFail || dialFail
		recentFailMap[tag] = rf
		if !rf {
			allRecentlyFailed = false
		}
		all = append(all, ranked{
			tag:        tag,
			index:      st.index,
			tier:       st.tier,
			delay:      st.lastDelay,
			avail:      st.available,
			avoid:      avoid,
			recentFail: rf,
		})
	}

	// 1. Site sticky preferred healthy node (only when load-balancing is disabled and node remains competitive vs active)
	if !s.cfg.balanceEnabled && s.cfg.siteTTL > 0 && passive != nil && siteKey != "" {
		if pref := passive.PreferredSiteNode(siteKey, now); pref != "" &&
			healthyMap[pref] &&
			!passive.ShouldAvoidSite(pref, siteKey, now) &&
			(!recentFailMap[pref] || allRecentlyFailed) {
			prefCompetitive := true
			if pref != s.activeTag {
				if activeSt, ok := s.members[s.activeTag]; ok && activeSt.available && !recentFailMap[s.activeTag] {
					if prefSt, okP := s.members[pref]; okP {
						switch s.cfg.selectionMode {
						case SelectionModeFallback:
							prefCompetitive = prefSt.index <= activeSt.index
						case SelectionModePriority:
							if s.hasTiers {
								prefCompetitive = prefSt.tier < activeSt.tier ||
									(prefSt.tier == activeSt.tier && (activeSt.lastDelay == 0 || prefSt.lastDelay == 0 || int(prefSt.lastDelay)-int(activeSt.lastDelay) <= int(s.cfg.tolerance)))
							} else {
								prefCompetitive = prefSt.index <= activeSt.index
							}
						default:
							if activeSt.lastDelay > 0 && prefSt.lastDelay > 0 && int(prefSt.lastDelay)-int(activeSt.lastDelay) > int(s.cfg.tolerance) {
								prefCompetitive = false
							}
						}
					}
				}
			}
			if prefCompetitive {
				addUnique(pref)
			}
		}
	}

	// 2. Current carrier (single active or balanced rotation/per-conn slot) if not site-avoided or recently failed
	carrier := s.pickConnectionCarrierLocked(now, passive)
	if carrier != "" &&
		(passive == nil || siteKey == "" || !passive.ShouldAvoidSite(carrier, siteKey, now)) &&
		(!recentFailMap[carrier] || allRecentlyFailed) {
		if len(healthyMap) == 0 || healthyMap[carrier] {
			addUnique(carrier)
		}
	}

	// If the warm winner fails to dial, try the previous working carrier before
	// other hints. Never override site avoidance or balance preferences.
	if !s.cfg.balanceEnabled && s.switchReason == "cached resume" && s.lastGoodTag != "" &&
		healthyMap[s.lastGoodTag] && !recentFailMap[s.lastGoodTag] &&
		(passive == nil || siteKey == "" || !passive.ShouldAvoidSite(s.lastGoodTag, siteKey, now)) {
		addUnique(s.lastGoodTag)
	}

	// Sort remaining candidates deterministically: non-failed nodes first, then availability/avoid/mode/delay
	sort.SliceStable(all, func(i, j int) bool {
		if all[i].recentFail != all[j].recentFail {
			return !all[i].recentFail
		}
		if all[i].avail != all[j].avail {
			return all[i].avail
		}
		if all[i].avoid != all[j].avoid {
			return !all[i].avoid
		}
		if s.cfg.selectionMode == SelectionModePriority || s.cfg.selectionMode == SelectionModeFallback {
			if s.cfg.selectionMode == SelectionModePriority && s.hasTiers {
				if all[i].tier != all[j].tier {
					return all[i].tier < all[j].tier
				}
			} else {
				return all[i].index < all[j].index
			}
		}
		if all[i].delay > 0 && all[j].delay > 0 && all[i].delay != all[j].delay {
			return all[i].delay < all[j].delay
		}
		if (all[i].delay > 0) != (all[j].delay > 0) {
			return all[i].delay > 0
		}
		return all[i].index < all[j].index
	})

	for _, r := range all {
		addUnique(r.tag)
	}
	return out, allRecentlyFailed
}
