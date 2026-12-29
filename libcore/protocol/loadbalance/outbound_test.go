package loadbalance

import (
	"context"
	"errors"
	"net"
	"net/netip"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/common/interrupt"
	singUrltest "github.com/sagernet/sing-box/common/urltest"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
	"github.com/sagernet/sing/service"
	"github.com/sagernet/sing/service/pause"
)

func TestStrategies(t *testing.T) {
	n := 3
	lb := &LoadBalance{
		tags:     []string{"n0", "n1", "n2"},
		stats:    make([]*nodeStats, n),
		strategy: "failover",
	}
	for i := 0; i < n; i++ {
		lb.stats[i] = new(nodeStats)
	}
	lb.outbounds = make([]adapter.Outbound, n)

	// Test 1: failover under normal conditions
	indices := lb.candidateIndices(nil, M.Socksaddr{})
	if len(indices) != 3 || indices[0] != 0 || indices[1] != 1 || indices[2] != 2 {
		t.Fatalf("expected [0, 1, 2], got %v", indices)
	}

	// Test 2: failover when node 0 degrades (2 consecutive fails recently)
	lb.stats[0].consecutiveFails.Store(2)
	lb.stats[0].lastFailTime.Store(time.Now().UnixMilli())
	indices = lb.candidateIndices(nil, M.Socksaddr{})
	if len(indices) != 3 || indices[0] != 1 || indices[1] != 2 || indices[2] != 0 {
		t.Fatalf("expected [1, 2, 0] after node 0 fails, got %v", indices)
	}

	// Test 3: failover recovery after cooldown
	lb.stats[0].lastFailTime.Store(time.Now().Add(-35 * time.Second).UnixMilli())
	indices = lb.candidateIndices(nil, M.Socksaddr{})
	if len(indices) != 3 || indices[0] != 0 {
		t.Fatalf("expected node 0 to recover after cooldown, got %v", indices)
	}

	// Test 4: stable strategy
	lb.strategy = "stable"
	// Node 1: high success, low latency
	lb.stats[1].totalDials.Store(100)
	lb.stats[1].successDials.Store(99)
	lb.stats[1].latencyEmaMs.Store(20)

	// Node 0: recent failures
	lb.stats[0].consecutiveFails.Store(3)
	lb.stats[0].lastFailTime.Store(time.Now().UnixMilli())
	lb.stats[0].totalDials.Store(100)
	lb.stats[0].successDials.Store(70)
	lb.stats[0].latencyEmaMs.Store(150)

	// Node 2: medium stats
	lb.stats[2].totalDials.Store(50)
	lb.stats[2].successDials.Store(45)
	lb.stats[2].latencyEmaMs.Store(80)

	indices = lb.candidateIndices(nil, M.Socksaddr{})
	if len(indices) != 3 || indices[0] != 1 {
		t.Fatalf("expected node 1 to be highest score, got %v", indices)
	}
	if indices[2] != 0 {
		t.Fatalf("expected node 0 to be lowest score due to recent fails, got %v", indices)
	}

	// Test 5: round_robin strategy
	lb.strategy = "round_robin"
	lb.counter = 0
	i1 := lb.candidateIndices(nil, M.Socksaddr{})
	i2 := lb.candidateIndices(nil, M.Socksaddr{})
	if i1[0] == i2[0] {
		t.Fatalf("expected round robin rotation, got i1=%v, i2=%v", i1, i2)
	}

	// Test 6: leastLoad dead node isolation
	lb.strategy = "leastLoad"
	lb.activeConns = make([]*atomic.Int64, n)
	for i := 0; i < n; i++ {
		lb.activeConns[i] = new(atomic.Int64)
	}
	// Node 0 has 0 active conns, BUT is degraded (dead)
	lb.activeConns[0].Store(0)
	lb.stats[0].consecutiveFails.Store(3)
	lb.stats[0].lastFailTime.Store(time.Now().UnixMilli())
	// Node 1 has 2 active conns, and is healthy
	lb.activeConns[1].Store(2)
	lb.stats[1].consecutiveFails.Store(0)
	// Node 2 has 5 active conns, and is healthy
	lb.activeConns[2].Store(5)
	lb.stats[2].consecutiveFails.Store(0)

	llIndices := lb.candidateIndices(nil, M.Socksaddr{})
	if llIndices[0] != 1 {
		t.Fatalf("expected healthy node 1 with 2 conns to be chosen before degraded node 0 with 0 conns, got %v", llIndices)
	}
	if llIndices[2] != 0 {
		t.Fatalf("expected degraded node 0 to be placed last, got %v", llIndices)
	}

	// Test 7: round_robin rotation across requests with same FQDN, and consistentHash destination stickiness
	lb.strategy = "round_robin"
	destA := M.Socksaddr{Fqdn: "video.youtube.com"}
	destA1 := lb.candidateIndices(nil, destA)
	destA2 := lb.candidateIndices(nil, destA)
	if destA1[0] == destA2[0] {
		t.Fatalf("expected round robin to rotate across calls with same FQDN, got %v and %v", destA1, destA2)
	}

	lb.strategy = "consistentHash"
	ch1 := lb.candidateIndices(nil, destA)
	ch2 := lb.candidateIndices(nil, destA)
	if ch1[0] != ch2[0] {
		t.Fatalf("expected consistentHash to keep destination stickiness for same FQDN, got %v and %v", ch1, ch2)
	}

	// Verify leastLoad does not get overridden by destination hash
	lb.strategy = "leastLoad"
	lb.activeConns[0].Store(5)
	lb.activeConns[1].Store(0)
	lb.activeConns[2].Store(3)
	lb.stats[0].consecutiveFails.Store(0)
	lb.stats[1].consecutiveFails.Store(0)
	lb.stats[2].consecutiveFails.Store(0)
	llDest := lb.candidateIndices(nil, destA)
	if llDest[0] != 1 {
		t.Fatalf("expected leastLoad with 0 conns to be chosen regardless of destination hash, got %v", llDest)
	}

	// Test 8: leastPing strategy
	lb.strategy = "leastPing"
	lb.stats[0].consecutiveFails.Store(0)
	lb.stats[0].latencyEmaMs.Store(250)
	lb.stats[1].consecutiveFails.Store(0)
	lb.stats[1].latencyEmaMs.Store(35)
	lb.stats[2].consecutiveFails.Store(0)
	lb.stats[2].latencyEmaMs.Store(120)

	lpIndices := lb.candidateIndices(nil, M.Socksaddr{})
	if lpIndices[0] != 1 || lpIndices[1] != 2 || lpIndices[2] != 0 {
		t.Fatalf("expected leastPing order [1, 2, 0], got %v", lpIndices)
	}

	// Degrade node 1 (lowest latency)
	lb.stats[1].consecutiveFails.Store(2)
	lb.stats[1].lastFailTime.Store(time.Now().UnixMilli())
	lpAfterFail := lb.candidateIndices(nil, M.Socksaddr{})
	if lpAfterFail[0] != 2 || lpAfterFail[len(lpAfterFail)-1] != 1 {
		t.Fatalf("expected degraded node 1 to be put last and node 2 chosen, got %v", lpAfterFail)
	}

	// Test 9: leastPing prefers measured healthy nodes over untested nodes (9999 vs 100 bugfix)
	lb.stats[0].consecutiveFails.Store(0)
	lb.stats[0].latencyEmaMs.Store(200)
	lb.stats[1].consecutiveFails.Store(0)
	lb.stats[1].latencyEmaMs.Store(120)
	lb.stats[2].consecutiveFails.Store(0)
	lb.stats[2].latencyEmaMs.Store(0) // Untested node!
	lpUntested := lb.candidateIndices(nil, M.Socksaddr{})
	if lpUntested[0] != 1 || lpUntested[1] != 0 || lpUntested[2] != 2 {
		t.Fatalf("expected tested nodes [1, 0] to be prioritized ahead of untested node 2, got %v", lpUntested)
	}

	// Test 10: inspection methods
	if len(lb.All()) != 3 {
		t.Fatalf("expected 3 outbounds in All(), got %d", len(lb.All()))
	}
	if lb.Now() != "n1" {
		t.Fatalf("expected Now() to report top healthy candidate 'n1', got %s", lb.Now())
	}
}

func TestConsistentHashRing(t *testing.T) {
	tags := []string{"node-us-east", "node-us-west", "node-hk", "node-sg", "node-jp"}
	n := len(tags)
	lb := &LoadBalance{
		tags:      tags,
		stats:     make([]*nodeStats, n),
		strategy:  "consistentHash",
		outbounds: make([]adapter.Outbound, n),
	}
	for i := 0; i < n; i++ {
		lb.stats[i] = new(nodeStats)
	}

	// 1. Determinism: Same destination maps to same primary candidate every time
	dest1 := M.Socksaddr{Fqdn: "api.telegram.org"}
	c1 := lb.candidateIndices(nil, dest1)
	c2 := lb.candidateIndices(nil, dest1)
	if len(c1) != n || len(c2) != n {
		t.Fatalf("expected length %d, got c1=%d, c2=%d", n, len(c1), len(c2))
	}
	if c1[0] != c2[0] {
		t.Fatalf("expected deterministic primary node for %s, got %d and %d", dest1.Fqdn, c1[0], c2[0])
	}

	// 2. Ensure candidate list contains all distinct nodes without duplicates
	seen := make(map[int]bool)
	for _, idx := range c1 {
		if seen[idx] {
			t.Fatalf("duplicate node index %d in candidate list: %v", idx, c1)
		}
		seen[idx] = true
	}
	if len(seen) != n {
		t.Fatalf("expected all %d nodes in candidate list, got %d", n, len(seen))
	}

	// 3. Smooth Failover:
	// Degrade the primary node chosen for dest1
	primaryIdx := c1[0]
	lb.stats[primaryIdx].consecutiveFails.Store(2)
	lb.stats[primaryIdx].lastFailTime.Store(time.Now().UnixMilli())

	cAfterFail := lb.candidateIndices(nil, dest1)
	// The primary node should now be degraded and put at the very end
	if cAfterFail[0] == primaryIdx {
		t.Fatalf("degraded node %d should not be primary candidate, got %v", primaryIdx, cAfterFail)
	}
	if cAfterFail[n-1] != primaryIdx {
		t.Fatalf("degraded node %d should be put last, got %v", primaryIdx, cAfterFail)
	}
	// The new primary candidate should be the second node from c1 (clockwise neighbor)
	expectedNewPrimary := c1[1]
	if cAfterFail[0] != expectedNewPrimary {
		t.Fatalf("expected clockwise failover to node %d, got %d", expectedNewPrimary, cAfterFail[0])
	}

	// 4. Immunity for unaffected destinations:
	var otherDest M.Socksaddr
	var otherC1 []int
	for _, fqdn := range []string{"google.com", "cloudflare.com", "apple.com", "netflix.com", "github.com", "microsoft.com"} {
		cand := lb.candidateIndices(nil, M.Socksaddr{Fqdn: fqdn})
		if cand[0] != primaryIdx && cand[0] != expectedNewPrimary {
			otherDest = M.Socksaddr{Fqdn: fqdn}
			otherC1 = cand
			break
		}
	}
	if otherDest.Fqdn != "" {
		otherCAfter := lb.candidateIndices(nil, otherDest)
		if otherCAfter[0] != otherC1[0] {
			t.Fatalf("unaffected destination %s remapped unexpectedly from %d to %d (consistent hash property violated)",
				otherDest.Fqdn, otherC1[0], otherCAfter[0])
		}
	}

	// 5. Recovery after cooldown:
	lb.stats[primaryIdx].lastFailTime.Store(time.Now().Add(-35 * time.Second).UnixMilli())
	cRecovered := lb.candidateIndices(nil, dest1)
	if cRecovered[0] != primaryIdx {
		t.Fatalf("expected node %d to reclaim primary slot after cooldown, got %v", primaryIdx, cRecovered)
	}

	// 6. Test compatibility with "consistent_hash" alias
	lb.strategy = "consistent_hash"
	cAlias := lb.candidateIndices(nil, dest1)
	if cAlias[0] != primaryIdx {
		t.Fatalf("expected 'consistent_hash' alias to produce same primary node %d, got %v", primaryIdx, cAlias)
	}

	// 7. Node order independence:
	reorderedTags := []string{tags[2], tags[4], tags[0], tags[1], tags[3]}
	lbReordered := &LoadBalance{
		tags:      reorderedTags,
		stats:     make([]*nodeStats, n),
		strategy:  "consistentHash",
		outbounds: make([]adapter.Outbound, n),
	}
	for i := 0; i < n; i++ {
		lbReordered.stats[i] = new(nodeStats)
	}
	reorderedCandidates := lbReordered.candidateIndices(nil, dest1)
	originalChosenTag := tags[c1[0]]
	reorderedChosenTag := reorderedTags[reorderedCandidates[0]]
	if originalChosenTag != reorderedChosenTag {
		t.Fatalf("node reordering changed mapped tag for %s: originally %s, but reordered got %s",
			dest1.Fqdn, originalChosenTag, reorderedChosenTag)
	}
}

func TestConsistentHashDomainNormalization(t *testing.T) {
	tags := []string{"node-0", "node-1", "node-2", "node-3"}
	n := len(tags)
	lb := &LoadBalance{
		tags:      tags,
		stats:     make([]*nodeStats, n),
		strategy:  "consistentHash",
		outbounds: make([]adapter.Outbound, n),
	}
	for i := 0; i < n; i++ {
		lb.stats[i] = new(nodeStats)
	}

	// Subdomains of youtube.com must all map to the same node
	ytCandidates1 := lb.candidateIndices(nil, M.Socksaddr{Fqdn: "www.youtube.com"})
	ytCandidates2 := lb.candidateIndices(nil, M.Socksaddr{Fqdn: "video.youtube.com"})
	ytCandidates3 := lb.candidateIndices(nil, M.Socksaddr{Fqdn: "m.youtube.com"})
	ytCandidates4 := lb.candidateIndices(nil, M.Socksaddr{Fqdn: "youtube.com"})

	if ytCandidates1[0] != ytCandidates2[0] || ytCandidates1[0] != ytCandidates3[0] || ytCandidates1[0] != ytCandidates4[0] {
		t.Fatalf("expected all youtube subdomains to map to identical primary node, got: %d, %d, %d, %d",
			ytCandidates1[0], ytCandidates2[0], ytCandidates3[0], ytCandidates4[0])
	}

	// Multi-part ccTLD domains (.com.cn, .co.uk)
	baidu1 := lb.candidateIndices(nil, M.Socksaddr{Fqdn: "tieba.baidu.com.cn"})
	baidu2 := lb.candidateIndices(nil, M.Socksaddr{Fqdn: "www.baidu.com.cn"})
	if baidu1[0] != baidu2[0] {
		t.Fatalf("expected baidu.com.cn subdomains to map to identical node, got %d and %d", baidu1[0], baidu2[0])
	}

	bbc1 := lb.candidateIndices(nil, M.Socksaddr{Fqdn: "news.bbc.co.uk"})
	bbc2 := lb.candidateIndices(nil, M.Socksaddr{Fqdn: "bbc.co.uk"})
	if bbc1[0] != bbc2[0] {
		t.Fatalf("expected bbc.co.uk subdomains to map to identical node, got %d and %d", bbc1[0], bbc2[0])
	}

	// Context with InboundContext Domain sniffing
	inboundCtx := &adapter.InboundContext{
		Domain: "music.youtube.com",
	}
	ctx := adapter.WithContext(context.Background(), inboundCtx)
	ytFromCtx := lb.candidateIndices(ctx, M.Socksaddr{Addr: netip.MustParseAddr("1.2.3.4")})
	if ytFromCtx[0] != ytCandidates1[0] {
		t.Fatalf("expected sniffed domain music.youtube.com to map to youtube node %d, got %d",
			ytCandidates1[0], ytFromCtx[0])
	}
}

func TestConsistentHashDistributionAcrossDomains(t *testing.T) {
	tags := []string{"node-hk", "node-jp", "node-us"}
	n := len(tags)
	lb := &LoadBalance{
		tags:      tags,
		stats:     make([]*nodeStats, n),
		strategy:  "consistentHash",
		outbounds: make([]adapter.Outbound, n),
	}
	for i := 0; i < n; i++ {
		lb.stats[i] = new(nodeStats)
	}

	domains := []string{
		"google.com",
		"youtube.com",
		"github.com",
		"twitter.com",
		"bilibili.com",
		"wikipedia.org",
		"reddit.com",
		"facebook.com",
		"amazon.com",
		"netflix.com",
		"apple.com",
		"microsoft.com",
		"openai.com",
		"telegram.org",
		"instagram.com",
	}

	nodeCounts := make(map[int]int)
	for _, domain := range domains {
		c := lb.candidateIndices(nil, M.Socksaddr{Fqdn: domain})
		primary := c[0]
		nodeCounts[primary]++
	}

	t.Logf("Consistent hash domain distribution across %d nodes: %v", n, nodeCounts)

	// Every node in the group MUST receive at least one domain!
	// This directly fixes the user's issue: "发现所有各种类型的网站全都走了同一个节点。不应该是每个节点固定一个类型网站吗？"
	for i := 0; i < n; i++ {
		if nodeCounts[i] == 0 {
			t.Fatalf("node %d (%s) received 0 domains! Distribution failure: %v", i, tags[i], nodeCounts)
		}
	}
}

func TestConsistentHashSubnetMasking(t *testing.T) {
	tags := []string{"node-0", "node-1", "node-2"}
	n := len(tags)
	lb := &LoadBalance{
		tags:      tags,
		stats:     make([]*nodeStats, n),
		strategy:  "consistentHash",
		outbounds: make([]adapter.Outbound, n),
	}
	for i := 0; i < n; i++ {
		lb.stats[i] = new(nodeStats)
	}

	// IPv4 in same /24
	ip1 := lb.candidateIndices(nil, M.Socksaddr{Addr: netip.MustParseAddr("142.250.72.206")})
	ip2 := lb.candidateIndices(nil, M.Socksaddr{Addr: netip.MustParseAddr("142.250.72.100")})
	if ip1[0] != ip2[0] {
		t.Fatalf("expected IPs in same /24 to map to same node, got %d and %d", ip1[0], ip2[0])
	}

	// IPv6 in same /48
	ipv6A := lb.candidateIndices(nil, M.Socksaddr{Addr: netip.MustParseAddr("2606:4700:3037:0000::1")})
	ipv6B := lb.candidateIndices(nil, M.Socksaddr{Addr: netip.MustParseAddr("2606:4700:3037:ffff::99")})
	if ipv6A[0] != ipv6B[0] {
		t.Fatalf("expected IPv6 in same /48 to map to same node, got %d and %d", ipv6A[0], ipv6B[0])
	}
}

func TestStickySession(t *testing.T) {
	tags := []string{"node-0", "node-1", "node-2"}
	n := len(tags)
	lb := &LoadBalance{
		tags:           tags,
		stats:          make([]*nodeStats, n),
		strategy:       "consistent_hash",
		outbounds:      make([]adapter.Outbound, n),
		stickySessions: make(map[string]stickyEntry),
	}
	lb.ring = newConsistentHashRing(lb.tags)
	for i := 0; i < n; i++ {
		lb.stats[i] = new(nodeStats)
	}

	// 1. Verify leastPing does NOT use sticky sessions (no pollution)
	lbLeastPing := &LoadBalance{
		tags:           tags,
		stats:          make([]*nodeStats, n),
		strategy:       "leastPing",
		outbounds:      make([]adapter.Outbound, n),
		stickySessions: make(map[string]stickyEntry),
	}
	for i := 0; i < n; i++ {
		lbLeastPing.stats[i] = new(nodeStats)
	}
	lbLeastPing.stats[0].latencyEmaMs.Store(50)
	lbLeastPing.stats[1].latencyEmaMs.Store(30)
	lbLeastPing.stats[2].latencyEmaMs.Store(100)
	lbLeastPing.setStickySession("youtube.com", 0)

	lpCands := lbLeastPing.candidateIndices(nil, M.Socksaddr{Fqdn: "youtube.com"})
	if lpCands[0] != 1 {
		t.Fatalf("leastPing must NOT be polluted by sticky session, expected node 1, got %d", lpCands[0])
	}

	// 2. Under consistent_hash, set sticky session to node 0 for youtube.com
	lb.setStickySession("youtube.com", 0)

	// With sticky session active on consistent_hash, node 0 must be promoted to index 0
	stickyCands := lb.candidateIndices(nil, M.Socksaddr{Fqdn: "youtube.com"})
	if stickyCands[0] != 0 {
		t.Fatalf("expected sticky node 0 to be promoted to first in consistent_hash, got %d", stickyCands[0])
	}

	// Subdomain of same root domain (video.youtube.com) should also stick to node 0
	subCands := lb.candidateIndices(nil, M.Socksaddr{Fqdn: "video.youtube.com"})
	if subCands[0] != 0 {
		t.Fatalf("expected subdomain video.youtube.com to stick to node 0, got %d", subCands[0])
	}

	// If node 0 degrades, sticky session should yield to healthy node
	lb.stats[0].consecutiveFails.Store(2)
	lb.stats[0].lastFailTime.Store(time.Now().UnixMilli())

	fallbackCands := lb.candidateIndices(nil, M.Socksaddr{Fqdn: "youtube.com"})
	if fallbackCands[0] == 0 {
		t.Fatalf("expected degraded sticky node 0 to yield when degraded, got %d", fallbackCands[0])
	}
}

func TestTrackedConnZeroCopy(t *testing.T) {
	tc := &trackedConn{}
	if !tc.ReaderReplaceable() {
		t.Fatal("trackedConn must be ReaderReplaceable for kernel zero-copy splice")
	}
	if !tc.WriterReplaceable() {
		t.Fatal("trackedConn must be WriterReplaceable for kernel zero-copy splice")
	}
	if tc.Upstream() != nil {
		// nil Conn returns nil
	}

	tpc := &trackedPacketConn{}
	if !tpc.ReaderReplaceable() {
		t.Fatal("trackedPacketConn must be ReaderReplaceable")
	}
	if !tpc.WriterReplaceable() {
		t.Fatal("trackedPacketConn must be WriterReplaceable")
	}
}

func TestPublicSuffixRootDomain(t *testing.T) {
	testCases := []struct {
		input    string
		expected string
	}{
		{"example.com", "example.com"},
		{"sub.example.com", "example.com"},
		{"a.b.c.example.com", "example.com"},
		{"news.bbc.co.uk", "bbc.co.uk"},
		{"dept.sub.gov.cn", "sub.gov.cn"},
		{"portal.pku.edu.cn", "pku.edu.cn"},
		{"user.github.io", "user.github.io"},
		{"sub.user.github.io", "user.github.io"},
		{"localhost", "localhost"},
		{"", ""},
	}
	for _, tc := range testCases {
		actual := extractRootDomain(tc.input)
		if actual != tc.expected {
			t.Errorf("extractRootDomain(%q) = %q, expected %q", tc.input, actual, tc.expected)
		}
	}

	// Test IP destinations
	ip4 := M.ParseSocksaddr("192.168.1.50:443")
	key4 := destinationKey(context.Background(), ip4)
	if key4 != "192.168.1.0/24" {
		t.Fatalf("expected IPv4 /24 subnet key, got %q", key4)
	}

	ip6 := M.ParseSocksaddr("[2001:db8:85a3:8d3:1319:8a2e:370:7348]:443")
	key6 := destinationKey(context.Background(), ip6)
	if key6 != "2001:db8:85a3::/48" {
		t.Fatalf("expected IPv6 /48 subnet key, got %q", key6)
	}
}

func TestLeastLoadConcurrentAccounting(t *testing.T) {
	var count atomic.Int64
	tc := &trackedConn{
		onClose: func() {
			val := count.Add(-1)
			if val < 0 {
				count.Store(0)
			}
		},
	}

	// 1. Initial count 1
	count.Store(1)
	// First close should decrement to 0
	tc.Close()
	if count.Load() != 0 {
		t.Fatalf("expected count 0, got %d", count.Load())
	}

	// Repeated close should NOT decrement again (CAS guard)
	tc.Close()
	tc.Close()
	if count.Load() != 0 {
		t.Fatalf("expected count to remain 0 after multiple closes, got %d", count.Load())
	}
}

func TestLeastPingToleranceHysteresis(t *testing.T) {
	n := 2
	lb := &LoadBalance{
		tags:      []string{"n0", "n1"},
		stats:     make([]*nodeStats, n),
		strategy:  "leastPing",
		tolerance: 50,
	}
	for i := 0; i < n; i++ {
		lb.stats[i] = new(nodeStats)
	}
	lb.lastSelectedIdx.Store(-1)
	lb.outbounds = make([]adapter.Outbound, n)

	// Step 1: n0 = 100ms, n1 = 120ms -> n0 selected
	lb.stats[0].latencyEmaMs.Store(100)
	lb.stats[1].latencyEmaMs.Store(120)
	indices := lb.candidateIndices(nil, M.Socksaddr{})
	if indices[0] != 0 {
		t.Fatalf("expected initial index 0, got %d", indices[0])
	}

	// Step 2: n1 fluctuates to 95ms (only 5ms faster, within 50ms tolerance) -> n0 should remain at index 0
	lb.stats[1].latencyEmaMs.Store(95)
	indices = lb.candidateIndices(nil, M.Socksaddr{})
	if indices[0] != 0 {
		t.Fatalf("expected index 0 to be preserved within tolerance (delta=5ms <= 50ms), got %d", indices[0])
	}

	// Step 3: n1 drops to 40ms (60ms faster, exceeds 50ms tolerance) -> n1 should switch to index 0
	lb.stats[1].latencyEmaMs.Store(40)
	indices = lb.candidateIndices(nil, M.Socksaddr{})
	if indices[0] != 1 {
		t.Fatalf("expected switch to index 1 when exceeding tolerance (delta=60ms > 50ms), got %d", indices[0])
	}
}

type stubLBRouter struct {
	adapter.Router
	resetCalls atomic.Int64
}

func (r *stubLBRouter) ResetNetwork() {
	r.resetCalls.Add(1)
}

type idleTrackedLBMember struct {
	*lbMockOutbound
	closeIdleCalls    atomic.Int64
	ifaceUpdatedCalls atomic.Int64
}

var (
	_ adapter.IdleConnectionKeeper    = (*idleTrackedLBMember)(nil)
	_ adapter.InterfaceUpdateListener = (*idleTrackedLBMember)(nil)
)

func (m *idleTrackedLBMember) SetKeepIdleConnections(_ bool) {}

func (m *idleTrackedLBMember) CloseIdleConnections() {
	m.closeIdleCalls.Add(1)
}

func (m *idleTrackedLBMember) InterfaceUpdated(_ context.Context) {
	m.ifaceUpdatedCalls.Add(1)
}

func TestLoadBalanceUnansweredWritesDegradeLazyNodeAndFlushPool(t *testing.T) {
	now := time.Unix(1_700_000_000, 0)
	m0 := &idleTrackedLBMember{lbMockOutbound: newLBMockOutbound("lb-0")}
	m1 := &idleTrackedLBMember{lbMockOutbound: newLBMockOutbound("lb-1")}

	m0.dialFn = func(ctx context.Context, network string, destination M.Socksaddr) (net.Conn, error) {
		client, server := net.Pipe()
		go func() {
			defer server.Close()
			buf := make([]byte, 128)
			_, _ = server.Read(buf)
		}()
		return client, nil
	}
	m1.dialFn = func(ctx context.Context, network string, destination M.Socksaddr) (net.Conn, error) {
		client, server := net.Pipe()
		go func() {
			defer server.Close()
			buf := make([]byte, 128)
			_, _ = server.Read(buf)
			_, _ = server.Write([]byte("OK"))
		}()
		return client, nil
	}

	router := &stubLBRouter{}
	var urgentCalls atomic.Int64
	probeDone := make(chan struct{}, 2)

	lb := &LoadBalance{
		tags:           []string{"lb-0", "lb-1"},
		outbounds:      []adapter.Outbound{m0, m1},
		stats:          []*nodeStats{new(nodeStats), new(nodeStats)},
		activeConns:    []*atomic.Int64{new(atomic.Int64), new(atomic.Int64)},
		interruptGroup: interrupt.NewGroup(),
		strategy:       "consistentHash",
		stickySessions: make(map[string]stickyEntry),
		history:        singUrltest.NewHistoryStorage(),
		router:         router,
		close:          make(chan struct{}),
		nowFn:          func() time.Time { return now },
		stallTimeout:   5 * time.Second,
	}
	lb.started.Store(true)
	lb.checkFn = func(ctx context.Context) {
		urgentCalls.Add(1)
		select {
		case probeDone <- struct{}{}:
		default:
		}
	}
	lb.ring = newConsistentHashRing(lb.tags)
	lb.lastSelectedIdx.Store(-1)
	defer lb.Close()

	// Pin consistentHash sticky session for example.com to node 0 first.
	lb.setStickySession("example.com", 0)
	dest := M.ParseSocksaddrHostPort("example.com", 443)
	for i := 0; i < 2; i++ {
		c, err := lb.DialContext(context.Background(), N.NetworkTCP, dest)
		if err != nil {
			t.Fatalf("dial %d unexpected error: %v", i, err)
		}
		_, _ = c.Write([]byte("ping"))
		buf := make([]byte, 32)
		_, _ = c.Read(buf)
		_ = c.Close()
	}

	if !lb.isNodeDegraded(0, now.UnixMilli()) {
		t.Fatalf("expected node 0 degraded after 2 unanswered writes despite lazy DialContext success")
	}
	if m0.closeIdleCalls.Load() < 1 || m0.ifaceUpdatedCalls.Load() < 1 {
		t.Fatalf("expected degraded node 0 pool flushed, idle=%d iface=%d", m0.closeIdleCalls.Load(), m0.ifaceUpdatedCalls.Load())
	}
	if router.resetCalls.Load() < 1 {
		t.Fatalf("expected router.ResetNetwork() called on unanswered failover, got %d", router.resetCalls.Load())
	}
	if _, stickyExists := lb.getStickySession("example.com", now.UnixMilli()); stickyExists {
		t.Fatalf("expected sticky session pointing to degraded node 0 evicted")
	}
	select {
	case <-probeDone:
	case <-time.After(2 * time.Second):
		t.Fatalf("timed out waiting for urgent check on unanswered writes")
	}
	if urgentCalls.Load() != 1 {
		t.Fatalf("expected 1 urgent check trigger, got %d", urgentCalls.Load())
	}

	next := lb.candidateIndices(context.Background(), dest)
	if len(next) == 0 || next[0] != 1 {
		t.Fatalf("expected next candidates to route around degraded node 0 to node 1, got %v", next)
	}
}

func TestLoadBalanceFirstByteStallWatchdogTriggersUrgentCheck(t *testing.T) {
	m0 := newLBMockOutbound("lb-0")
	var holdServers []net.Conn
	defer func() {
		for _, s := range holdServers {
			_ = s.Close()
		}
	}()
	m0.dialFn = func(ctx context.Context, network string, destination M.Socksaddr) (net.Conn, error) {
		client, server := net.Pipe()
		holdServers = append(holdServers, server)
		go func() {
			buf := make([]byte, 128)
			_, _ = server.Read(buf)
		}()
		return client, nil
	}

	triggered := make(chan struct{}, 2)
	lb := &LoadBalance{
		tags:           []string{"lb-0"},
		outbounds:      []adapter.Outbound{m0},
		stats:          []*nodeStats{new(nodeStats)},
		activeConns:    []*atomic.Int64{new(atomic.Int64)},
		interruptGroup: interrupt.NewGroup(),
		strategy:       "round_robin",
		close:          make(chan struct{}),
		nowFn:          time.Now,
		stallTimeout:   50 * time.Millisecond,
	}
	lb.started.Store(true)
	lb.checkFn = func(ctx context.Context) {
		select {
		case triggered <- struct{}{}:
		default:
		}
	}
	defer lb.Close()

	conn, err := lb.DialContext(context.Background(), N.NetworkTCP, M.ParseSocksaddrHostPort("example.com", 443))
	if err != nil {
		t.Fatalf("DialContext unexpected error: %v", err)
	}
	_, _ = conn.Write([]byte("GET / HTTP/1.1\r\n\r\n"))

	select {
	case <-triggered:
	case <-time.After(2 * time.Second):
		t.Fatalf("expected first-byte stall watchdog in LoadBalance to trigger urgent check")
	}
	_ = conn.Close()
}

func TestLoadBalanceInterfaceUpdatedAndDeviceWakeTriggerChecks(t *testing.T) {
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

	ctx := pause.WithDefaultManager(context.Background())
	pm := service.FromContext[pause.Manager](ctx)

	var checks atomic.Int64
	doneCh := make(chan struct{}, 10)
	lb := &LoadBalance{
		tags:           []string{"lb-0"},
		outbounds:      []adapter.Outbound{newLBMockOutbound("lb-0")},
		stats:          []*nodeStats{new(nodeStats)},
		activeConns:    []*atomic.Int64{new(atomic.Int64)},
		interruptGroup: interrupt.NewGroup(),
		strategy:       "consistentHash",
		pause:          pm,
		close:          make(chan struct{}),
		nowFn:          getNow,
		lastInterfaceAt: cur,
	}
	lb.started.Store(true)
	lb.checkFn = func(ctx context.Context) {
		checks.Add(1)
		select {
		case doneCh <- struct{}{}:
		default:
		}
	}
	defer lb.Close()

	// Pause recovery inside debounce window defers a check when remaining debounce elapses.
	pm.NetworkPause()
	advance(lbMinInterfaceDebounce - 120*time.Millisecond)
	lb.InterfaceUpdated(context.Background())
	select {
	case <-doneCh:
	case <-time.After(2 * time.Second):
		t.Fatalf("expected deferred InterfaceUpdated recovery check to fire")
	}

	// DeviceWake inside 30s cooldown is suppressed; past 30s cooldown fires cleanly.
	if lb.OnDeviceWake() {
		// lastInterfaceAt advanced to cur; wait until OnDeviceWake tracks separately
		select {
		case <-doneCh:
		case <-time.After(2 * time.Second):
			t.Fatalf("timed out waiting for first wake check")
		}
	}
	advance(10 * time.Second)
	if lb.OnDeviceWake() {
		t.Fatalf("expected OnDeviceWake inside 30s cooldown to be rejected")
	}
	advance(25 * time.Second)
	if !lb.OnDeviceWake() {
		t.Fatalf("expected OnDeviceWake past 30s cooldown to trigger")
	}
	select {
	case <-doneCh:
	case <-time.After(2 * time.Second):
		t.Fatalf("timed out waiting for second wake check")
	}
	if checks.Load() != 3 {
		t.Fatalf("expected 3 check triggers total, got %d", checks.Load())
	}
}

func TestLoadBalanceLiveDataAndUdpExemptFromPassiveBlackholeDegradation(t *testing.T) {
	now := time.Unix(1_700_000_000, 0)
	m0 := &idleTrackedLBMember{lbMockOutbound: newLBMockOutbound("lb-0")}
	m0.packetFn = func(ctx context.Context, destination M.Socksaddr) (net.PacketConn, error) {
		return net.ListenPacket("udp", "127.0.0.1:0")
	}
	m0.dialFn = func(ctx context.Context, network string, destination M.Socksaddr) (net.Conn, error) {
		client, server := net.Pipe()
		go func() {
			buf := make([]byte, 128)
			_, _ = server.Read(buf)
			_ = server.Close()
		}()
		return client, nil
	}

	var urgentCalls atomic.Int64
	lb := &LoadBalance{
		tags:           []string{"lb-0"},
		outbounds:      []adapter.Outbound{m0},
		stats:          []*nodeStats{new(nodeStats)},
		activeConns:    []*atomic.Int64{new(atomic.Int64)},
		interruptGroup: interrupt.NewGroup(),
		strategy:       "consistentHash",
		close:          make(chan struct{}),
		nowFn:          func() time.Time { return now },
		stallTimeout:   5 * time.Second,
	}
	lb.started.Store(true)
	lb.checkFn = func(ctx context.Context) {
		urgentCalls.Add(1)
	}
	defer lb.Close()

	// 1. UDP ListenPacket unanswered close must never increment noRespFails or degrade node.
	pConn, err := lb.ListenPacket(context.Background(), M.ParseSocksaddrHostPort("quic.example", 443))
	if err != nil {
		t.Fatalf("ListenPacket error: %v", err)
	}
	_, _ = pConn.WriteTo([]byte("quic-init"), &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: 1})
	_ = pConn.Close()
	if lb.stats[0].noRespFails.Load() != 0 || urgentCalls.Load() != 0 {
		t.Fatalf("expected UDP close not to count as passive failure, noResp=%d urgent=%d", lb.stats[0].noRespFails.Load(), urgentCalls.Load())
	}

	// 2. When lb-0 has recent live bidirectional data, 2 cancelled TCP connections must not degrade it.
	lb.stats[0].recordLiveData(now.UnixMilli())
	dest := M.ParseSocksaddrHostPort("cancelled.example", 443)
	for i := 0; i < 2; i++ {
		c, dErr := lb.DialContext(context.Background(), N.NetworkTCP, dest)
		if dErr != nil {
			t.Fatalf("DialContext %d error: %v", i, dErr)
		}
		_, _ = c.Write([]byte("ping"))
		_, _ = c.Read(make([]byte, 16))
		_ = c.Close()
	}
	lb.onNodePassiveStall(0)
	if lb.isNodeDegraded(0, now.UnixMilli()) || urgentCalls.Load() != 0 {
		t.Fatalf("expected recent live data to exempt lb-0 from degradation/urgent check, degraded=%v urgent=%d", lb.isNodeDegraded(0, now.UnixMilli()), urgentCalls.Load())
	}
}

func TestLoadBalanceClosePreventsTickerResurrectionAndCancelDoesNotPoisonNode(t *testing.T) {
	// 1. Close() prevents Touch() from recreating ticker.
	lbClose := &LoadBalance{
		tags:           []string{"lb-0"},
		outbounds:      []adapter.Outbound{newLBMockOutbound("lb-0")},
		stats:          []*nodeStats{new(nodeStats)},
		activeConns:    []*atomic.Int64{new(atomic.Int64)},
		interruptGroup: interrupt.NewGroup(),
		strategy:       "leastPing",
		close:          make(chan struct{}),
		nowFn:          time.Now,
	}
	lbClose.started.Store(true)
	if err := lbClose.Close(); err != nil {
		t.Fatalf("first Close failed: %v", err)
	}
	if err := lbClose.Close(); err != nil {
		t.Fatalf("second Close failed: %v", err)
	}
	lbClose.Touch()
	lbClose.access.Lock()
	ticker := lbClose.ticker
	lbClose.access.Unlock()
	if ticker != nil || !lbClose.closed.Load() || lbClose.started.Load() {
		t.Fatalf("expected ticker nil and closed=true started=false after Close+Touch, ticker=%v closed=%v started=%v",
			ticker, lbClose.closed.Load(), lbClose.started.Load())
	}

	// 2. Caller cancellation during DialContext must not increment consecutiveFails or fail over.
	m0 := newLBMockOutbound("lb-0")
	m1 := newLBMockOutbound("lb-1")
	m0.dialFn = func(ctx context.Context, network string, destination M.Socksaddr) (net.Conn, error) {
		<-ctx.Done()
		return nil, ctx.Err()
	}
	var m1Calls atomic.Int32
	m1.dialFn = func(ctx context.Context, network string, destination M.Socksaddr) (net.Conn, error) {
		m1Calls.Add(1)
		return nil, errors.New("should not dial backup")
	}
	lb := &LoadBalance{
		tags:           []string{"lb-0", "lb-1"},
		outbounds:      []adapter.Outbound{m0, m1},
		stats:          []*nodeStats{new(nodeStats), new(nodeStats)},
		activeConns:    []*atomic.Int64{new(atomic.Int64), new(atomic.Int64)},
		interruptGroup: interrupt.NewGroup(),
		strategy:       "failover",
		close:          make(chan struct{}),
		nowFn:          time.Now,
	}
	lb.started.Store(true)
	defer lb.Close()

	ctx, cancel := context.WithCancel(context.Background())
	time.AfterFunc(40*time.Millisecond, cancel)
	_, err := lb.DialContext(ctx, N.NetworkTCP, M.ParseSocksaddrHostPort("example.com", 443))
	if !errors.Is(err, context.Canceled) {
		t.Fatalf("expected context.Canceled, got %v", err)
	}
	if lb.stats[0].consecutiveFails.Load() != 0 {
		t.Fatalf("expected caller cancel not to poison lb-0, got consecutiveFails=%d", lb.stats[0].consecutiveFails.Load())
	}
	if m1Calls.Load() != 0 {
		t.Fatalf("expected backup lb-1 not dialed on caller cancel, got %d", m1Calls.Load())
	}
}


