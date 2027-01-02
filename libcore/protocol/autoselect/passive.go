package autoselect

import (
	"container/list"
	"net"
	"net/netip"
	"strings"
	"sync"
	"time"

	customUrltest "libcore/protocol/urltest"

	"golang.org/x/net/publicsuffix"
)

const (
	recentOutcomeWindow  = 10
	maxSiteMemoryEntries = 2048
	siteAvoidDuration    = 10 * time.Minute
)

type passiveNodeStats struct {
	recent           []bool
	consecutiveFails int
	ttfbEMA          float64
	lastFailAt       time.Time
}

type siteEntry struct {
	siteKey   string
	nodeTag   string
	updatedAt time.Time
}

type avoidKey struct {
	siteKey string
	nodeTag string
}

type passiveTracker struct {
	mu            sync.RWMutex
	siteStickyTTL time.Duration
	siteOnly      bool
	nowFn         func() time.Time

	nodes     map[string]*passiveNodeStats
	siteList  *list.List
	siteMap   map[string]*list.Element
	siteAvoid map[avoidKey]time.Time
}

func newPassiveTracker(siteStickyTTL time.Duration) *passiveTracker {
	return &passiveTracker{
		siteStickyTTL: siteStickyTTL,
		nowFn:         time.Now,
		nodes:         make(map[string]*passiveNodeStats),
		siteList:      list.New(),
		siteMap:       make(map[string]*list.Element),
		siteAvoid:     make(map[avoidKey]time.Time),
	}
}

func (p *passiveTracker) now() time.Time {
	if p != nil && p.nowFn != nil {
		return p.nowFn()
	}
	return time.Now()
}

func (p *passiveTracker) getNodeLocked(tag string) *passiveNodeStats {
	st, ok := p.nodes[tag]
	if !ok {
		st = &passiveNodeStats{}
		p.nodes[tag] = st
	}
	return st
}

func (p *passiveTracker) RecordSuccess(nodeTag, destHost string, ttfb time.Duration) {
	if p == nil || nodeTag == "" {
		return
	}
	now := p.now()
	siteKey := normalizeSiteKey(destHost)

	p.mu.Lock()
	defer p.mu.Unlock()

	if !p.siteOnly {
		st := p.getNodeLocked(nodeTag)
		st.recent = append(st.recent, true)
		if len(st.recent) > recentOutcomeWindow {
			st.recent = append([]bool(nil), st.recent[len(st.recent)-recentOutcomeWindow:]...)
		}
		st.consecutiveFails = 0

		if ttfb > 0 {
			ms := float64(ttfb) / float64(time.Millisecond)
			if ms < 1 {
				ms = 1
			}
			if st.ttfbEMA == 0 {
				st.ttfbEMA = ms
			} else {
				st.ttfbEMA = 0.3*ms + 0.7*st.ttfbEMA
			}
		}

	}
	if p.siteStickyTTL > 0 && siteKey != "" {
		delete(p.siteAvoid, avoidKey{siteKey: siteKey, nodeTag: nodeTag})
		p.rememberSiteLocked(siteKey, nodeTag, now)
	}
}

func (p *passiveTracker) RecordFailure(nodeTag, destHost string) {
	if p == nil || nodeTag == "" {
		return
	}
	now := p.now()
	siteKey := normalizeSiteKey(destHost)

	p.mu.Lock()
	defer p.mu.Unlock()

	if !p.siteOnly {
		st := p.getNodeLocked(nodeTag)
		st.recent = append(st.recent, false)
		if len(st.recent) > recentOutcomeWindow {
			st.recent = append([]bool(nil), st.recent[len(st.recent)-recentOutcomeWindow:]...)
		}
		st.consecutiveFails++
		st.lastFailAt = now

	}
	if p.siteStickyTTL > 0 && siteKey != "" {
		if len(p.siteAvoid) >= maxSiteMemoryEntries {
			for key, until := range p.siteAvoid {
				if !now.Before(until) {
					delete(p.siteAvoid, key)
				}
			}
		}
		key := avoidKey{siteKey: siteKey, nodeTag: nodeTag}
		if _, known := p.siteAvoid[key]; known || len(p.siteAvoid) < maxSiteMemoryEntries {
			p.siteAvoid[key] = now.Add(min(siteAvoidDuration, p.siteStickyTTL))
		}
		if el, ok := p.siteMap[siteKey]; ok {
			entry := el.Value.(*siteEntry)
			if entry.nodeTag == nodeTag {
				p.siteList.Remove(el)
				delete(p.siteMap, siteKey)
			}
		}
	}
}

func (p *passiveTracker) LastFailureAt(nodeTag string) time.Time {
	if p == nil || nodeTag == "" {
		return time.Time{}
	}
	p.mu.RLock()
	defer p.mu.RUnlock()
	if st, ok := p.nodes[nodeTag]; ok {
		return st.lastFailAt
	}
	return time.Time{}
}

// ClearNodeFailure resets consecutive connection failures for a recovered node.
func (p *passiveTracker) ClearNodeFailure(nodeTag string) {
	if p == nil || nodeTag == "" {
		return
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	if st, ok := p.nodes[nodeTag]; ok {
		st.consecutiveFails = 0
		st.lastFailAt = time.Time{}
	}
}

func (p *passiveTracker) NodeStats(nodeTag string, now time.Time) (ttfbMs float64, recentSuccesses int, consecutiveFails int) {
	if p == nil || nodeTag == "" {
		return 0, 0, 0
	}
	p.mu.RLock()
	defer p.mu.RUnlock()
	st, ok := p.nodes[nodeTag]
	if !ok {
		return 0, 0, 0
	}
	return st.ttfbEMA, countTrue(st.recent), st.consecutiveFails
}

func (p *passiveTracker) PreferredSiteNode(destHost string, now time.Time) string {
	if p == nil || p.siteStickyTTL <= 0 || destHost == "" {
		return ""
	}
	siteKey := normalizeSiteKey(destHost)
	if siteKey == "" {
		return ""
	}
	if now.IsZero() {
		now = p.now()
	}
	p.mu.RLock()
	defer p.mu.RUnlock()
	el, ok := p.siteMap[siteKey]
	if !ok {
		return ""
	}
	entry := el.Value.(*siteEntry)
	if now.Sub(entry.updatedAt) >= p.siteStickyTTL {
		return ""
	}
	return entry.nodeTag
}

func (p *passiveTracker) ShouldAvoidSite(nodeTag, destHost string, now time.Time) bool {
	if p == nil || nodeTag == "" || destHost == "" {
		return false
	}
	siteKey := normalizeSiteKey(destHost)
	if siteKey == "" {
		return false
	}
	if now.IsZero() {
		now = p.now()
	}
	p.mu.RLock()
	defer p.mu.RUnlock()
	until, ok := p.siteAvoid[avoidKey{siteKey: siteKey, nodeTag: nodeTag}]
	return ok && now.Before(until)
}

func (p *passiveTracker) LearnedSiteCount(now time.Time) int {
	if p == nil || p.siteStickyTTL <= 0 {
		return 0
	}
	if now.IsZero() {
		now = p.now()
	}
	p.mu.RLock()
	defer p.mu.RUnlock()
	cnt := 0
	for el := p.siteList.Front(); el != nil; el = el.Next() {
		entry := el.Value.(*siteEntry)
		if now.Sub(entry.updatedAt) < p.siteStickyTTL {
			cnt++
		}
	}
	return cnt
}

func (p *passiveTracker) removeMembers(removed map[string]bool) {
	if p == nil {
		return
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	for tag := range p.nodes {
		if removed[tag] {
			delete(p.nodes, tag)
		}
	}
	for key := range p.siteAvoid {
		if removed[key.nodeTag] {
			delete(p.siteAvoid, key)
		}
	}
	for site, el := range p.siteMap {
		if removed[el.Value.(*siteEntry).nodeTag] {
			p.siteList.Remove(el)
			delete(p.siteMap, site)
		}
	}
}

func (p *passiveTracker) ClearLearned() {
	if p == nil {
		return
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	p.siteList.Init()
	p.siteMap = make(map[string]*list.Element)
	p.siteAvoid = make(map[avoidKey]time.Time)
}

func (p *passiveTracker) ExportSites(now time.Time) []persistedSiteRecord {
	if p == nil || p.siteStickyTTL <= 0 {
		return nil
	}
	if now.IsZero() {
		now = p.now()
	}
	p.mu.RLock()
	defer p.mu.RUnlock()
	out := make([]persistedSiteRecord, 0, p.siteList.Len())
	for el := p.siteList.Front(); el != nil; el = el.Next() {
		entry := el.Value.(*siteEntry)
		if now.Sub(entry.updatedAt) < p.siteStickyTTL {
			out = append(out, persistedSiteRecord{
				SiteKey:     entry.siteKey,
				NodeTag:     entry.nodeTag,
				UpdatedAtMs: entry.updatedAt.UnixMilli(),
			})
		}
	}
	return out
}

func (p *passiveTracker) ImportSites(records []persistedSiteRecord, validMembers map[string]bool, now time.Time) {
	if p == nil || p.siteStickyTTL <= 0 || len(records) == 0 {
		return
	}
	if now.IsZero() {
		now = p.now()
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	// Iterate in reverse so earlier entries (most recent) end up at the front.
	for i := len(records) - 1; i >= 0; i-- {
		rec := records[i]
		if rec.SiteKey == "" || rec.NodeTag == "" {
			continue
		}
		if validMembers != nil && !validMembers[rec.NodeTag] {
			continue
		}
		updatedAt := time.UnixMilli(rec.UpdatedAtMs)
		if rec.UpdatedAtMs <= 0 || now.Sub(updatedAt) >= p.siteStickyTTL {
			continue
		}
		p.rememberSiteLocked(rec.SiteKey, rec.NodeTag, updatedAt)
	}
}

func (p *passiveTracker) rememberSiteLocked(siteKey, nodeTag string, now time.Time) {
	if el, ok := p.siteMap[siteKey]; ok {
		entry := el.Value.(*siteEntry)
		entry.nodeTag = nodeTag
		entry.updatedAt = now
		p.siteList.MoveToFront(el)
		return
	}
	entry := &siteEntry{
		siteKey:   siteKey,
		nodeTag:   nodeTag,
		updatedAt: now,
	}
	el := p.siteList.PushFront(entry)
	p.siteMap[siteKey] = el
	for p.siteList.Len() > maxSiteMemoryEntries {
		back := p.siteList.Back()
		if back == nil {
			break
		}
		old := back.Value.(*siteEntry)
		p.siteList.Remove(back)
		delete(p.siteMap, old.siteKey)
	}
}

func countTrue(vals []bool) int {
	c := 0
	for _, v := range vals {
		if v {
			c++
		}
	}
	return c
}

func normalizeSiteKey(raw string) string {
	host := strings.TrimSpace(raw)
	if host == "" {
		return ""
	}
	if h, _, err := net.SplitHostPort(host); err == nil {
		host = h
	}
	host = strings.TrimPrefix(host, "[")
	host = strings.TrimSuffix(host, "]")
	host = strings.TrimSuffix(host, ".")
	host = strings.ToLower(host)
	if host == "" {
		return ""
	}
	if ip, err := netip.ParseAddr(host); err == nil {
		ip = ip.Unmap()
		if ip.Is4() {
			return netip.PrefixFrom(ip, 24).Masked().String()
		}
		if ip.Is6() {
			return netip.PrefixFrom(ip, 48).Masked().String()
		}
		return ip.String()
	}
	if root, err := publicsuffix.EffectiveTLDPlusOne(host); err == nil && root != "" {
		return root
	}
	return host
}

func newPassiveConn(conn net.Conn, onSuccess func(time.Duration), onFail func(), nowFn func() time.Time) *customUrltest.PassiveConn {
	return customUrltest.NewPassiveConn(conn, onSuccess, onFail, nil, 0, nowFn)
}

func newPassiveConnWithStall(conn net.Conn, onSuccess func(time.Duration), onFail func(), onStall func(), stallTimeout time.Duration, nowFn func() time.Time) *customUrltest.PassiveConn {
	return customUrltest.NewPassiveConn(conn, onSuccess, onFail, onStall, stallTimeout, nowFn)
}

func newPassivePacketConn(conn net.PacketConn, onSuccess func(time.Duration), onFail func(), nowFn func() time.Time) *customUrltest.PassivePacketConn {
	return customUrltest.NewPassivePacketConn(conn, onSuccess, onFail, nil, 0, nowFn)
}

func newPassivePacketConnWithStall(conn net.PacketConn, onSuccess func(time.Duration), onFail func(), onStall func(), stallTimeout time.Duration, nowFn func() time.Time) *customUrltest.PassivePacketConn {
	return customUrltest.NewPassivePacketConn(conn, onSuccess, onFail, onStall, stallTimeout, nowFn)
}
