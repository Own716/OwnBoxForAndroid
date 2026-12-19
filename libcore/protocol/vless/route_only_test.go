package vless

import (
	"testing"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/common/mux"
	N "github.com/sagernet/sing/common/network"
)

func TestRouteOnlyDestination(t *testing.T) {
	for _, tc := range []struct {
		name string
		out  *Outbound
		net  string
		want bool
	}{
		{"udp packetaddr", &Outbound{packetAddr: true}, N.NetworkUDP, true},
		{"tcp packetaddr", &Outbound{packetAddr: true}, N.NetworkTCP, false},
		{"udp mux", &Outbound{packetAddr: true, multiplexDialer: new(mux.Client)}, N.NetworkUDP, false},
		{"udp xudp", &Outbound{xudp: true}, N.NetworkUDP, false},
		{"udp plain", &Outbound{}, N.NetworkUDP, false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			var outbound adapter.IPOnlyOutbound = tc.out
			if got := outbound.IPOnly(&adapter.InboundContext{Network: tc.net}); got != tc.want {
				t.Fatalf("IPOnly = %v, want %v", got, tc.want)
			}
		})
	}
}
