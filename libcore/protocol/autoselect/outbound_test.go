package autoselect

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"net"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/adapter/outbound"
	"github.com/sagernet/sing-box/common/interrupt"
	"github.com/sagernet/sing-box/common/urltest"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing/common/bufio"
	"github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
	"github.com/sagernet/sing/service"
)

type mockMemberOutbound struct {
	outbound.Adapter
	dialFn func(ctx context.Context, network string, destination metadata.Socksaddr) (net.Conn, error)
}

func newMockMember(tag string) *mockMemberOutbound {
	return &mockMemberOutbound{
		Adapter: outbound.NewAdapter("mock", tag, []string{N.NetworkTCP, N.NetworkUDP}, nil),
	}
}

func (m *mockMemberOutbound) DialContext(ctx context.Context, network string, destination metadata.Socksaddr) (net.Conn, error) {
	if m.dialFn != nil {
		return m.dialFn(ctx, network, destination)
	}
	c1, c2 := net.Pipe()
	_ = c2.Close()
	return c1, nil
}

func (m *mockMemberOutbound) ListenPacket(ctx context.Context, destination metadata.Socksaddr) (net.PacketConn, error) {
	return nil, errors.New("not implemented")
}

type mockOutboundManager struct {
	items map[string]adapter.Outbound
}

func (m *mockOutboundManager) Start(stage adapter.StartStage, scope *adapter.Scope) error { return nil }
func (m *mockOutboundManager) Close() error                                               { return nil }
func (m *mockOutboundManager) Outbounds() []adapter.Outbound {
	out := make([]adapter.Outbound, 0, len(m.items))
	for _, v := range m.items {
		out = append(out, v)
	}
	return out
}
func (m *mockOutboundManager) Outbound(tag string) (adapter.Outbound, bool) {
	v, ok := m.items[tag]
	return v, ok
}
func (m *mockOutboundManager) BindReference(reference option.OutboundReference, tag *string) error {
	if tag != nil {
		*tag = reference.Tag
	}
	return nil
}
func (m *mockOutboundManager) Default() adapter.Outbound { return nil }
func (m *mockOutboundManager) Create(ctx context.Context, router adapter.Router, logger log.ContextLogger, tag string, outboundType string, options any) error {
	return nil
}
func (m *mockOutboundManager) CreateEndpoint(context.Context, adapter.Router, log.ContextLogger, string, string, any) error {
	return errors.New("unexpected endpoint creation")
}

func newAutoSelectTestContext(mgr adapter.OutboundManager) context.Context {
	ctx := context.Background()
	ctx = service.ContextWith[adapter.OutboundManager](ctx, mgr)
	ctx = service.ContextWithPtr(ctx, urltest.NewHistoryStorage())
	return ctx
}

func TestAutoSelectPinFailoverSnapshotAndUnifiedInterrupt(t *testing.T) {
	m1 := newMockMember("sg-1")
	m2 := newMockMember("sg-2")
	m1.dialFn = func(ctx context.Context, network string, destination metadata.Socksaddr) (net.Conn, error) {
		return nil, errors.New("dial timeout on sg-1")
	}
	m2.dialFn = func(ctx context.Context, network string, destination metadata.Socksaddr) (net.Conn, error) {
		c1, _ := net.Pipe()
		return c1, nil
	}

	mgr := &mockOutboundManager{
		items: map[string]adapter.Outbound{
			"sg-1": m1,
			"sg-2": m2,
		},
	}
	ctx := newAutoSelectTestContext(mgr)

	opts := AutoSelectOptions{
		Outbounds:                 outboundRefs("sg-1", "sg-2"),
		SelectionMode:             SelectionModePriority,
		InterruptExistConnections: true,
	}

	ob, err := NewAutoSelect(ctx, nil, log.NewNOPFactory().Logger(), "strategy-sg", opts)
	if err != nil {
		t.Fatalf("NewAutoSelect error: %v", err)
	}
	now := time.Now()
	ob.scorer.recordSample("sg-1", 45, nil, now)
	ob.scorer.recordSample("sg-2", 90, nil, now)
	ob.scorer.evaluate(now, ob.passive)

	snap := ob.GroupSnapshot()
	if snap.ActiveTag != "sg-1" || snap.StrategyType != TypeAutoSelect {
		t.Fatalf("unexpected initial snapshot: active=%q type=%q", snap.ActiveTag, snap.StrategyType)
	}
	if snap.AvailableCount != 2 || snap.TotalCount != 2 {
		t.Fatalf("expected 2 available / 2 total, got %d/%d", snap.AvailableCount, snap.TotalCount)
	}
	// All healthy non-active nodes must appear as standby without hidden standbySize truncation.
	if snap.Members[1].Role != RoleStandby {
		t.Fatalf("expected healthy backup role='standby', got %q", snap.Members[1].Role)
	}

	// DialContext fails on sg-1 and automatically tries fallback sg-2
	conn, err := ob.DialContext(ctx, N.NetworkTCP, metadata.ParseSocksaddrHostPort("example.com", 443))
	if err != nil {
		t.Fatalf("expected internal dial failover to sg-2, got err: %v", err)
	}

	// Track interrupt on priority failback via InterruptExistConnections
	var interruptCalled atomic.Int64
	ob.prober.onSwitchFn = func() {
		interruptCalled.Add(1)
		ob.handleSwitchInterrupt()
	}
	ob.prober.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		if tag == "sg-1" {
			return 0, errors.New("probe error")
		}
		return 80, nil
	}
	ob.prober.runProbeBatch(ctx, []string{"sg-1", "sg-2"}, now.Add(time.Second))
	if ob.Now() != "sg-2" {
		t.Fatalf("expected immediate 1-fail switch to sg-2, got %q", ob.Now())
	}

	// sg-1 passes 1 probe -> immediate priority failback AND unified interrupt!
	ob.prober.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		return 40, nil
	}
	beforeCount := interruptCalled.Load()
	ob.prober.runProbeBatch(ctx, []string{"sg-1", "sg-2"}, now.Add(2*time.Second))
	if ob.Now() != "sg-1" {
		t.Fatalf("expected immediate priority failback to sg-1, got %q", ob.Now())
	}
	if interruptCalled.Load() != beforeCount+1 {
		t.Fatalf("expected InterruptExistConnections callback on priority failback")
	}
	// Connection opened earlier under InterruptGroup should now observe closure if external/managed
	_ = conn.Close()

	// Strict pin holds sg-1 regardless of auto scores
	if !ob.PinOutbound("sg-1") {
		t.Fatalf("expected PinOutbound('sg-1') to return true")
	}
	if ob.PinnedOutbound() != "sg-1" {
		t.Fatalf("expected PinnedOutbound() == 'sg-1', got %q", ob.PinnedOutbound())
	}

	// Verify JSON serialization of GroupSnapshot preserves extended telemetry
	ob.passive.RecordSuccess("sg-2", "chat.openai.com", 35*time.Millisecond)
	snap = ob.GroupSnapshot()
	raw, err := json.Marshal(snap)
	if err != nil {
		t.Fatalf("json marshal error: %v", err)
	}
	var decoded map[string]any
	if err := json.Unmarshal(raw, &decoded); err != nil {
		t.Fatalf("json unmarshal error: %v", err)
	}
	if decoded["selectionMode"] != SelectionModePriority || int(decoded["learnedSiteCount"].(float64)) != 1 {
		t.Fatalf("unexpected decoded snapshot telemetry: %v", decoded)
	}

	// Control token :clear_learned clears site memory without pinning
	if !ob.PinOutbound(":clear_learned") {
		t.Fatalf("expected ':clear_learned' control token to succeed")
	}
	if ob.GroupSnapshot().LearnedSiteCount != 0 {
		t.Fatalf("expected LearnedSiteCount == 0 after ':clear_learned'")
	}
}

func TestAutoSelectLearnFromConnectionsDisabledDisablesPassiveTracker(t *testing.T) {
	m1 := newMockMember("sg-1")
	m2 := newMockMember("sg-2")
	mgr := &mockOutboundManager{
		items: map[string]adapter.Outbound{"sg-1": m1, "sg-2": m2},
	}
	ctx := newAutoSelectTestContext(mgr)
	learnFalse := false

	ob, err := NewAutoSelect(ctx, nil, log.NewNOPFactory().Logger(), "strategy-off", AutoSelectOptions{
		Outbounds:            outboundRefs("sg-1", "sg-2"),
		LearnFromConnections: &learnFalse,
	})
	if err != nil {
		t.Fatalf("NewAutoSelect error: %v", err)
	}
	if ob.passive != nil {
		t.Fatalf("expected passive tracker to be nil when learn_from_connections=false")
	}
	snap := ob.GroupSnapshot()
	if snap.LearnEnabled || snap.LearnedSiteCount != 0 {
		t.Fatalf("expected LearnEnabled=false and LearnedSiteCount=0, got %+v", snap)
	}
}

func TestAutoSelectInitialDelaysColdStartSeed(t *testing.T) {
	m1 := newMockMember("dead-node")
	m2 := newMockMember("fast-node")
	m3 := newMockMember("slow-node")
	mgr := &mockOutboundManager{
		items: map[string]adapter.Outbound{
			"dead-node": m1,
			"fast-node": m2,
			"slow-node": m3,
		},
	}
	ctx := newAutoSelectTestContext(mgr)

	ob, err := NewAutoSelect(ctx, nil, log.NewNOPFactory().Logger(), "strategy-seed", AutoSelectOptions{
		Outbounds:     outboundRefs("dead-node", "fast-node", "slow-node"),
		SelectionMode: SelectionModeLatency,
		InitialDelays: map[string]uint16{
			"fast-node": 150,
			"slow-node": 800,
		},
	})
	if err != nil {
		t.Fatalf("NewAutoSelect error: %v", err)
	}

	if active := ob.Now(); active != "fast-node" {
		t.Fatalf("expected Now()='fast-node' on cold start with initial delays, got %q", active)
	}

	snap := ob.GroupSnapshot()
	if snap.ActiveTag != "fast-node" {
		t.Fatalf("expected snap.ActiveTag='fast-node', got %q", snap.ActiveTag)
	}

	candidates := ob.scorer.candidateOrder("", time.Now(), nil)
	if len(candidates) == 0 || candidates[0] != "fast-node" {
		t.Fatalf("expected candidateOrder to lead with fast-node, got %v", candidates)
	}
}

func TestAutoSelectFailoverZeroWaitForwardAndNoPingPong(t *testing.T) {
	m1 := newMockMember("n1")
	m2 := newMockMember("n2")
	m3 := newMockMember("n3")
	mgr := &mockOutboundManager{
		items: map[string]adapter.Outbound{"n1": m1, "n2": m2, "n3": m3},
	}
	ctx := newAutoSelectTestContext(mgr)

	base := time.Unix(1_700_000_000, 0)
	curNow := base
	nowFn := func() time.Time { return curNow }

	ob, err := NewAutoSelect(ctx, nil, log.NewNOPFactory().Logger(), "strategy-failover", AutoSelectOptions{
		Outbounds:     outboundRefs("n1", "n2", "n3"),
		SelectionMode: SelectionModePriority,
		InitialDelays: map[string]uint16{
			"n1": 50,
			"n2": 60,
			"n3": 70,
		},
	})
	if err != nil {
		t.Fatalf("NewAutoSelect error: %v", err)
	}
	ob.nowFn = nowFn
	if ob.passive != nil {
		ob.passive.nowFn = nowFn
	}

	if ob.Now() != "n1" {
		t.Fatalf("expected initial active 'n1', got %q", ob.Now())
	}

	// n1 fails twice -> immediate 0-delay switch to n2
	ob.onDialAttemptFailed("n1", "example.com", curNow)
	ob.onDialAttemptFailed("n1", "example.com", curNow)
	if ob.Now() != "n2" {
		t.Fatalf("expected immediate switch from n1 to n2, got %q", ob.Now())
	}

	// n2 fails immediately after (same timestamp, 0s wait) -> must switch to n3 without global cooldown
	ob.onDialAttemptFailed("n2", "example.com", curNow)
	ob.onDialAttemptFailed("n2", "example.com", curNow)
	if ob.Now() != "n3" {
		t.Fatalf("expected immediate 0-wait switch from n2 to n3, got %q", ob.Now())
	}

	// n3 also fails -> all candidates recently failed, must stay on n3 (no ping-pong back to n1/n2)
	curNow = curNow.Add(1 * time.Second)
	ob.onDialAttemptFailed("n3", "example.com", curNow)
	ob.onDialAttemptFailed("n3", "example.com", curNow)
	if ob.Now() != "n3" {
		t.Fatalf("expected to remain on n3 when all candidates recently failed, got %q", ob.Now())
	}
}

func TestAutoSelectFailureExpiresAfterWindow(t *testing.T) {
	m1 := newMockMember("n1")
	m2 := newMockMember("n2")
	m3 := newMockMember("n3")
	mgr := &mockOutboundManager{
		items: map[string]adapter.Outbound{"n1": m1, "n2": m2, "n3": m3},
	}
	ctx := newAutoSelectTestContext(mgr)

	curNow := time.Unix(1_700_000_000, 0)
	nowFn := func() time.Time { return curNow }

	ob, err := NewAutoSelect(ctx, nil, log.NewNOPFactory().Logger(), "strategy-expire", AutoSelectOptions{
		Outbounds:     outboundRefs("n1", "n2", "n3"),
		SelectionMode: SelectionModePriority,
		InitialDelays: map[string]uint16{"n1": 50, "n2": 60, "n3": 70},
	})
	if err != nil {
		t.Fatalf("NewAutoSelect error: %v", err)
	}
	ob.nowFn = nowFn
	if ob.passive != nil {
		ob.passive.nowFn = nowFn
	}

	ob.onDialAttemptFailed("n1", "a.com", curNow)
	ob.onDialAttemptFailed("n1", "a.com", curNow)
	ob.onDialAttemptFailed("n2", "a.com", curNow)
	ob.onDialAttemptFailed("n2", "a.com", curNow)
	if ob.Now() != "n3" {
		t.Fatalf("expected active 'n3', got %q", ob.Now())
	}

	// Advance past recentFailureWindow so n1/n2 failure markers expire.
	curNow = curNow.Add(recentFailureWindow + time.Second)
	ob.onDialAttemptFailed("n3", "a.com", curNow)
	ob.onDialAttemptFailed("n3", "a.com", curNow)
	if ob.Now() != "n1" {
		t.Fatalf("expected expired n1 to become eligible again on n3 failure, got %q", ob.Now())
	}
}

func TestAutoSelectInstantRecoveryOnProbeOrDialSuccess(t *testing.T) {
	m1 := newMockMember("n1")
	m2 := newMockMember("n2")
	m3 := newMockMember("n3")
	mgr := &mockOutboundManager{
		items: map[string]adapter.Outbound{"n1": m1, "n2": m2, "n3": m3},
	}
	ctx := newAutoSelectTestContext(mgr)

	curNow := time.Unix(1_700_000_000, 0)
	nowFn := func() time.Time { return curNow }

	ob, err := NewAutoSelect(ctx, nil, log.NewNOPFactory().Logger(), "strategy-recover", AutoSelectOptions{
		Outbounds:     outboundRefs("n1", "n2", "n3"),
		SelectionMode: SelectionModePriority,
		InitialDelays: map[string]uint16{"n1": 50, "n2": 60, "n3": 70},
	})
	if err != nil {
		t.Fatalf("NewAutoSelect error: %v", err)
	}
	ob.nowFn = nowFn
	if ob.passive != nil {
		ob.passive.nowFn = nowFn
	}

	// Exhaust all 3 nodes so active ends on n3 and n3 is also failing.
	ob.onDialAttemptFailed("n1", "b.com", curNow)
	ob.onDialAttemptFailed("n1", "b.com", curNow)
	ob.onDialAttemptFailed("n2", "b.com", curNow)
	ob.onDialAttemptFailed("n2", "b.com", curNow)
	ob.onDialAttemptFailed("n3", "b.com", curNow)
	ob.onDialAttemptFailed("n3", "b.com", curNow)
	if ob.Now() != "n3" {
		t.Fatalf("expected active 'n3', got %q", ob.Now())
	}

	// Probe recovery clears n2 immediately so failing n3 switches straight to n2.
	ob.prober.onProbeSuccessFn("n2")
	ob.onDialAttemptFailed("n3", "b.com", curNow)
	ob.onDialAttemptFailed("n3", "b.com", curNow)
	if ob.Now() != "n2" {
		t.Fatalf("expected probe-recovered n2 to be selected, got %q", ob.Now())
	}

	// Now n2 also fails twice while active -> fails stays on n2; dialing n1 succeeds via wrapDialConn and promotes n1 immediately.
	ob.onDialAttemptFailed("n2", "b.com", curNow)
	ob.onDialAttemptFailed("n2", "b.com", curNow)
	c1, c2 := net.Pipe()
	wrapped := ob.wrapDialConn(context.Background(), c1, "n1", "b.com")
	_ = wrapped.Close()
	_ = c2.Close()
	if ob.Now() != "n1" {
		t.Fatalf("expected successful dial on n1 to promote active node immediately while n2 is failing, got %q", ob.Now())
	}
}

func TestAutoSelectCandidateOrderDeprioritizesRecentFailuresAndCapsAllDead(t *testing.T) {
	tags := []string{"n1", "n2", "n3", "n4", "n5", "n6", "n7", "n8", "n9", "n10"}
	items := make(map[string]adapter.Outbound, len(tags))
	delays := make(map[string]uint16, len(tags))
	for i, tag := range tags {
		items[tag] = newMockMember(tag)
		delays[tag] = uint16(50 + i*10)
	}
	mgr := &mockOutboundManager{items: items}
	ctx := newAutoSelectTestContext(mgr)

	curNow := time.Unix(1_700_000_000, 0)
	nowFn := func() time.Time { return curNow }

	ob, err := NewAutoSelect(ctx, nil, log.NewNOPFactory().Logger(), "strategy-order", AutoSelectOptions{
		Outbounds:     outboundRefs(tags...),
		SelectionMode: SelectionModeLatency,
		InitialDelays: delays,
	})
	if err != nil {
		t.Fatalf("NewAutoSelect error: %v", err)
	}
	ob.nowFn = nowFn
	if ob.passive != nil {
		ob.passive.nowFn = nowFn
	}

	threshold := ob.failureThreshold()
	checkFail := func(tag string) bool {
		return ob.isDialRecentlyFailed(tag, curNow, threshold)
	}

	// Single transient failure on example.com must NOT globally demote n1 for other sites
	ob.onDialAttemptFailed("n1", "example.com", curNow)
	cand, allFailed := ob.scorer.candidateOrderWithFailures("other.com", curNow, ob.passive, checkFail)
	if allFailed {
		t.Fatalf("did not expect allFailed after 1 failure on n1")
	}
	if len(cand) == 0 || cand[0] != "n1" {
		t.Fatalf("expected single failure not to demote n1 for other sites, got %v", cand)
	}

	// Two failures on n1..n6 -> untried n7..n10 must come first before any failed node
	ob.onDialAttemptFailed("n1", "example.com", curNow)
	for _, tag := range []string{"n2", "n3", "n4", "n5", "n6"} {
		ob.onDialAttemptFailed(tag, "example.com", curNow)
		ob.onDialAttemptFailed(tag, "example.com", curNow)
	}
	cand, allFailed = ob.scorer.candidateOrderWithFailures("other.com", curNow, ob.passive, checkFail)
	if allFailed {
		t.Fatalf("did not expect allFailed while n7..n10 are healthy")
	}
	expectedTop := []string{"n7", "n8", "n9", "n10"}
	for i, want := range expectedTop {
		if len(cand) <= i || cand[i] != want {
			t.Fatalf("expected top-%d candidate %q, got %v", i, want, cand)
		}
	}

	// Remaining n7..n10 also fail twice -> allRecentlyFailed becomes true
	for _, tag := range expectedTop {
		ob.onDialAttemptFailed(tag, "example.com", curNow)
		ob.onDialAttemptFailed(tag, "example.com", curNow)
	}
	_, allFailed = ob.scorer.candidateOrderWithFailures("other.com", curNow, ob.passive, checkFail)
	if !allFailed {
		t.Fatalf("expected allRecentlyFailed=true once all 10 nodes fail")
	}
}

func TestAutoSelectSwitchSkipsButRetainsUncompetitiveSiteBinding(t *testing.T) {
	m1 := newMockMember("node-a")
	m2 := newMockMember("node-b")
	mgr := &mockOutboundManager{
		items: map[string]adapter.Outbound{"node-a": m1, "node-b": m2},
	}
	ctx := newAutoSelectTestContext(mgr)
	tol := uint16(30)
	learnTrue := true

	ob, err := NewAutoSelect(ctx, nil, log.NewNOPFactory().Logger(), "strategy-sticky", AutoSelectOptions{
		Outbounds:            outboundRefs("node-a", "node-b"),
		Tolerance:            &tol,
		SelectionMode:        SelectionModeLatency,
		LearnFromConnections: &learnTrue,
	})
	if err != nil {
		t.Fatalf("NewAutoSelect error: %v", err)
	}
	now := time.Unix(1_700_000_000, 0)
	ob.nowFn = func() time.Time { return now }
	if ob.passive != nil {
		ob.passive.nowFn = func() time.Time { return now }
	}

	ob.prober.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		if tag == "node-a" {
			return 60, nil
		}
		return 150, nil
	}
	ob.prober.runProbeBatch(ctx, []string{"node-a", "node-b"}, now)
	if ob.Now() != "node-a" {
		t.Fatalf("expected node-a initially active, got %q", ob.Now())
	}

	// Simulate visited website sticking to node-a
	ob.passive.RecordSuccess("node-a", "video.example.com", 40*time.Millisecond)
	if pref := ob.passive.PreferredSiteNode("video.example.com", now); pref != "node-a" {
		t.Fatalf("expected sticky binding to node-a, got %q", pref)
	}

	// Next round: node-a degrades by > tolerance vs node-b -> prober switches active node to node-b
	ob.prober.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		if tag == "node-a" {
			return 220, nil
		}
		return 70, nil
	}
	ob.prober.runProbeBatch(ctx, []string{"node-a", "node-b"}, now.Add(30*time.Second))
	if ob.Now() != "node-b" {
		t.Fatalf("expected switch to node-b, got %q", ob.Now())
	}

	if pref := ob.passive.PreferredSiteNode("video.example.com", now.Add(30*time.Second)); pref != "node-a" {
		t.Fatalf("switch discarded a valid site binding: %q", pref)
	}
	cand := ob.scorer.candidateOrder("video.example.com", now.Add(30*time.Second), ob.passive)
	if len(cand) == 0 || cand[0] != "node-b" {
		t.Fatalf("expected new active node-b first for site after switch, got %v", cand)
	}
}

type idleTrackedMockMember struct {
	*mockMemberOutbound
	closeIdleCalls    atomic.Int64
	ifaceUpdatedCalls atomic.Int64
}

var (
	_ adapter.IdleConnectionKeeper    = (*idleTrackedMockMember)(nil)
	_ adapter.InterfaceUpdateListener = (*idleTrackedMockMember)(nil)
)

func newIdleTrackedMockMember(tag string) *idleTrackedMockMember {
	return &idleTrackedMockMember{
		mockMemberOutbound: newMockMember(tag),
	}
}

func (m *idleTrackedMockMember) SetKeepIdleConnections(_ bool) {}

func (m *idleTrackedMockMember) CloseIdleConnections() {
	m.closeIdleCalls.Add(1)
}

func (m *idleTrackedMockMember) InterfaceUpdated(_ context.Context) {
	m.ifaceUpdatedCalls.Add(1)
}

type stubAutoSelectRouter struct {
	adapter.Router
	resetCalls atomic.Int64
}

func (r *stubAutoSelectRouter) ResetNetwork() {
	r.resetCalls.Add(1)
}

type externalCtxCaptureCM struct {
	adapter.ConnectionManager
	tcpExternal atomic.Bool
	udpExternal atomic.Bool
	gotTCP      chan struct{}
	gotUDP      chan struct{}
}

func (m *externalCtxCaptureCM) NewConnection(ctx context.Context, this N.Dialer, conn net.Conn, metadata adapter.InboundContext, onClose N.CloseHandlerFunc) {
	m.tcpExternal.Store(interrupt.IsExternalConnectionFromContext(ctx))
	_ = conn.Close()
	if onClose != nil {
		onClose(nil)
	}
	select {
	case m.gotTCP <- struct{}{}:
	default:
	}
}

func (m *externalCtxCaptureCM) NewPacketConnection(ctx context.Context, this N.Dialer, conn N.PacketConn, metadata adapter.InboundContext, onClose N.CloseHandlerFunc) {
	m.udpExternal.Store(interrupt.IsExternalConnectionFromContext(ctx))
	_ = conn.Close()
	if onClose != nil {
		onClose(nil)
	}
	select {
	case m.gotUDP <- struct{}{}:
	default:
	}
}

func TestAutoSelectNewConnectionTagsExternalContext(t *testing.T) {
	m1 := newMockMember("n1")
	mgr := &mockOutboundManager{items: map[string]adapter.Outbound{"n1": m1}}
	cm := &externalCtxCaptureCM{
		gotTCP: make(chan struct{}, 1),
		gotUDP: make(chan struct{}, 1),
	}
	ctx := newAutoSelectTestContext(mgr)
	ctx = service.ContextWith[adapter.ConnectionManager](ctx, cm)

	ob, err := NewAutoSelect(ctx, nil, log.NewNOPFactory().Logger(), "auto-ext", AutoSelectOptions{
		Outbounds: outboundRefs("n1"),
	})
	if err != nil {
		t.Fatalf("NewAutoSelect error: %v", err)
	}

	c1, c2 := net.Pipe()
	defer c2.Close()
	ob.NewConnection(context.Background(), c1, adapter.InboundContext{}, nil)
	select {
	case <-cm.gotTCP:
	case <-time.After(time.Second):
		t.Fatalf("timed out waiting for NewConnection")
	}
	if !cm.tcpExternal.Load() {
		t.Fatalf("expected NewConnection to mark context as external")
	}

	pConn, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("ListenPacket error: %v", err)
	}
	ob.NewPacketConnection(context.Background(), bufio.NewPacketConn(pConn), adapter.InboundContext{}, nil)
	select {
	case <-cm.gotUDP:
	case <-time.After(time.Second):
		t.Fatalf("timed out waiting for NewPacketConnection")
	}
	if !cm.udpExternal.Load() {
		t.Fatalf("expected NewPacketConnection to mark context as external")
	}
}

func TestAutoSelectUnansweredWritesFailoverWithoutLearnAndIgnoreLazyDialSuccess(t *testing.T) {
	m1 := newIdleTrackedMockMember("n1")
	m2 := newIdleTrackedMockMember("n2")

	// m1 accepts connections (lazy handshake) but drops after uplink write without any response bytes.
	m1.dialFn = func(ctx context.Context, network string, destination metadata.Socksaddr) (net.Conn, error) {
		client, server := net.Pipe()
		go func() {
			defer server.Close()
			buf := make([]byte, 256)
			_, _ = server.Read(buf)
		}()
		return client, nil
	}
	m2.dialFn = func(ctx context.Context, network string, destination metadata.Socksaddr) (net.Conn, error) {
		client, server := net.Pipe()
		go func() {
			defer server.Close()
			buf := make([]byte, 256)
			_, _ = server.Read(buf)
			_, _ = server.Write([]byte("OK"))
		}()
		return client, nil
	}

	mgr := &mockOutboundManager{
		items: map[string]adapter.Outbound{"n1": m1, "n2": m2},
	}
	ctx := newAutoSelectTestContext(mgr)
	router := &stubAutoSelectRouter{}
	learnFalse := false

	ob, err := NewAutoSelect(ctx, router, log.NewNOPFactory().Logger(), "auto-noresp", AutoSelectOptions{
		Outbounds:                 outboundRefs("n1", "n2"),
		SelectionMode:             SelectionModePriority,
		LearnFromConnections:      &learnFalse,
		InterruptExistConnections: false,
	})
	if err != nil {
		t.Fatalf("NewAutoSelect error: %v", err)
	}
	now := time.Unix(1_700_000_000, 0)
	ob.nowFn = func() time.Time { return now }
	ob.prober.nowFn = func() time.Time { return now }

	ob.scorer.recordSample("n1", 40, nil, now)
	ob.scorer.recordSample("n2", 90, nil, now)
	ob.scorer.evaluate(now, ob.passive)
	if ob.Now() != "n1" {
		t.Fatalf("expected initial active node n1, got %q", ob.Now())
	}

	var urgentProbeCalls atomic.Int64
	probeDone := make(chan struct{}, 2)
	ob.prober.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		if tag == "n1" {
			urgentProbeCalls.Add(1)
			select {
			case probeDone <- struct{}{}:
			default:
			}
			return 0, errors.New("n1 still stalled")
		}
		return 85, nil
	}
	ob.started.Store(true)
	ob.prober.mu.Lock()
	ob.prober.started = true
	ob.prober.ctx = context.Background()
	ob.prober.mu.Unlock()

	// Open an idle external connection tracked by interruptGroup while InterruptExistConnections=false.
	extCtx := interrupt.ContextWithIsExternalConnection(context.Background(), true)
	trackedPipe1, trackedPipe2 := net.Pipe()
	defer trackedPipe2.Close()
	trackedConn := ob.interruptGroup.NewConn(trackedPipe1, interrupt.IsExternalConnectionFromContext(extCtx))

	// Trigger 2 unanswered writes on n1 -> triggers verifyActiveHealth -> confirms n1 dead -> fails over to n2!
	dest := metadata.ParseSocksaddrHostPort("example.com", 443)
	for i := 0; i < 2; i++ {
		c, dialErr := ob.DialContext(extCtx, N.NetworkTCP, dest)
		if dialErr != nil {
			t.Fatalf("dial %d unexpected error: %v", i, dialErr)
		}
		_, _ = c.Write([]byte("ping"))
		buf := make([]byte, 32)
		_, _ = c.Read(buf) // EOF with 0 response bytes -> onPassiveFailure
		_ = c.Close()
	}

	select {
	case <-probeDone:
	case <-time.After(2 * time.Second):
		t.Fatalf("timed out waiting for active health verification probe on passive failure")
	}
	ob.prober.probeMu.Lock()
	ob.prober.probeMu.Unlock()
	if urgentProbeCalls.Load() != 1 {
		t.Fatalf("expected 1 health verification probe call, got %d", urgentProbeCalls.Load())
	}

	if ob.Now() != "n2" {
		t.Fatalf("expected failover to n2 after confirmed passive + probe failure, got %q", ob.Now())
	}
	if m1.closeIdleCalls.Load() < 1 || m1.ifaceUpdatedCalls.Load() != 0 {
		t.Fatalf("expected only idle connections on n1 flushed, idle=%d iface=%d", m1.closeIdleCalls.Load(), m1.ifaceUpdatedCalls.Load())
	}
	if router.resetCalls.Load() < 1 {
		t.Fatalf("expected router.ResetNetwork() called on switch, got %d", router.resetCalls.Load())
	}

	defer trackedConn.Close()
	deadline := time.Now().Add(time.Second)
	if err := trackedConn.SetDeadline(deadline); err != nil {
		t.Fatal(err)
	}
	_ = trackedPipe2.SetDeadline(deadline)
	go func() { _, _ = trackedPipe2.Write([]byte("X")) }()
	oneByte := make([]byte, 1)
	if _, err := trackedConn.Read(oneByte); err != nil || oneByte[0] != 'X' {
		t.Fatalf("healthy stream lost on failover with interruption disabled: %v", err)
	}

	// Simulate another lazy DialContext success on n1 without response bytes: must NOT promote n1 back!
	ob.promoteOnDialSuccess("n1")
	if ob.Now() != "n2" {
		t.Fatalf("expected lazy DialContext success not to restore n1 while noRespFails active, got %q", ob.Now())
	}

	// Record a second failure on n1 within 10m window to activate flap protection, then verify 1 clean probe
	// holds backup n2 until cooldown expires + 2 clean probes pass.
	ob.prober.runProbeBatch(context.Background(), []string{"n1", "n2"}, now.Add(5*time.Second))
	ob.prober.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		if tag == "n1" {
			return 35, nil
		}
		return 90, nil
	}
	ob.prober.runProbeBatch(context.Background(), []string{"n1", "n2"}, now.Add(20*time.Second))
	if ob.isNoRespRecentlyFailed("n1", now.Add(20*time.Second), 2) {
		t.Fatalf("expected noRespFails cleared after probe success")
	}
	if ob.Now() != "n2" {
		t.Fatalf("expected flap protection to hold backup n2 after only 1 recovery pass within cooldown, got %q", ob.Now())
	}

	// Second clean probe after 60s cooldown completes failback to n1.
	ob.prober.runProbeBatch(context.Background(), []string{"n1", "n2"}, now.Add(70*time.Second))
	if ob.Now() != "n1" {
		t.Fatalf("expected priority failback to n1 after 2 clean probes past cooldown, got %q", ob.Now())
	}
}

func TestAutoSelectFirstByteStallWatchdogDetectsBlackholeAndPreservesHealthySlowSite(t *testing.T) {
	m1 := newIdleTrackedMockMember("n1")
	m2 := newIdleTrackedMockMember("n2")

	var srvMu sync.Mutex
	var holdServers []net.Conn
	defer func() {
		srvMu.Lock()
		defer srvMu.Unlock()
		for _, c := range holdServers {
			_ = c.Close()
		}
	}()
	// Server accepts uplink write and silently hangs without responding or closing (pure blackhole or very slow origin).
	m1.dialFn = func(ctx context.Context, network string, destination metadata.Socksaddr) (net.Conn, error) {
		client, server := net.Pipe()
		srvMu.Lock()
		holdServers = append(holdServers, server)
		srvMu.Unlock()
		go func() {
			buf := make([]byte, 256)
			_, _ = server.Read(buf)
		}()
		return client, nil
	}

	mgr := &mockOutboundManager{
		items: map[string]adapter.Outbound{"n1": m1, "n2": m2},
	}
	ctx := newAutoSelectTestContext(mgr)
	router := &stubAutoSelectRouter{}
	interruptFalse := false

	ob, err := NewAutoSelect(ctx, router, log.NewNOPFactory().Logger(), "auto-stall", AutoSelectOptions{
		Outbounds:                 outboundRefs("n1", "n2"),
		SelectionMode:             SelectionModeLatency,
		InterruptExistConnections: interruptFalse,
	})
	if err != nil {
		t.Fatalf("NewAutoSelect error: %v", err)
	}
	defer ob.Close()

	var nowMu sync.Mutex
	now := time.Unix(1_700_000_000, 0)
	getNow := func() time.Time {
		nowMu.Lock()
		defer nowMu.Unlock()
		return now
	}
	ob.nowFn = getNow
	ob.prober.nowFn = getNow
	ob.stallTimeout = 50 * time.Millisecond

	ob.scorer.recordSample("n1", 40, nil, getNow())
	ob.scorer.recordSample("n2", 80, nil, getNow())
	ob.scorer.evaluate(getNow(), ob.passive)

	var probeShouldFail atomic.Bool
	probeDone := make(chan struct{}, 5)
	ob.prober.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		if tag == "n1" {
			defer func() {
				select {
				case probeDone <- struct{}{}:
				default:
				}
			}()
			if probeShouldFail.Load() {
				return 0, errors.New("n1 blackhole")
			}
			return 45, nil
		}
		return 80, nil
	}
	ob.started.Store(true)
	ob.prober.mu.Lock()
	ob.prober.started = true
	ob.prober.ctx = context.Background()
	ob.prober.mu.Unlock()

	extCtx := interrupt.ContextWithIsExternalConnection(context.Background(), true)
	dest := metadata.ParseSocksaddrHostPort("slow.example.com", 443)

	// 1. Slow origin while n1 itself passes probe -> stall watchdog probes n1, confirms healthy, keeps n1 and connection alive.
	slowConn, err := ob.DialContext(extCtx, N.NetworkTCP, dest)
	if err != nil {
		t.Fatalf("dial slowConn unexpected error: %v", err)
	}
	_, _ = slowConn.Write([]byte("GET /slow HTTP/1.1\r\n\r\n"))

	select {
	case <-probeDone:
	case <-time.After(2 * time.Second):
		t.Fatalf("timed out waiting for stall watchdog probe on hung connection")
	}
	ob.prober.probeMu.Lock()
	ob.prober.probeMu.Unlock()
	if ob.Now() != "n1" {
		t.Fatalf("expected healthy n1 to stay active when target site is slow, got %q", ob.Now())
	}
	srvMu.Lock()
	srv0 := holdServers[0]
	srvMu.Unlock()
	go func() {
		_, _ = srv0.Write([]byte("SLOW-OK"))
	}()
	slowResp := make([]byte, 16)
	if n, rErr := slowConn.Read(slowResp); rErr != nil || n == 0 {
		t.Fatalf("expected slow response to arrive cleanly, got n=%d err=%v", n, rErr)
	}
	_ = slowConn.Close()

	// 2. Real blackhole on n1 -> stall watchdog triggers urgent probe -> probe fails -> failover to n2 + interrupts hung conn.
	nowMu.Lock()
	now = now.Add(15 * time.Second)
	nowMu.Unlock()
	probeShouldFail.Store(true)

	trackedPipe1, trackedPipe2 := net.Pipe()
	defer trackedPipe2.Close()
	trackedConn := ob.interruptGroup.NewConn(trackedPipe1, true)

	hungDest := metadata.ParseSocksaddrHostPort("blackhole.example", 443)
	hungConn, err := ob.DialContext(extCtx, N.NetworkTCP, hungDest)
	if err != nil {
		t.Fatalf("dial hungConn unexpected error: %v", err)
	}
	_, _ = hungConn.Write([]byte("GET /blackhole HTTP/1.1\r\n\r\n"))

	select {
	case <-probeDone:
	case <-time.After(2 * time.Second):
		t.Fatalf("timed out waiting for blackhole stall watchdog probe")
	}
	ob.prober.probeMu.Lock()
	ob.prober.probeMu.Unlock()

	if ob.Now() != "n2" {
		t.Fatalf("expected stall watchdog failover to n2 on blackhole probe failure, got %q", ob.Now())
	}
	if m1.closeIdleCalls.Load() < 1 || router.resetCalls.Load() < 1 {
		t.Fatalf("expected n1 pool flush and router reset on blackhole failover, idle=%d resets=%d", m1.closeIdleCalls.Load(), router.resetCalls.Load())
	}
	_ = trackedConn.SetReadDeadline(time.Now().Add(200 * time.Millisecond))
	one := make([]byte, 1)
	if _, readErr := trackedConn.Read(one); readErr == nil {
		t.Fatalf("expected hung tracked connection interrupted on blackhole failover")
	}
	_ = hungConn.Close()
}

func TestAutoSelectColdStartRaceDoesNotMarkLazyDialVerifiedUntilResponse(t *testing.T) {
	slow := newMockMember("slow-1")
	lazy := newMockMember("lazy-2")

	slow.dialFn = func(ctx context.Context, network string, destination metadata.Socksaddr) (net.Conn, error) {
		select {
		case <-ctx.Done():
			return nil, ctx.Err()
		case <-time.After(1500 * time.Millisecond):
			return nil, errors.New("slow timeout")
		}
	}
	lazy.dialFn = func(ctx context.Context, network string, destination metadata.Socksaddr) (net.Conn, error) {
		client, server := net.Pipe()
		go func() {
			defer server.Close()
			buf := make([]byte, 128)
			_, _ = server.Read(buf)
			_, _ = server.Write([]byte("HTTP/1.1 200 OK\r\n\r\n"))
		}()
		return client, nil
	}

	mgr := &mockOutboundManager{
		items: map[string]adapter.Outbound{"slow-1": slow, "lazy-2": lazy},
	}
	ctx := newAutoSelectTestContext(mgr)
	ob, err := NewAutoSelect(ctx, nil, log.NewNOPFactory().Logger(), "auto-cold", AutoSelectOptions{
		Outbounds:     outboundRefs("slow-1", "lazy-2"),
		SelectionMode: SelectionModeLatency,
	})
	if err != nil {
		t.Fatalf("NewAutoSelect error: %v", err)
	}
	defer ob.Close()

	conn, err := ob.DialContext(context.Background(), N.NetworkTCP, metadata.ParseSocksaddrHostPort("example.com", 443))
	if err != nil {
		t.Fatalf("cold-start race failed: %v", err)
	}
	// Lazy dial handshake alone must NOT mark lazy-2 verified healthy or record a fake dial latency.
	if ob.scorer.hasAnyVerifiedHealthy() {
		t.Fatalf("expected lazy-handshake dial not to mark node verified before server response bytes")
	}
	if _, _, delay := ob.scorer.sampleCounts("lazy-2"); delay != 0 {
		t.Fatalf("expected zero delay recorded before server response, got %d", delay)
	}

	_, _ = conn.Write([]byte("GET / HTTP/1.1\r\n\r\n"))
	resp := make([]byte, 32)
	n, err := conn.Read(resp)
	if err != nil || n == 0 {
		t.Fatalf("expected server response bytes, got n=%d err=%v", n, err)
	}
	_ = conn.Close()

	if !ob.scorer.hasAnyVerifiedHealthy() {
		t.Fatalf("expected lazy-2 verified healthy once real response bytes arrived")
	}
	if ob.scorer.hasMemberDelay("lazy-2") {
		t.Fatalf("a real response must not create a synthetic URLTest delay")
	}
}

func TestAutoSelectLiveTrafficProtectsCancelledSocketsUdpAndLongUpload(t *testing.T) {
	m1 := newIdleTrackedMockMember("n1")
	m2 := newIdleTrackedMockMember("n2")

	var serverHold []net.Conn
	var srvMu sync.Mutex
	defer func() {
		srvMu.Lock()
		defer srvMu.Unlock()
		for _, c := range serverHold {
			_ = c.Close()
		}
	}()

	m1.dialFn = func(ctx context.Context, network string, destination metadata.Socksaddr) (net.Conn, error) {
		client, server := net.Pipe()
		srvMu.Lock()
		serverHold = append(serverHold, server)
		srvMu.Unlock()
		if destination.Fqdn == "cancelled.example" {
			go func() {
				buf := make([]byte, 128)
				_, _ = server.Read(buf)
				_ = server.Close()
			}()
		} else {
			go func() {
				buf := make([]byte, 4096)
				for {
					n, err := server.Read(buf)
					if n > 0 && destination.Fqdn == "download.example" {
						_, _ = server.Write([]byte("DATA-CHUNK"))
					} else if n > 0 && destination.Fqdn == "upload.example" {
						for i := 0; i < n; i++ {
							if buf[i] == '!' {
								_, _ = server.Write([]byte("UPLOAD-OK"))
								break
							}
						}
					}
					if err != nil {
						return
					}
				}
			}()
		}
		return client, nil
	}

	mgr := &mockOutboundManager{items: map[string]adapter.Outbound{"n1": m1, "n2": m2}}
	ctx := newAutoSelectTestContext(mgr)
	tol := uint16(15)
	learnFalse := false
	ob, err := NewAutoSelect(ctx, &stubAutoSelectRouter{}, log.NewNOPFactory().Logger(), "auto-live", AutoSelectOptions{
		Outbounds:                 outboundRefs("n1", "n2"),
		SelectionMode:             SelectionModeLatency,
		Tolerance:                 &tol,
		InterruptExistConnections: true,
		LearnFromConnections:      &learnFalse,
	})
	if err != nil {
		t.Fatalf("NewAutoSelect error: %v", err)
	}
	defer ob.Close()

	var nowMu sync.Mutex
	cur := time.Unix(1_700_000_000, 0)
	getNow := func() time.Time {
		nowMu.Lock()
		defer nowMu.Unlock()
		return cur
	}
	ob.nowFn = getNow
	ob.prober.nowFn = getNow
	ob.stallTimeout = 60 * time.Millisecond
	ob.scorer.recordSample("n1", 80, nil, getNow())
	ob.scorer.recordSample("n2", 20, nil, getNow()) // n2 appears 60ms faster than n1 (>15ms tolerance)
	ob.scorer.evaluate(getNow(), ob.passive)
	// Force active n1 and verify health check + live stream never switches prematurely.
	ob.scorer.mu.Lock()
	ob.scorer.activeTag = "n1"
	ob.scorer.mu.Unlock()

	var probeCalls atomic.Int64
	ob.prober.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		probeCalls.Add(1)
		if tag == "n2" {
			return 20, nil
		}
		return 80, nil
	}
	ob.started.Store(true)
	ob.prober.mu.Lock()
	ob.prober.started = true
	ob.prober.ctx = context.Background()
	ob.prober.mu.Unlock()

	extCtx := interrupt.ContextWithIsExternalConnection(context.Background(), true)

	// 1. Open an active stream on n1 so confirmed bidirectional traffic exists.
	liveConn, err := ob.DialContext(extCtx, N.NetworkTCP, metadata.ParseSocksaddrHostPort("download.example", 443))
	if err != nil {
		t.Fatalf("dial liveConn error: %v", err)
	}
	_, _ = liveConn.Write([]byte("GET /stream"))
	buf := make([]byte, 32)
	if n, rErr := liveConn.Read(buf); rErr != nil || n == 0 {
		t.Fatalf("expected live response bytes, got n=%d err=%v", n, rErr)
	}

	// 2. Two cancelled TCP sockets on n1 while live data is flowing -> exempt, NO switch, NO probe!
	for i := 0; i < 2; i++ {
		c, cErr := ob.DialContext(extCtx, N.NetworkTCP, metadata.ParseSocksaddrHostPort("cancelled.example", 443))
		if cErr != nil {
			t.Fatalf("dial cancelled socket %d error: %v", i, cErr)
		}
		_, _ = c.Write([]byte("CANCEL"))
		_, _ = c.Read(make([]byte, 16))
		_ = c.Close()
	}
	if ob.Now() != "n1" || probeCalls.Load() != 0 {
		t.Fatalf("expected live data to prevent cancelled-socket failover & probe, active=%q probes=%d", ob.Now(), probeCalls.Load())
	}

	// 3. Long continuous TCP upload before server reply resets stall timer -> NO stall probe!
	uploadConn, err := ob.DialContext(extCtx, N.NetworkTCP, metadata.ParseSocksaddrHostPort("upload.example", 443))
	if err != nil {
		t.Fatalf("dial uploadConn error: %v", err)
	}
	for step := 0; step < 5; step++ {
		nowMu.Lock()
		cur = cur.Add(20 * time.Millisecond)
		nowMu.Unlock()
		_, _ = uploadConn.Write([]byte("UPLOAD-CHUNK"))
		time.Sleep(25 * time.Millisecond)
	}
	if probeCalls.Load() != 0 || ob.Now() != "n1" {
		t.Fatalf("expected continuous upload progress to prevent stall probe, active=%q probes=%d", ob.Now(), probeCalls.Load())
	}
	_, _ = uploadConn.Write([]byte("!"))
	ack := make([]byte, 32)
	if n, rErr := uploadConn.Read(ack); rErr != nil || n == 0 {
		t.Fatalf("expected final upload ACK, got n=%d err=%v", n, rErr)
	}
	_ = uploadConn.Close()
	_ = liveConn.Close()

	// 4. Advance past 6s live-data exemption with healthy n1 and trigger 2 cancelled TCP sockets:
	// verifyActiveHealth probes ONLY n1, passes, keeps n1 active even though n2 is 60ms faster!
	nowMu.Lock()
	cur = cur.Add(10 * time.Second)
	nowMu.Unlock()
	for i := 0; i < 2; i++ {
		c, _ := ob.DialContext(extCtx, N.NetworkTCP, metadata.ParseSocksaddrHostPort("cancelled.example", 443))
		_, _ = c.Write([]byte("CANCEL"))
		_, _ = c.Read(make([]byte, 16))
		_ = c.Close()
	}
	deadline := time.Now().Add(2 * time.Second)
	for time.Now().Before(deadline) && probeCalls.Load() == 0 {
		time.Sleep(10 * time.Millisecond)
	}
	ob.prober.probeMu.Lock()
	ob.prober.probeMu.Unlock()
	if ob.Now() != "n1" {
		t.Fatalf("expected healthy n1 to remain active after health verification despite faster n2, got %q", ob.Now())
	}
	if probeCalls.Load() != 1 {
		t.Fatalf("expected health-only check to probe only active node n1 (1 call), got %d", probeCalls.Load())
	}
}

func TestAutoSelectScheduledProbeDefersSwitchDuringBulkTransferButFailsOverIfDead(t *testing.T) {
	m1 := newIdleTrackedMockMember("n1")
	m2 := newIdleTrackedMockMember("n2")
	mgr := &mockOutboundManager{items: map[string]adapter.Outbound{"n1": m1, "n2": m2}}
	ctx := newAutoSelectTestContext(mgr)

	tol := uint16(15)
	ob, err := NewAutoSelect(ctx, &stubAutoSelectRouter{}, log.NewNOPFactory().Logger(), "auto-bulk", AutoSelectOptions{
		Outbounds:                 outboundRefs("n1", "n2"),
		SelectionMode:             SelectionModeLatency,
		Tolerance:                 &tol,
		InterruptExistConnections: true,
	})
	if err != nil {
		t.Fatalf("NewAutoSelect error: %v", err)
	}
	defer ob.Close()

	var nowMu sync.Mutex
	cur := time.Unix(1_700_000_000, 0)
	getNow := func() time.Time {
		nowMu.Lock()
		defer nowMu.Unlock()
		return cur
	}
	ob.nowFn = getNow
	ob.prober.nowFn = getNow

	ob.scorer.recordSample("n1", 40, nil, cur)
	ob.scorer.recordSample("n2", 60, nil, cur)
	ob.scorer.evaluate(cur, ob.passive)

	var n1Dead atomic.Bool
	ob.prober.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		if tag == "n1" {
			if n1Dead.Load() {
				return 0, errors.New("n1 dead")
			}
			// Congested n1 delay temporarily exceeds n2 by 140ms (>15ms tolerance)
			return 180, nil
		}
		return 40, nil
	}

	// Simulate active >= 64 KiB transfer on n1 in the current 4s window.
	ob.recordTrafficActivity("n1", cur, bulkTransferMinBytes+1024)
	if !ob.isBulkTransferActive("n1", cur) {
		t.Fatalf("expected isBulkTransferActive == true after >=64 KiB traffic")
	}

	// 1. Scheduled probe during active bulk transfer must defer latency switch to avoid killing download/upload.
	ob.prober.runProbeBatchWithOpts(context.Background(), []string{"n1", "n2"}, cur, probeBatchOptions{
		confirmActiveBlip:       true,
		deferOptimizationIfBusy: true,
	})
	if ob.Now() != "n1" {
		t.Fatalf("expected scheduled probe to defer latency switch during bulk transfer, got %q", ob.Now())
	}

	// 2. Once transfer finishes (>4s idle), next scheduled probe applies tolerance and switches to faster n2.
	nowMu.Lock()
	cur = cur.Add(6 * time.Second)
	nowMu.Unlock()
	if ob.isBulkTransferActive("n1", getNow()) {
		t.Fatalf("expected isBulkTransferActive == false after transfer idle window")
	}
	ob.prober.runProbeBatchWithOpts(context.Background(), []string{"n1", "n2"}, getNow(), probeBatchOptions{
		confirmActiveBlip:       true,
		deferOptimizationIfBusy: true,
	})
	if ob.Now() != "n2" {
		t.Fatalf("expected scheduled probe to switch to faster n2 once idle, got %q", ob.Now())
	}

	// 3. Even if n2 is in active bulk transfer, if n2 actually FAILS probe (dead), it MUST fail over immediately!
	ob.recordTrafficActivity("n2", getNow(), bulkTransferMinBytes+1024)
	ob.prober.probeFn = func(ctx context.Context, tag string) (uint16, error) {
		if tag == "n2" {
			return 0, errors.New("n2 dead")
		}
		return 50, nil
	}
	ob.prober.runProbeBatchWithOpts(context.Background(), []string{"n1", "n2"}, getNow(), probeBatchOptions{
		confirmActiveBlip:       true,
		deferOptimizationIfBusy: true,
	})
	if ob.Now() != "n1" {
		t.Fatalf("expected dead active node to fail over immediately even during bulk transfer, got %q", ob.Now())
	}
}

func TestSiteMemorySwitchesAreIndependent(t *testing.T) {
	for _, learn := range []bool{false, true} {
		for _, remember := range []bool{false, true} {
			mgr := &mockOutboundManager{items: map[string]adapter.Outbound{"m": newMockMember("m")}}
			ob, err := NewAutoSelect(newAutoSelectTestContext(mgr), nil, log.NewNOPFactory().Logger(), "independent", AutoSelectOptions{
				Outbounds: outboundRefs("m"), LearnFromConnections: &learn, SiteMemory: &remember, SiteMemoryMinutes: 5,
			})
			if err != nil {
				t.Fatal(err)
			}
			if ob.passive == nil {
				if learn || remember {
					t.Fatal("missing tracker")
				}
				continue
			}
			now := time.Now()
			ob.passive.nowFn = func() time.Time { return now }
			ob.passive.RecordSuccess("m", "example.org", time.Second)
			ob.passive.RecordFailure("m", "example.net")
			if (ob.passive.PreferredSiteNode("example.org", now) == "m") != remember || ob.passive.ShouldAvoidSite("m", "example.net", now) != remember {
				t.Fatal("site switch ignored")
			}
			_, success, fail := ob.passive.NodeStats("m", now)
			if (success == 1 && fail == 1) != learn {
				t.Fatal("learning switch ignored")
			}
			if ob.passive.LearnedSiteCount(now.Add(5*time.Minute)) != 0 {
				t.Fatal("site retention exceeded")
			}
		}
	}
}

func TestSwitchInterruptionOptIn(t *testing.T) {
	mgr := &mockOutboundManager{items: map[string]adapter.Outbound{"m": newMockMember("m")}}
	ob, err := NewAutoSelect(newAutoSelectTestContext(mgr), nil, log.NewNOPFactory().Logger(), "interrupt", AutoSelectOptions{
		Outbounds: outboundRefs("m"), InterruptExistConnections: true,
	})
	if err != nil {
		t.Fatal(err)
	}
	client, server := net.Pipe()
	defer server.Close()
	tracked := ob.interruptGroup.NewConn(client, true)
	defer tracked.Close()
	_ = server.SetReadDeadline(time.Now().Add(time.Second))
	ob.onActiveNodeSwitched()
	if _, err := server.Read(make([]byte, 1)); !errors.Is(err, io.EOF) {
		t.Fatalf("expected interrupt to close stream, got %v", err)
	}
}
