package urltest

import (
	"context"
	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/option"
	N "github.com/sagernet/sing/common/network"
	"testing"
	"time"
)

func TestDelayThresholdBoundary(t *testing.T) {
	for _, network := range []string{N.NetworkTCP, N.NetworkUDP} {
		for _, tt := range []struct {
			name                 string
			old, best, tolerance uint16
			want                 string
		}{
			{"omitted", 150, 100, 50, "A"},
			{"omitted-over", 151, 100, 50, "B"},
			{"equal", 150, 100, 50, "A"},
			{"over", 151, 100, 50, "B"},
			{"zero", 101, 100, 0, "B"},
			{"max", 65535, 65520, 50, "A"},
			{"max-tolerance", 100, 60, 65535, "A"},
			{"large-improvement", 65535, 65484, 50, "B"},
		} {
			t.Run(network+"/"+tt.name, func(t *testing.T) {
				opt := URLTestOptions{Outbounds: []option.OutboundReference{{Tag: "A"}, {Tag: "B"}}}
				if tt.name != "omitted" && tt.name != "omitted-over" {
					opt.Tolerance = &tt.tolerance
				}
				ob, err := NewURLTest(context.Background(), nil, nil, "check", opt)
				if err != nil {
					t.Fatal(err)
				}
				threshold := ob.(*URLTest).tolerance
				if threshold != tt.tolerance {
					t.Fatalf("threshold=%d want=%d", threshold, tt.tolerance)
				}
				grp, h, m := createTestURLTestGroup([]string{"A", "B"}, threshold)
				grp.selectedOutboundTCP, grp.selectedOutboundUDP = m[0], m[0]
				h.StoreURLTestHistory("A", &adapter.URLTestHistory{Time: time.Now(), Delay: tt.old})
				h.StoreURLTestHistory("B", &adapter.URLTestHistory{Time: time.Now(), Delay: tt.best})
				selected, ok := grp.Select(network)
				if !ok || selected == nil || selected.Tag() != tt.want {
					t.Errorf("delay %d vs %d, threshold %d: expected %s", tt.old, tt.best, tt.tolerance, tt.want)
				}
				if !grp.PinOutbound("A") {
					t.Fatal("pin failed")
				}
				selected, ok = grp.Select(network)
				if !ok || selected != m[0] {
					t.Fatal("manual pin replaced")
				}
			})
		}
	}
}
