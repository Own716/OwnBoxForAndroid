package libcore

import (
	"context"
	"fmt"
	"github.com/sagernet/sing-box/adapter"
	"strings"
	"testing"

	box "github.com/sagernet/sing-box"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing/service"
)

func parseCandidate(s string) (context.Context, *option.Options, error) {
	ctx := box.Context(context.Background(), nekoboxAndroidInboundRegistry(),
		wrapOutboundRegistry(nekoboxAndroidOutboundRegistry()), nekoboxAndroidEndpointRegistry(),
		nekoboxAndroidDNSTransportRegistry(nil), nekoboxAndroidServiceRegistry(),
		nekoboxAndroidCertificateProviderRegistry())
	ctx = service.ContextWithDefaultRegistry(ctx)
	var o option.Options
	if err := o.UnmarshalJSONContext(ctx, []byte(s)); err != nil {
		return ctx, nil, err
	}
	return ctx, &o, validateReferences(&o)
}

func TestBeta5FailClosed(t *testing.T) {
	for _, c := range []struct{ name, config string }{
		{"R1.1_empty", `{"outbounds":[{"type":"selector","tag":"x","outbounds":[]}]}`},
		{"R1.1_blank", `{"outbounds":[{"type":"urltest","tag":"x","outbounds":[" "]}]}`},
		{"R1.1_missing", `{"outbounds":[{"type":"loadbalance","tag":"x","outbounds":["gone"]}]}`},
		{"R1.2_normal", `{"route":{"rules":[{"domain":"example.org","outbound":"gone"}]}}`},
		{"R1.3_resolve", `{"route":{"rules":[{"domain":"example.org","action":"resolve","server":"gone"}]}}`},
		{"R1.4_cross", `{"endpoints":[{"type":"wireguard","tag":"A"}],"outbounds":[{"type":"direct","tag":"A"}]}`},
		{"R1.2_final", `{"route":{"final":"gone"}}`},
		{"R1.2_invert", `{"route":{"rules":[{"domain":"example.com","invert":true,"outbound":"gone"}]}}`},
		{"R1.2_nested", `{"route":{"rules":[{"type":"logical","mode":"or","rules":[{"domain":"a.example"}],"outbound":"gone"}]}}`},
		{"R1.2_illegal_nested", `{"route":{"rules":[{"type":"logical","mode":"or","rules":[{"domain":"a.example","outbound":"gone"}],"outbound":"direct"}]}}`},
		{"R1.3_final", `{"dns":{"final":"gone"}}`},
		{"R1.3_evaluate", `{"dns":{"rules":[{"domain":"example.org","action":"evaluate","server":"gone"}]}}`},
		{"R1.4_cycle", `{"outbounds":[{"type":"selector","tag":"a","outbounds":["b"]},{"type":"selector","tag":"b","outbounds":["a"]}]}`},
		{"R1.4_detour", `{"outbounds":[{"type":"socks","tag":"a","server":"127.0.0.1","server_port":1080,"detour":"b"},{"type":"socks","tag":"b","server":"127.0.0.1","server_port":1081,"detour":"a"}]}`},
		{"R1.4_duplicate", `{"outbounds":[{"type":"direct","tag":"a"},{"type":"block","tag":"a"}]}`},
		{"R3.1_invalid_default", `{"outbounds":[{"type":"selector","tag":"x","outbounds":["direct"],"default":"bad"},{"type":"direct","tag":"direct"}]}`},
	} {
		t.Run(c.name, func(t *testing.T) {
			_, o, parseErr := parseCandidate(c.config)
			_, err := NewTestSingBoxInstance(c.config, nil)
			expected := "invalid configuration:"
			switch c.name {
			case "R1.4_cross", "R1.4_duplicate":
				expected = "duplicate outbound/endpoint tag"
			case "R1.2_illegal_nested":
				expected = "route.rules[0].rules[0]: rule action is not supported in nested rules"
			default:
				if o == nil {
					t.Fatalf("unexpected schema error: %v", parseErr)
				}
			}
			if err == nil || !strings.Contains(err.Error(), expected) {
				t.Fatalf("wrong rejection: %v", err)
			}
			t.Logf("rejected: %v", err)
			if parseErr == nil {
				t.Fatal("invalid candidate accepted")
			}
		})
	}
	for _, valid := range []string{`{"outbounds":[{"type":"selector","tag":"x","outbounds":["direct"]},{"type":"direct","tag":"direct"}]}`, wireGuardEndpointConfig, wireGuardSelectorConfig} {
		if _, _, err := parseCandidate(valid); err != nil {
			t.Fatalf("legacy configuration rejected: %v", err)
		}
	}
}

func TestBeta5TestInstanceIsolation(t *testing.T) {
	_, o, err := parseCandidate(`{"experimental":{"cache_file":{"enabled":true},"clash_api":{"external_controller":"127.0.0.1:9090"}}}`)
	if err != nil {
		t.Fatal(err)
	}
	if err := isolateTestOptions(o); err != nil || o.Experimental.CacheFile != nil || o.Experimental.ClashAPI != nil {
		t.Fatal("R12.2 cache or controller still active")
	}
	_, o, err = parseCandidate(`{"inbounds":[{"type":"mixed","listen":"127.0.0.1","listen_port":7890}]}`)
	if err != nil || isolateTestOptions(o) == nil {
		t.Fatal("test listener conflict was not rejected")
	}
}

const taggedWG = `{"log":{"disabled":true},"endpoints":[{"type":"wireguard","tag":"wg","address":["10.0.0.2/32"],
"private_key":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=","peers":[
{"tag":"A","address":"192.0.2.1","port":51820,"public_key":"BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBA="},
{"tag":"B","address":"192.0.2.2","port":51821,"public_key":"CCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCA="}]}],
"outbounds":[{"tag":"g","type":"%s","outbounds":[{"tag":"wg","peer":"A"},{"tag":"wg","peer":"B"}]}],"route":{"final":{"tag":"wg","peer":"B"}}}`

func TestBeta5GroupBinding(t *testing.T) {
	for _, kind := range []string{"selector", "urltest", "loadbalance"} {
		t.Run(kind, func(t *testing.T) {
			t.Parallel()
			ctx, o, err := parseCandidate(fmt.Sprintf(taggedWG, kind))
			if err != nil {
				t.Fatal(err)
			}
			sanitizeOutboundsWithEndpoints(o.Outbounds, o.Endpoints)
			core, err := box.New(box.Options{Options: *o, Context: ctx})
			if err != nil {
				t.Fatal(err)
			}
			defer core.Close()
			m := core.Outbound()
			group, ok := m.Outbound("g")
			if !ok {
				t.Fatal("group missing")
			}
			tags := group.(adapter.OutboundGroup).All()
			if len(tags) != 2 || tags[0] == tags[1] || tags[0] != "wg" || tags[1] != m.Default().Tag() {
				t.Fatalf("R2.3/R3.5: incorrect binding %v", tags)
			}
			for i, tag := range tags {
				if group.Dependencies()[i] != tag {
					t.Fatal("different group dependency")
				}
				if _, ok := m.Outbound(tag); !ok {
					t.Fatal("bound member missing")
				}
			}
		})
	}
}

func TestBeta5PeerConflicts(t *testing.T) {
	valid := fmt.Sprintf(taggedWG, "selector")
	for _, c := range []struct{ name, old, replacement string }{
		{"detour_and_listener", `"address":["10.0.0.2/32"]`, `"address":["10.0.0.2/32"],"detour":"g","listen_port":19000`},
		{"mix", `"tag":"A"`, `"tag":"A","allowed_ips":["10.0.0.0/8"]`},
		{"blank", `"tag":"B"`, `"tag":""`},
		{"duplicate", `"tag":"B"`, `"tag":"A"`},
		{"missing", `"peer":"B"`, `"peer":"C"`},
		{"empty_ips", `"tag":"A"`, `"allowed_ips":[]`},
		{"first_alias", `{"tag":"wg","peer":"B"}`, `"wg"`},
		{"repeat", `"peer":"B"`, `"peer":"A"`},
	} {
		t.Run(c.name, func(t *testing.T) {
			raw := strings.Replace(valid, c.old, c.replacement, 1)
			if raw == valid {
				t.Fatal("unchanged test input")
			}
			ctx, o, err := parseCandidate(raw)
			if err != nil {
				t.Logf("rejected before binding: %v", err)
				return
			}
			instance, err := box.New(box.Options{Options: *o, Context: ctx})
			if err == nil {
				instance.Close()
				t.Fatal("invalid peer candidate accepted")
			}
			t.Logf("rejected while binding: %v", err)
		})
	}
}
