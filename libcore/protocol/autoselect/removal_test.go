package autoselect

import (
	"context"
	"fmt"
	"sync/atomic"
	"testing"
	"time"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/log"
)

func TestRemoveDeletedStrategyMembers(t *testing.T) {
	for _, mode := range []string{SelectionModeLatency, SelectionModePriority, SelectionModeFallback} {
		t.Run(mode, func(t *testing.T) {
			mgr := &mockOutboundManager{items: make(map[string]adapter.Outbound)}
			tags := make([]string, 97)
			removed := make(map[string]bool)
			for i := range tags {
				tag := fmt.Sprintf("node-%d", i)
				tags[i] = tag
				mgr.items[tag] = newMockMember(tag)
				if i >= 26 {
					removed[tag] = true
				}
			}
			g, err := NewAutoSelect(newAutoSelectTestContext(mgr), nil, log.NewNOPFactory().Logger(), "smart",
				AutoSelectOptions{Outbounds: outboundRefs(tags...), SelectionMode: mode})
			if err != nil {
				t.Fatal(err)
			}
			defer g.Close()
			now := time.Now()
			for _, tag := range tags[:26] {
				g.scorer.recordSample(tag, 100, nil, now)
			}
			for _, tag := range tags[26:] {
				g.scorer.recordSample(tag, 0, errTestFail, now)
			}
			g.passive.RecordSuccess(tags[26], "stale.example.org", time.Millisecond)
			g.PinOutbound(tags[1])
			if g.RemoveMembers(removed) || g.RemoveMembers(removed) {
				t.Fatal("deleting backups changed the active carrier")
			}
			snap := g.GroupSnapshot()
			if snap.TotalCount != 26 || snap.AvailableCount != 26 || len(snap.Members) != 26 ||
				snap.PinnedTag != tags[1] || snap.ActiveTag != tags[1] || snap.LearnedSiteCount != 0 {
				t.Fatalf("unexpected snapshot after removal: %+v", snap)
			}
			if g.PinOutbound(tags[26]) || g.outboundByTag(tags[26]) != nil {
				t.Fatal("deleted member can still be pinned or resolved")
			}
			var probes atomic.Int32
			g.prober.probeFn = func(_ context.Context, tag string) (uint16, error) {
				if removed[tag] {
					t.Errorf("retested deleted member %q", tag)
				}
				probes.Add(1)
				return 100, nil
			}
			g.CheckAndSnapshot(context.Background())
			if probes.Load() != 26 {
				t.Fatalf("manual check probed %d members, want 26", probes.Load())
			}
			if !g.RemoveMembers(map[string]bool{tags[1]: true}) || g.PinnedOutbound() != "" || g.Now() != tags[0] {
				t.Fatal("deleting a pin did not select a surviving member")
			}
			for _, tag := range tags {
				removed[tag] = true
			}
			g.RemoveMembers(removed)
			if g.Now() != "" || len(g.All()) != 0 || len(g.scorer.candidateOrder("", now, g.passive)) != 0 {
				t.Fatal("empty strategy retained an outbound")
			}
		})
	}
}

func TestDeletionDuringLatencyCheck(t *testing.T) {
	mgr := &mockOutboundManager{items: map[string]adapter.Outbound{"a": newMockMember("a"), "b": newMockMember("b")}}
	g, err := NewAutoSelect(newAutoSelectTestContext(mgr), nil, log.NewNOPFactory().Logger(), "smart",
		AutoSelectOptions{Outbounds: outboundRefs("a", "b"), ProbeConcurrency: 1})
	if err != nil {
		t.Fatal(err)
	}
	defer g.Close()
	started, release := make(chan struct{}), make(chan struct{})
	g.prober.probeFn = func(_ context.Context, tag string) (uint16, error) {
		if tag == "a" {
			close(started)
			<-release
			return 1, nil
		}
		return 90, nil
	}
	done := make(chan struct{})
	go func() {
		defer close(done)
		g.CheckAndSnapshot(context.Background())
	}()
	select {
	case <-started:
	case <-time.After(2 * time.Second):
		t.Fatal("check did not start")
	}
	g.RemoveMembers(map[string]bool{"a": true})
	close(release)
	<-done
	snap := g.GroupSnapshot()
	if snap.TotalCount != 1 || snap.ActiveTag != "b" || snap.AvailableCount != 1 {
		t.Fatalf("late reply revived a deleted member: %+v", snap)
	}
}
