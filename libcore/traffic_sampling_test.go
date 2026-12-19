package libcore

import (
	"context"
	"encoding/binary"
	"encoding/json"
	"io"
	"net"
	"testing"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/common/trafficcontrol"
	"github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/experimental/v2rayapi"
	"github.com/sagernet/sing-box/option"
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
	box.SampleConnections(true, true)
	if len(box.appConnSeen) != 0 || box.DrainAppTrafficDeltaJSON(false) != "" {
		t.Fatal("cleared traffic must not be retained or counted twice")
	}
}

func TestTrafficBatchOrderAndReset(t *testing.T) {
	stats := v2rayapi.NewStatsService(option.V2RayStatsServiceOptions{
		Enabled: true, Outbounds: []string{"proxy", "bypass", "other"},
	})
	box := &BoxInstance{v2api: stats}
	for i, tag := range []string{"proxy", "bypass", "other"} {
		local, remote := net.Pipe()
		conn := stats.RoutedConnection(context.Background(), local, adapter.InboundContext{}, nil, samplingOutbound{kind: tag})
		go func() {
			defer remote.Close()
			_, _ = remote.Write(make([]byte, i+1))
			_, _ = io.Copy(io.Discard, remote)
		}()
		if _, err := io.ReadFull(conn, make([]byte, i+1)); err != nil {
			t.Fatal(err)
		}
		if _, err := conn.Write(make([]byte, i+5)); err != nil {
			t.Fatal(err)
		}
		conn.Close()
	}
	check := func(tags string, want ...uint64) {
		t.Helper()
		buf := box.QueryTrafficBatch(tags)
		if len(buf) != 8*len(want) {
			t.Fatalf("wrong batch length %d", len(buf))
		}
		for i, value := range want {
			if got := binary.BigEndian.Uint64(buf[i*8:]); got != value {
				t.Fatalf("counter %d: got %d, want %d", i, got, value)
			}
		}
	}
	check("bypass\nmissing\nproxy", 2, 6, 0, 0, 1, 5)
	check("proxy\nbypass", 0, 0, 0, 0)
	check("other", 3, 7)
}
