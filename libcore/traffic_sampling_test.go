package libcore

import (
	"context"
	"encoding/json"
	"net"
	"testing"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/common/trafficcontrol"
	"github.com/sagernet/sing-box/constant"
)

type samplingOutbound struct {
	adapter.Outbound
	kind string
}

func (o samplingOutbound) Tag() string  { return o.kind }
func (o samplingOutbound) Type() string { return o.kind }

func TestIndependentTrafficSampling(t *testing.T) {
	manager := trafficcontrol.NewManager()
	box := &BoxInstance{trafficManager: manager}
	for _, kind := range []string{constant.TypeDirect, constant.TypeDNS} {
		local, remote := net.Pipe()
		defer remote.Close()
		ob := samplingOutbound{kind: kind}
		conn := manager.RoutedConnection(context.Background(), local,
			adapter.InboundContext{OutboundChain: []adapter.Outbound{ob}}, nil, ob)
		defer conn.Close()
	}
	for _, metadata := range manager.Connections() {
		metadata.Download.Add(20)
	}
	if box.SampleConnections(false, false) != -1 || box.SampleConnections(false, true) != 1 ||
		box.appPending != nil || box.appConnSeen != nil {
		t.Fatal("disabled history must not allocate or collect application counters")
	}
	if box.SampleConnections(true, false) != -1 || box.SampleConnections(true, true) != 1 {
		t.Fatal("active counts must exclude DNS and be absent when disabled")
	}
	check := func(want int64) {
		t.Helper()
		var items []appTrafficDeltaItem
		if err := json.Unmarshal([]byte(box.DrainAppTrafficDeltaJSON(false)), &items); err != nil ||
			len(items) != 1 || items[0].DirectDown != want {
			t.Fatalf("incorrect delta: %v, error %v", items, err)
		}
	}
	check(20)
	if box.DrainAppTrafficDeltaJSON(true) != "" {
		t.Fatal("repeated read double counted bytes")
	}
	for _, metadata := range manager.Connections() {
		metadata.Download.Add(7)
	}
	manager.CloseAllConnections()
	box.ClearClosedConnections(true)
	check(7)
	if box.SampleConnections(false, true) != 0 {
		t.Fatal("closed connections still counted")
	}
}
