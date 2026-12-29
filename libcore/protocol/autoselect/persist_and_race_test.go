package autoselect

import (
	"context"
	"errors"
	"net"
	"os"
	"path/filepath"
	"sync/atomic"
	"testing"
	"time"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/common/urltest"
	"github.com/sagernet/sing/common/buf"
	"github.com/sagernet/sing/common/metadata"
)

func TestAutoSelectPersistRoundTripAcrossRestart(t *testing.T) {
	persistCacheFileOverride = filepath.Join(t.TempDir(), "autoselect_cache.json")
	t.Cleanup(func() { persistCacheFileOverride = "" })

	mgr1 := &mockOutboundManager{
		items: map[string]adapter.Outbound{
			"hk-1": newMockMember("hk-1"),
			"hk-2": newMockMember("hk-2"),
		},
	}
	ctx1 := newAutoSelectTestContext(mgr1)
	defer func() { _ = mgr1.Close() }()

	g1, err := NewAutoSelect(ctx1, nil, nil, "group-main", AutoSelectOptions{
		Outbounds:     outboundRefs("hk-1", "hk-2"),
		CacheKey:      "profile_546_test",
		SelectionMode: SelectionModeLatency,
	})
	if err != nil {
		t.Fatalf("NewAutoSelect g1 failed: %v", err)
	}
	baseNow := time.Now()
	g1.nowFn = func() time.Time { return baseNow }
	g1.scorer.recordSample("hk-1", 120, nil, baseNow)
	g1.scorer.recordSample("hk-2", 25, nil, baseNow)
	g1.scorer.evaluate(baseNow, g1.passive)
	if g1.Now() != "hk-2" {
		t.Fatalf("expected hk-2 active before close, got %q", g1.Now())
	}
	g1.passive.RecordSuccess("hk-2", "api.telegram.org", 18*time.Millisecond)
	_ = g1.Close()

	mgr2 := &mockOutboundManager{
		items: map[string]adapter.Outbound{
			"hk-1": newMockMember("hk-1"),
			"hk-2": newMockMember("hk-2"),
		},
	}
	ctx2 := newAutoSelectTestContext(mgr2)
	g2, err := NewAutoSelect(ctx2, nil, nil, "group-main", AutoSelectOptions{
		Outbounds:     outboundRefs("hk-1", "hk-2"),
		CacheKey:      "profile_546_test",
		SelectionMode: SelectionModeLatency,
	})
	if err != nil {
		t.Fatalf("NewAutoSelect g2 failed: %v", err)
	}
	defer func() { _ = g2.Close() }()

	if g2.Now() != "hk-2" {
		t.Fatalf("expected restored active node hk-2 immediately after restart, got %q", g2.Now())
	}
	if !g2.scorer.hasWarmState() || !g2.scorer.hasAnyVerifiedHealthy() {
		t.Fatalf("expected warm state and healthy member restored")
	}
	if pref := g2.passive.PreferredSiteNode("web.telegram.org", baseNow); pref != "hk-2" {
		t.Fatalf("expected persisted site memory telegram.org -> hk-2, got %q", pref)
	}
	if h := g2.ctx; h != nil {
		hist := urltest.NewHistoryStorage()
		_ = hist
	}
}

func TestAutoSelectColdStartRaceBeatsSlowFirstNode(t *testing.T) {
	persistCacheFileOverride = filepath.Join(t.TempDir(), "race_cache.json")
	t.Cleanup(func() { persistCacheFileOverride = "" })

	slow := newMockMember("slow-1")
	fast := newMockMember("fast-2")

	var slowDials atomic.Int32
	slow.dialFn = func(ctx context.Context, network string, destination metadata.Socksaddr) (net.Conn, error) {
		slowDials.Add(1)
		select {
		case <-ctx.Done():
			return nil, ctx.Err()
		case <-time.After(1500 * time.Millisecond):
			return nil, errors.New("slow timeout")
		}
	}
	fast.dialFn = func(ctx context.Context, network string, destination metadata.Socksaddr) (net.Conn, error) {
		c1, _ := net.Pipe()
		return c1, nil
	}

	mgr := &mockOutboundManager{
		items: map[string]adapter.Outbound{
			"slow-1": slow,
			"fast-2": fast,
		},
	}
	ctx := newAutoSelectTestContext(mgr)
	g, err := NewAutoSelect(ctx, nil, nil, "group-race", AutoSelectOptions{
		Outbounds:     outboundRefs("slow-1", "fast-2"),
		SelectionMode: SelectionModeLatency,
	})
	if err != nil {
		t.Fatalf("NewAutoSelect failed: %v", err)
	}
	defer func() { _ = g.Close() }()

	start := time.Now()
	conn, err := g.DialContext(context.Background(), "tcp", metadata.ParseSocksaddr("example.com:443"))
	elapsed := time.Since(start)
	if err != nil {
		t.Fatalf("DialContext cold race failed: %v", err)
	}
	_ = conn.Close()

	if slowDials.Load() == 0 {
		t.Fatalf("expected slow-1 to be attempted first")
	}
	if elapsed > 600*time.Millisecond {
		t.Fatalf("cold-start Happy-Eyeballs race took too long: %s", elapsed)
	}
}

func TestPassiveConnReadWriteBufferAndReplaceableContract(t *testing.T) {
	c1, c2 := net.Pipe()
	defer c1.Close()
	defer c2.Close()

	var succeeded atomic.Bool
	pConn := newPassiveConn(c1, func(ttfb time.Duration) {
		succeeded.Store(true)
	}, nil, time.Now)

	if pConn.WriterReplaceable() {
		t.Fatalf("WriterReplaceable must stay false before uplink write and downlink response")
	}

	writeBuf := buf.New()
	_, _ = writeBuf.Write([]byte("hello"))
	go func() {
		tmp := make([]byte, 16)
		_, _ = c2.Read(tmp)
		_, _ = c2.Write([]byte("world"))
	}()
	if err := pConn.WriteBuffer(writeBuf); err != nil {
		t.Fatalf("WriteBuffer failed: %v", err)
	}
	if pConn.WriterReplaceable() {
		t.Fatalf("WriterReplaceable must stay false before downlink response")
	}
	readBuf := buf.New()
	if err := pConn.ReadBuffer(readBuf); err != nil {
		t.Fatalf("ReadBuffer failed: %v", err)
	}
	if string(readBuf.Bytes()) != "world" {
		t.Fatalf("expected 'world', got %q", string(readBuf.Bytes()))
	}
	if !succeeded.Load() || !pConn.ReaderReplaceable() || !pConn.WriterReplaceable() {
		t.Fatalf("expected succeeded and both replaceable flags true after downlink response")
	}
}

func TestAutoSelectPersistModeChangeIgnoresStaleActiveTag(t *testing.T) {
	persistCacheFileOverride = filepath.Join(t.TempDir(), "mode_switch_cache.json")
	t.Cleanup(func() { persistCacheFileOverride = "" })

	mgr1 := &mockOutboundManager{
		items: map[string]adapter.Outbound{
			"hk-1": newMockMember("hk-1"),
			"hk-2": newMockMember("hk-2"),
		},
	}
	ctx1 := newAutoSelectTestContext(mgr1)
	defer func() { _ = mgr1.Close() }()

	g1, err := NewAutoSelect(ctx1, nil, nil, "group-main", AutoSelectOptions{
		Outbounds:     outboundRefs("hk-1", "hk-2"),
		CacheKey:      "profile_mode_switch_test",
		SelectionMode: SelectionModeLatency,
	})
	if err != nil {
		t.Fatalf("NewAutoSelect g1 failed: %v", err)
	}
	baseNow := time.Now()
	g1.nowFn = func() time.Time { return baseNow }
	g1.scorer.recordSample("hk-1", 120, nil, baseNow)
	g1.scorer.recordSample("hk-2", 25, nil, baseNow)
	g1.scorer.evaluate(baseNow, g1.passive)
	if g1.Now() != "hk-2" {
		t.Fatalf("expected hk-2 active under latency mode, got %q", g1.Now())
	}
	g1.passive.RecordSuccess("hk-2", "api.telegram.org", 20*time.Millisecond)
	_ = g1.Close()

	mgr2 := &mockOutboundManager{
		items: map[string]adapter.Outbound{
			"hk-1": newMockMember("hk-1"),
			"hk-2": newMockMember("hk-2"),
		},
	}
	ctx2 := newAutoSelectTestContext(mgr2)
	defer func() { _ = mgr2.Close() }()

	fallbackAutoRevert := false
	g2, err := NewAutoSelect(ctx2, nil, nil, "group-main", AutoSelectOptions{
		Outbounds:          outboundRefs("hk-1", "hk-2"),
		CacheKey:           "profile_mode_switch_test",
		SelectionMode:      SelectionModeFallback,
		FallbackAutoRevert: &fallbackAutoRevert,
	})
	if err != nil {
		t.Fatalf("NewAutoSelect g2 failed: %v", err)
	}
	defer func() { _ = g2.Close() }()

	if g2.Now() != "hk-1" {
		t.Fatalf("expected fallback mode switch to select primary node hk-1 instead of stale hk-2, got %q", g2.Now())
	}
	if !g2.scorer.hasMemberDelay("hk-1") || !g2.scorer.hasMemberDelay("hk-2") {
		t.Fatalf("expected latency cache preserved across selection mode change")
	}
	if pref := g2.passive.PreferredSiteNode("web.telegram.org", baseNow); pref != "" {
		t.Fatalf("expected stale site memory from old selection mode to be ignored, got %q", pref)
	}
}

func TestShouldSkipPersistedWriteAndCacheInvalidation(t *testing.T) {
	baseMs := int64(1_700_000_000_000)
	prev := persistedGroupState{
		FastestTag:    "hk-1",
		LastGoodTag:   "hk-1",
		ActiveTag:     "hk-1",
		SelectionMode: SelectionModeLatency,
		Delays:        map[string]uint16{"hk-1": 40, "hk-2": 80},
		Sites:         []persistedSiteRecord{{SiteKey: "example.com", NodeTag: "hk-1", UpdatedAtMs: baseMs}},
		SavedAtMs:     baseMs,
	}

	// Small delay jitter (<15ms) and age (<15m) skips write.
	same := clonePersistedGroupState(prev)
	same.Delays["hk-1"] = 54
	same.SavedAtMs = baseMs + int64(10*time.Minute/time.Millisecond)
	same.Sites[0].UpdatedAtMs = same.SavedAtMs
	if !shouldSkipPersistedWrite(prev, same, true, persistedSkipMaxDelayDiff, persistedSkipMaxAge) {
		t.Fatalf("expected small jitter within maxAge to skip write")
	}

	// Missing previous state, delay diff >=15ms, active/fastest/mode/site/member changes, or age >=15m must write.
	if shouldSkipPersistedWrite(prev, same, false, persistedSkipMaxDelayDiff, persistedSkipMaxAge) {
		t.Fatalf("expected write when hasPrev is false")
	}
	bigDiff := clonePersistedGroupState(prev)
	bigDiff.Delays["hk-1"] = 55
	if shouldSkipPersistedWrite(prev, bigDiff, true, persistedSkipMaxDelayDiff, persistedSkipMaxAge) {
		t.Fatalf("expected write when delay diff >= 15ms")
	}
	aged := clonePersistedGroupState(prev)
	aged.SavedAtMs = baseMs + persistedSkipMaxAge.Milliseconds()
	if shouldSkipPersistedWrite(prev, aged, true, persistedSkipMaxDelayDiff, persistedSkipMaxAge) {
		t.Fatalf("expected write when age >= 15m")
	}
	activeChanged := clonePersistedGroupState(prev)
	activeChanged.ActiveTag = "hk-2"
	if shouldSkipPersistedWrite(prev, activeChanged, true, persistedSkipMaxDelayDiff, persistedSkipMaxAge) {
		t.Fatalf("expected write when ActiveTag changed")
	}
	memberChanged := clonePersistedGroupState(prev)
	memberChanged.Delays["hk-3"] = 90
	if shouldSkipPersistedWrite(prev, memberChanged, true, persistedSkipMaxDelayDiff, persistedSkipMaxAge) {
		t.Fatalf("expected write when member set changed")
	}
	siteChanged := clonePersistedGroupState(prev)
	siteChanged.Sites[0].NodeTag = "hk-2"
	if shouldSkipPersistedWrite(prev, siteChanged, true, persistedSkipMaxDelayDiff, persistedSkipMaxAge) {
		t.Fatalf("expected write when site mapping changed")
	}
	modeChanged := clonePersistedGroupState(prev)
	modeChanged.SelectionMode = SelectionModeFallback
	if shouldSkipPersistedWrite(prev, modeChanged, true, persistedSkipMaxDelayDiff, persistedSkipMaxAge) {
		t.Fatalf("expected write when SelectionMode changed")
	}

	// Verify AutoSelect.saveState() skips identical writes while Close()/PinOutbound() force-write.
	cachePath := filepath.Join(t.TempDir(), "skip_write_cache.json")
	persistCacheFileOverride = cachePath
	t.Cleanup(func() { persistCacheFileOverride = "" })

	mgr := &mockOutboundManager{
		items: map[string]adapter.Outbound{
			"hk-1": newMockMember("hk-1"),
			"hk-2": newMockMember("hk-2"),
		},
	}
	ctx := newAutoSelectTestContext(mgr)
	defer func() { _ = mgr.Close() }()

	g, err := NewAutoSelect(ctx, nil, nil, "group-skip", AutoSelectOptions{
		Outbounds:     outboundRefs("hk-1", "hk-2"),
		CacheKey:      "skip_test",
		SelectionMode: SelectionModeLatency,
	})
	if err != nil {
		t.Fatalf("NewAutoSelect failed: %v", err)
	}
	t0 := time.UnixMilli(baseMs)
	g.nowFn = func() time.Time { return t0 }
	g.scorer.recordSample("hk-1", 40, nil, t0)
	g.scorer.recordSample("hk-2", 80, nil, t0)
	g.scorer.evaluate(t0, g.passive)
	g.saveState()

	oldTime := time.Now().Add(-5 * time.Second).Truncate(time.Second)
	if err := os.Chtimes(cachePath, oldTime, oldTime); err != nil {
		t.Fatalf("chtimes failed: %v", err)
	}
	// Identical saveState() call 1 minute later must NOT rewrite the file.
	t1 := t0.Add(1 * time.Minute)
	g.nowFn = func() time.Time { return t1 }
	g.saveState()
	infoAfterSkip, err := os.Stat(cachePath)
	if err != nil {
		t.Fatalf("stat after skip failed: %v", err)
	}
	if !infoAfterSkip.ModTime().Equal(oldTime) {
		t.Fatalf("expected saveState() to skip rewriting unchanged state, mtime changed from %v to %v", oldTime, infoAfterSkip.ModTime())
	}

	// Close() calls saveStateWithMode(true), which must rewrite the file.
	_ = g.Close()
	infoAfterClose, err := os.Stat(cachePath)
	if err != nil {
		t.Fatalf("stat after close failed: %v", err)
	}
	if infoAfterClose.ModTime().Equal(oldTime) {
		t.Fatalf("expected Close() to force-write state file")
	}

	// External overwrite with bumped mtime invalidates in-memory root cache.
	extData := []byte(`{"groups":{"skip_test":{"active_tag":"hk-2","fastest_tag":"hk-2","selection_mode":"latency","delays":{"hk-1":90,"hk-2":20}}}}`)
	if err := os.WriteFile(cachePath, extData, 0600); err != nil {
		t.Fatalf("external write failed: %v", err)
	}
	futureTime := infoAfterClose.ModTime().Add(2 * time.Second)
	if err := os.Chtimes(cachePath, futureTime, futureTime); err != nil {
		t.Fatalf("chtimes future failed: %v", err)
	}
	loaded, ok := loadPersistedGroupState("skip_test", t1)
	if !ok || loaded.ActiveTag != "hk-2" || loaded.Delays["hk-2"] != 20 {
		t.Fatalf("expected cache invalidation on external file update, got ok=%v state=%+v", ok, loaded)
	}
}

func TestAutoSelectScopeClosesProberAndPersists(t *testing.T) {
	cachePath := filepath.Join(t.TempDir(), "scope_close_cache.json")
	persistCacheFileOverride = cachePath
	t.Cleanup(func() { persistCacheFileOverride = "" })

	mgr := &mockOutboundManager{
		items: map[string]adapter.Outbound{
			"hk-1": newMockMember("hk-1"),
			"hk-2": newMockMember("hk-2"),
		},
	}
	ctx := newAutoSelectTestContext(mgr)
	defer func() { _ = mgr.Close() }()

	g, err := NewAutoSelect(ctx, nil, nil, "group-scope", AutoSelectOptions{
		Outbounds:     outboundRefs("hk-1", "hk-2"),
		CacheKey:      "scope_test",
		SelectionMode: SelectionModeLatency,
	})
	if err != nil {
		t.Fatalf("NewAutoSelect failed: %v", err)
	}
	scope := adapter.NewScope(ctx, nil)
	if err := g.Start(adapter.StartStateStart, scope); err != nil {
		t.Fatalf("Start(StartStateStart) failed: %v", err)
	}
	if err := g.Start(adapter.StartStateStarted, scope); err != nil {
		t.Fatalf("Start(StartStateStarted) failed: %v", err)
	}
	now := time.Now()
	g.nowFn = func() time.Time { return now }
	g.scorer.recordSample("hk-1", 42, nil, now)
	g.scorer.recordSample("hk-2", 95, nil, now)
	g.scorer.evaluate(now, g.passive)

	if err := scope.Close(); err != nil {
		t.Fatalf("scope.Close() failed: %v", err)
	}
	if !g.closed.Load() {
		t.Fatalf("expected AutoSelect closed after scope.Close()")
	}
	if !g.prober.isClosed() {
		t.Fatalf("expected AutoSelect prober closed after scope.Close()")
	}
	loaded, ok := loadPersistedGroupState("scope_test", now)
	if !ok || loaded.ActiveTag != "hk-1" || loaded.Delays["hk-1"] != 42 {
		t.Fatalf("expected scope.Close() to persist latest state, got ok=%v state=%+v", ok, loaded)
	}
}

