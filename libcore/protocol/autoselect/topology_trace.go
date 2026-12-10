package autoselect

import (
	"context"
	"sync"

	"github.com/gofrs/uuid/v5"
	"github.com/sagernet/sing-box/common/trafficcontrol"
	N "github.com/sagernet/sing/common/network"
)

type topologyTraceKey struct{}

type topologyFlow struct {
	mu     sync.Mutex
	id     uuid.UUID
	group  string
	closed bool
}

type topologyMember struct {
	Group  string
	Member string
}

// The connection tracker generates these UUIDs. Never correlate by endpoint,
// preferred member, or a log string: simultaneous flows may share all three.
var topologyMembers sync.Map

func bindTopologyFlow(ctx context.Context, conn any, group string, onClose N.CloseHandlerFunc) (context.Context, N.CloseHandlerFunc) {
	for depth := 0; conn != nil && depth < 16; depth++ {
		if tracker, ok := conn.(interface{ Metadata() *trafficcontrol.TrackerMetadata }); ok {
			m := tracker.Metadata()
			if m == nil || m.ID == uuid.Nil {
				break
			}
			for _, tag := range m.Chain {
				if tag == group {
					f := &topologyFlow{id: m.ID, group: group}
					ctx = context.WithValue(ctx, topologyTraceKey{}, f)
					return ctx, N.AppendClose(onClose, func(error) {
						f.mu.Lock()
						f.closed = true
						topologyMembers.Delete(f.id)
						f.mu.Unlock()
					})
				}
			}
			break
		}
		next, ok := conn.(interface{ Upstream() any })
		if !ok {
			break
		}
		conn = next.Upstream()
	}
	return ctx, onClose
}

func recordTopologyMember(ctx context.Context, group, member string) {
	if ctx == nil || member == "" || member == group {
		return
	}
	f, _ := ctx.Value(topologyTraceKey{}).(*topologyFlow)
	if f == nil || f.group != group {
		return
	}
	f.mu.Lock()
	defer f.mu.Unlock()
	if !f.closed {
		topologyMembers.Store(f.id, topologyMember{Group: group, Member: member})
	}
}

// TopologyMemberTags is only called for the same still-active tracked flow.
func TopologyMemberTags(id uuid.UUID) (group, member string) {
	value, ok := topologyMembers.Load(id)
	if !ok {
		return "", ""
	}
	m := value.(topologyMember)
	return m.Group, m.Member
}
