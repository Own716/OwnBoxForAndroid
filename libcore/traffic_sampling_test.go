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

func TestSharedTrafficReport(t *testing.T) {
	manager := trafficcontrol.NewManager()
	box := &BoxInstance{trafficManager: manager}
	open := func(kind string) net.Conn {
		local, remote := net.Pipe()
		t.Cleanup(func() { remote.Close() })
		ob := samplingOutbound{kind: kind}
		return manager.RoutedConnection(context.Background(), local,
			adapter.InboundContext{Domain: "cdn.example.org", OutboundChain: []adapter.Outbound{ob}}, nil, ob)
	}
	active := open(constant.TypeDirect)
	activeMeta := manager.Connections()[0]
	activeMeta.Download.Add(10)
	box.SampleConnections(true, false)
	if box.toolboxConnSeen != nil {
		t.Fatal("periodic sampling must not collect toolbox statistics")
	}
	short := open("proxy")
	dns := open(constant.TypeDNS)
	for _, m := range manager.Connections() {
		m.Upload.Add(3)
	}
	short.Close()
	dns.Close()
	box.SampleTrafficReport()
	box.SampleTrafficReport()
	check := func(rx, tx, proxyTx, hits int64) {
		t.Helper()
		var apps []appTrafficDeltaItem
		var batch toolboxTrafficDeltaBatch
		if err := json.Unmarshal([]byte(box.DrainAppTrafficDeltaJSON(false)), &apps); err != nil ||
			len(apps) != 1 || apps[0].DirectDown != rx || apps[0].DirectUp != tx || apps[0].ProxyUp != proxyTx {
			t.Fatalf("app counters: %+v, %v", apps, err)
		}
		if err := json.Unmarshal([]byte(box.DrainToolboxTrafficDeltasJSON()), &batch); err != nil ||
			len(batch.Hosts) != 1 || batch.Hosts[0].Hits != hits || batch.Hosts[0].DirectRx != rx ||
			batch.Hosts[0].DirectTx != tx || batch.Hosts[0].ProxyTx != proxyTx ||
			len(batch.Rules) != 1 || batch.Rules[0].Hits != hits || len(batch.Hourly) != 1 || batch.Hourly[0].DirectRx != rx {
			t.Fatalf("toolbox counters: %+v, %v", batch, err)
		}
	}
	check(10, 3, 3, 2)
	active.Close()
	activeMeta.Download.Add(8) // A final read can finish after Close.
	box.SampleTrafficReport()
	check(8, 0, 0, 0)
	box.ClearClosedConnections(true)
	box.SampleTrafficReport()
	if len(box.toolboxConnSeen) != 0 || len(box.appConnSeen) != 0 ||
		box.DrainToolboxTrafficDeltasJSON() != "" || box.DrainAppTrafficDeltaJSON(false) != "" {
		t.Fatal("unexpected delta after clearing closed sessions")
	}
}

func BenchmarkClosedTrafficReport(b *testing.B) {
	manager := trafficcontrol.NewManager()
	box := &BoxInstance{trafficManager: manager}
	ob := samplingOutbound{kind: constant.TypeDirect}
	for range 1000 {
		local, remote := net.Pipe()
		conn := manager.RoutedConnection(context.Background(), local,
			adapter.InboundContext{OutboundChain: []adapter.Outbound{ob}}, nil, ob)
		conn.Close()
		remote.Close()
	}
	box.SampleTrafficReport()
	box.DrainAppTrafficDeltaJSON(false)
	box.DrainToolboxTrafficDeltasJSON()
	b.ReportAllocs()
	b.ResetTimer()
	for b.Loop() {
		box.SampleTrafficReport()
		box.DrainAppTrafficDeltaJSON(false)
		box.DrainToolboxTrafficDeltasJSON()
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
