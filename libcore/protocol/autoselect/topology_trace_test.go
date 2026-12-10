package autoselect

import (
	"context"
	"testing"

	"github.com/gofrs/uuid/v5"
	"github.com/sagernet/sing-box/common/trafficcontrol"
)

type topologyTestTracker struct{ m *trafficcontrol.TrackerMetadata }

func (t topologyTestTracker) Metadata() *trafficcontrol.TrackerMetadata { return t.m }

type topologyTestWrapper struct{ conn any }

func (t topologyTestWrapper) Upstream() any { return t.conn }

func TestTopologyMemberUsesSuccessfulFlowIdentity(t *testing.T) {
	a, _ := uuid.NewV4()
	b, _ := uuid.NewV4()
	newFlow := func(id uuid.UUID) topologyTestWrapper {
		return topologyTestWrapper{topologyTestTracker{&trafficcontrol.TrackerMetadata{ID: id, Chain: []string{"policy"}}}}
	}
	one, closeOne := bindTopologyFlow(context.Background(), newFlow(a), "policy", nil)
	two, closeTwo := bindTopologyFlow(context.Background(), newFlow(b), "policy", nil)
	defer closeTwo(nil)
	recordTopologyMember(one, "unrelated", "bad")
	if _, member := TopologyMemberTags(a); member != "" {
		t.Fatal("unrelated group write was accepted")
	}
	recordTopologyMember(one, "policy", "A")
	recordTopologyMember(two, "policy", "B")
	if g, m := TopologyMemberTags(a); g != "policy" || m != "A" {
		t.Fatalf("first flow = %s/%s", g, m)
	}
	if g, m := TopologyMemberTags(b); g != "policy" || m != "B" {
		t.Fatalf("second flow = %s/%s", g, m)
	}
	closeOne(nil)
	recordTopologyMember(one, "policy", "late")
	if _, m := TopologyMemberTags(a); m != "" {
		t.Fatal("closed flow retained a member")
	}
}
