package libcore

import (
	"strings"
	"testing"

	"libcore/protocol/autoselect"
	"libcore/protocol/juicity"
	"libcore/protocol/loadbalance"
	"libcore/protocol/mieru"
	"libcore/protocol/urltest"

	"github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/option"
)

func TestSanitizeOutbounds(t *testing.T) {
	outbounds := []option.Outbound{
		{
			Type: "anytls",
			Options: &option.AnyTLSOutboundOptions{
				DialerOptions: option.DialerOptions{
					AbstractDialerOptions: option.AbstractDialerOptions{
						TCPFastOpen: true,
					},
				},
			},
		},
		{
			Type: "hysteria2",
			Options: &option.Hysteria2OutboundOptions{
				Obfs: &option.Hysteria2Obfs{
					Type:     "salamander",
					Password: "",
				},
			},
		},
		{
			Type: "tuic",
			Options: &option.TUICOutboundOptions{
				UDPOverStream: true,
				UDPRelayMode:  "native",
			},
		},
		{
			Type: "wireguard",
			Options: &option.WireGuardEndpointOptions{
				ListenPort: 12345,
				DialerOptions: option.DialerOptions{
					Detour: option.OutboundReference{Tag: "some-tag"},
				},
			},
		},
		{
			Type: "snell",
			Options: &option.SnellOutboundOptions{
				Version: 0,
			},
		},
		{
			Type: "naive",
			Options: &option.NaiveOutboundOptions{
				DialerOptions: option.DialerOptions{
					AbstractDialerOptions: option.AbstractDialerOptions{
						TCPFastOpen: true,
					},
				},
				OutboundTLSOptionsContainer: option.OutboundTLSOptionsContainer{
					TLS: &option.OutboundTLSOptions{
						Enabled:    true,
						Insecure:   true,
						DisableSNI: true,
					},
				},
			},
		},
		{
			Type: "direct",
			Options: &option.DirectOutboundOptions{
				DialerOptions: option.DialerOptions{
					Detour: option.OutboundReference{Tag: "invalid-detour"},
				},
			},
		},
		{
			Type: "shadowtls",
			Options: &option.ShadowTLSOutboundOptions{
				Version: 0,
			},
		},
		{
			Type: "juicity",
			Options: &juicity.JuicityOutboundOptions{},
		},
		{
			Type: "mieru",
			Options: &mieru.MieruOutboundOptions{
				Transport: "UDP",
			},
		},
		{
			Type: "selector",
			Options: &option.SelectorOutboundOptions{
				Outbounds: []option.OutboundReference{
					{Tag: "tag1"},
					{Tag: "tag2"},
					{Tag: "tag1"},
					{Tag: "tag3"},
					{Tag: "tag2"},
				},
				Default: option.OutboundReference{Tag: "non-existent-tag"},
			},
		},
		{
			Type: "urltest",
			Options: &option.URLTestOutboundOptions{
				Outbounds: []option.OutboundReference{
					{Tag: "t1"},
					{Tag: "t1"},
					{Tag: "t2"},
				},
			},
		},
		{
			Type: "loadbalance",
			Options: &loadbalance.LoadBalanceOptions{
				URLTestOutboundOptions: option.URLTestOutboundOptions{
					Outbounds: []option.OutboundReference{
						{Tag: "lb1"},
						{Tag: "lb2"},
						{Tag: "lb1"},
					},
				},
			},
		},
	}

	sanitizeOutbounds(outbounds)

	// Verify AnyTLS TFO disabled
	anyOpt := outbounds[0].Options.(*option.AnyTLSOutboundOptions)
	if anyOpt.TCPFastOpen {
		t.Errorf("expected anytls TCPFastOpen to be false, got true")
	}

	// Verify Hysteria2 empty obfs removed and UDP/QUIC network strategy locked to default
	hy2Opt := outbounds[1].Options.(*option.Hysteria2OutboundOptions)
	if hy2Opt.Obfs != nil {
		t.Errorf("expected hysteria2 empty password obfs to be nil, got %+v", hy2Opt.Obfs)
	}
	if hy2Opt.NetworkStrategy == nil || *hy2Opt.NetworkStrategy != option.NetworkStrategy(constant.NetworkStrategyDefault) {
		t.Errorf("expected hysteria2 NetworkStrategy to default to default, got %+v", hy2Opt.NetworkStrategy)
	}

	// Verify TUIC stream/relay conflict resolved and network strategy locked to default
	tuicOpt := outbounds[2].Options.(*option.TUICOutboundOptions)
	if tuicOpt.UDPOverStream {
		t.Errorf("expected tuic UDPOverStream to be false when UDPRelayMode is set")
	}
	if tuicOpt.NetworkStrategy == nil || *tuicOpt.NetworkStrategy != option.NetworkStrategy(constant.NetworkStrategyDefault) {
		t.Errorf("expected tuic NetworkStrategy to default to default, got %+v", tuicOpt.NetworkStrategy)
	}

	// Verify WireGuard detour/listen_port conflict resolved
	wgOpt := outbounds[3].Options.(*option.WireGuardEndpointOptions)
	if wgOpt.ListenPort != 0 {
		t.Errorf("expected wireguard ListenPort to be 0 when Detour is set, got %d", wgOpt.ListenPort)
	}

	// Verify Snell missing version defaulted to 4
	snellOpt := outbounds[4].Options.(*option.SnellOutboundOptions)
	if snellOpt.Version != 4 {
		t.Errorf("expected snell Version to default to 4, got %d", snellOpt.Version)
	}

	// Verify Naive TFO and insecure/disable_sni cleared
	naiveOpt := outbounds[5].Options.(*option.NaiveOutboundOptions)
	if naiveOpt.TCPFastOpen {
		t.Errorf("expected naive TCPFastOpen to be false")
	}
	if naiveOpt.TLS.Insecure || naiveOpt.TLS.DisableSNI {
		t.Errorf("expected naive TLS Insecure and DisableSNI to be false")
	}

	// Verify Direct Detour cleared
	dirOpt := outbounds[6].Options.(*option.DirectOutboundOptions)
	if dirOpt.Detour.Tag != "" {
		t.Errorf("expected direct Detour to be empty, got %s", dirOpt.Detour.Tag)
	}

	// Verify ShadowTLS TLS enabled and version defaulted
	stOpt := outbounds[7].Options.(*option.ShadowTLSOutboundOptions)
	if stOpt.TLS == nil || !stOpt.TLS.Enabled || stOpt.Version != 3 {
		t.Errorf("expected shadowtls TLS enabled and version 3, got %+v", stOpt)
	}

	// Verify Juicity TLS enabled and network strategy locked to default
	jOpt := outbounds[8].Options.(*juicity.JuicityOutboundOptions)
	if jOpt.TLS == nil || !jOpt.TLS.Enabled {
		t.Errorf("expected juicity TLS enabled, got %+v", jOpt)
	}
	if jOpt.NetworkStrategy == nil || *jOpt.NetworkStrategy != option.NetworkStrategy(constant.NetworkStrategyDefault) {
		t.Errorf("expected juicity NetworkStrategy to default to default, got %+v", jOpt.NetworkStrategy)
	}

	// Verify Mieru UDP network strategy locked to default
	mOpt := outbounds[9].Options.(*mieru.MieruOutboundOptions)
	if mOpt.NetworkStrategy == nil || *mOpt.NetworkStrategy != option.NetworkStrategy(constant.NetworkStrategyDefault) {
		t.Errorf("expected mieru UDP NetworkStrategy to default to default, got %+v", mOpt.NetworkStrategy)
	}

	// Verify Selector deduplicated and non-existent default cleared
	selOpt := outbounds[10].Options.(*option.SelectorOutboundOptions)
	if len(selOpt.Outbounds) != 3 || selOpt.Default.Tag != "" {
		t.Errorf("expected selector 3 unique tags and empty default, got len=%d default=%+v", len(selOpt.Outbounds), selOpt.Default)
	}

	// Verify URLTest deduplicated
	urlOpt := outbounds[11].Options.(*option.URLTestOutboundOptions)
	if len(urlOpt.Outbounds) != 2 {
		t.Errorf("expected urltest 2 unique tags, got len=%d", len(urlOpt.Outbounds))
	}

	// Verify LoadBalance deduplicated
	lbOpt := outbounds[12].Options.(*loadbalance.LoadBalanceOptions)
	if len(lbOpt.Outbounds) != 2 {
		t.Errorf("expected loadbalance 2 unique tags, got len=%d", len(lbOpt.Outbounds))
	}

	// Test sanitizeTunStack for gvisor, mixed, system
	cfg := `{"inbounds":[{"type":"tun","stack":"system"},{"type":"tun","stack":"gvisor"},{"type":"tun","stack":"mixed"}]}`
	cleanCfg := strings.ReplaceAll(sanitizeTunStack(cfg), `"stack": "go"`, `"stack":"go"`)
	if cleanCfg != `{"inbounds":[{"type":"tun","stack":"go"},{"type":"tun","stack":"go"},{"type":"tun","stack":"go"}]}` {
		t.Errorf("unexpected sanitizeTunStack output: %s", cleanCfg)
	}
}

func TestSanitizeOutboundsPreservesDistinctParameterizedRefs(t *testing.T) {
	jp := option.OutboundReference{Tag: " wg ", Parameters: []byte(`{"peer":"jp"}`)}
	jpDup := option.OutboundReference{Tag: "wg", Parameters: []byte(` {"peer":"jp"} `)}
	us := option.OutboundReference{Tag: "wg", Parameters: []byte(`{"peer":"us"}`)}
	hk := option.OutboundReference{Tag: "wg", Parameters: []byte(`{"peer":"hk"}`)}

	selMatch := &option.SelectorOutboundOptions{
		Outbounds: []option.OutboundReference{jp, jpDup, us},
		Default:   option.OutboundReference{Tag: "wg", Parameters: []byte(`{"peer":"us"}`)},
	}
	selMismatch := &option.SelectorOutboundOptions{
		Outbounds: []option.OutboundReference{jp, us},
		Default:   hk,
	}
	outbounds := []option.Outbound{
		{Type: "selector", Options: selMatch},
		{Type: "selector", Options: selMismatch},
	}

	sanitizeOutbounds(outbounds)

	if len(selMatch.Outbounds) != 2 || selMatch.Outbounds[0].Tag != "wg" || string(selMatch.Outbounds[1].Parameters) != `{"peer":"us"}` {
		t.Fatalf("expected distinct parameterized refs preserved and duplicate removed, got %+v", selMatch.Outbounds)
	}
	if selMatch.Default.Tag != "wg" || string(selMatch.Default.Parameters) != `{"peer":"us"}` {
		t.Fatalf("expected matching parameterized default preserved, got %+v", selMatch.Default)
	}
	if selMismatch.Default.Tag != "" || len(selMismatch.Default.Parameters) != 0 {
		t.Fatalf("expected mismatched parameterized default cleared, got %+v", selMismatch.Default)
	}
}

func TestSanitizeOutboundsClearsNetworkStrategyWhenBindInterfaceSet(t *testing.T) {
	hybridStrategy := option.NetworkStrategy(constant.NetworkStrategyHybrid)
	outbounds := []option.Outbound{
		{
			Type: "hysteria2",
			Options: &option.Hysteria2OutboundOptions{
				DialerOptions: option.DialerOptions{
					AbstractDialerOptions: option.AbstractDialerOptions{
						BindInterface:   "wlan0",
						NetworkStrategy: &hybridStrategy,
					},
				},
			},
		},
	}

	sanitizeOutbounds(outbounds)

	hy2Opt := outbounds[0].Options.(*option.Hysteria2OutboundOptions)
	if hy2Opt.NetworkStrategy != nil {
		t.Errorf("expected NetworkStrategy to be cleared when BindInterface is set, got %+v", *hy2Opt.NetworkStrategy)
	}
}

func TestSanitizeConfigOptions(t *testing.T) {
	options := &option.Options{
		Inbounds: []option.Inbound{
			{
				Type: "tun",
				Tag:  "tun-in",
				Options: &option.TunInboundOptions{
					Stack: "go",
				},
			},
		},
		Endpoints: []option.Endpoint{
			{Type: "wireguard", Tag: "wg"},
		},
		Outbounds: []option.Outbound{
			{Type: "direct", Tag: "direct"},
			{Type: "vless", Tag: "proxy"},
		},
		DNS: &option.DNSOptions{
			RawDNSOptions: option.RawDNSOptions{
				Servers: []option.DNSServerOptions{
					{Type: "local", Tag: "local-dns"},
				},
				Final: "missing-dns",
				Rules: []option.DNSRule{
					{
						Type: constant.RuleTypeDefault,
						DefaultOptions: option.DefaultDNSRule{
							DNSRuleAction: option.DNSRuleAction{
								Action: constant.RuleActionTypeRoute,
								RouteOptions: option.DNSRouteActionOptions{
									Server: "local-dns",
								},
							},
						},
					},
					{
						Type: constant.RuleTypeDefault,
						DefaultOptions: option.DefaultDNSRule{
							DNSRuleAction: option.DNSRuleAction{
								Action: constant.RuleActionTypeEvaluate,
								EvaluateOptions: option.DNSEvaluateActionOptions{
									Server: "orphan-dns",
								},
							},
						},
					},
				},
			},
		},
		Route: &option.RouteOptions{
			Final: option.OutboundReference{Tag: "missing-outbound"},
			Rules: []option.Rule{
				{
					Type: constant.RuleTypeDefault,
					DefaultOptions: option.DefaultRule{
						RuleAction: option.RuleAction{
							Action: constant.RuleActionTypeRoute,
							RouteOptions: option.RouteActionOptions{
								Outbound: option.OutboundReference{Tag: "proxy"},
							},
						},
					},
				},
				{
					Type: constant.RuleTypeDefault,
					DefaultOptions: option.DefaultRule{
						RuleAction: option.RuleAction{
							Action: constant.RuleActionTypeRoute,
							RouteOptions: option.RouteActionOptions{
								Outbound: option.OutboundReference{Tag: "wg", Parameters: []byte(`{"peer":"jp"}`)},
							},
						},
					},
				},
				{
					Type: constant.RuleTypeDefault,
					DefaultOptions: option.DefaultRule{
						RuleAction: option.RuleAction{
							Action: constant.RuleActionTypeBypass,
							BypassOptions: option.RouteActionOptions{
								Outbound: option.OutboundReference{Tag: "orphan-out"},
							},
						},
					},
				},
				{
					Type: constant.RuleTypeLogical,
					LogicalOptions: option.LogicalRule{
						RuleAction: option.RuleAction{
							Action: constant.RuleActionTypeResolve,
							ResolveOptions: option.RouteActionResolve{
								Server: "orphan-dns",
							},
						},
					},
				},
			},
		},
	}

	sanitizeConfigOptions(options)

	tunOpt := options.Inbounds[0].Options.(*option.TunInboundOptions)
	if tunOpt.Stack != "" {
		t.Errorf("expected tun Stack to be cleared, got %q", tunOpt.Stack)
	}
	if options.DNS.Final != "" {
		t.Errorf("expected missing dns.final to be cleared, got %q", options.DNS.Final)
	}
	if len(options.DNS.Rules) != 1 || options.DNS.Rules[0].DefaultOptions.RouteOptions.Server != "local-dns" {
		t.Errorf("expected only valid DNS rule to remain, got %+v", options.DNS.Rules)
	}
	if options.Route.Final.Tag != "" {
		t.Errorf("expected missing route.final to be cleared, got %q", options.Route.Final.Tag)
	}
	if len(options.Route.Rules) != 2 ||
		options.Route.Rules[0].DefaultOptions.RouteOptions.Outbound.Tag != "proxy" ||
		options.Route.Rules[1].DefaultOptions.RouteOptions.Outbound.Tag != "wg" ||
		string(options.Route.Rules[1].DefaultOptions.RouteOptions.Outbound.Parameters) != `{"peer":"jp"}` {
		t.Errorf("expected only valid route rules (including parameterized wg ref) to remain, got %+v", options.Route.Rules)
	}

	// Verify parameterized route.final whose base tag exists is preserved
	options.Route.Final = option.OutboundReference{Tag: "wg", Parameters: []byte(`{"peer":"jp"}`)}
	sanitizeConfigOptions(options)
	if options.Route.Final.Tag != "wg" || string(options.Route.Final.Parameters) != `{"peer":"jp"}` {
		t.Errorf("expected valid parameterized route.final to be preserved, got %+v", options.Route.Final)
	}
}

func TestSanitizeOutboundsWithWireGuardPeer0AndGroups(t *testing.T) {
	endpoints := []option.Endpoint{
		{
			Type: constant.TypeWireGuard,
			Tag:  "wg",
			Options: &option.WireGuardEndpointOptions{
				Peers: []option.WireGuardPeer{
					{Tag: "peer-a", Address: "198.51.100.10", Port: 51820},
					{Tag: "peer-b", Address: "198.51.100.20", Port: 51820},
				},
			},
		},
	}

	plainWG := option.OutboundReference{Tag: "wg"}
	peerA := option.OutboundReference{Tag: "wg", Parameters: []byte(`{"peer":"peer-a"}`)}
	peerB := option.OutboundReference{Tag: "wg", Parameters: []byte(`{"peer":"peer-b"}`)}
	peerMissing := option.OutboundReference{Tag: "wg", Parameters: []byte(`{"peer":"peer-c"}`)}

	selPeer0Default := &option.SelectorOutboundOptions{
		Outbounds: []option.OutboundReference{plainWG, peerB},
		Default:   peerA,
	}
	selPlainDefault := &option.SelectorOutboundOptions{
		Outbounds: []option.OutboundReference{peerA, peerB},
		Default:   plainWG,
	}
	selDedup := &option.SelectorOutboundOptions{
		Outbounds: []option.OutboundReference{plainWG, peerA, peerB},
	}
	utDedup := &urltest.URLTestOptions{
		Outbounds: []option.OutboundReference{plainWG, peerA, peerB},
	}
	lbKeep := &loadbalance.LoadBalanceOptions{
		URLTestOutboundOptions: option.URLTestOutboundOptions{
			Outbounds: []option.OutboundReference{plainWG, peerA, peerB},
		},
		Default: peerB,
	}
	lbDrop := &loadbalance.LoadBalanceOptions{
		URLTestOutboundOptions: option.URLTestOutboundOptions{
			Outbounds: []option.OutboundReference{plainWG, peerB},
		},
		Default: peerMissing,
	}
	asDedup := &autoselect.AutoSelectOptions{
		Outbounds: []option.OutboundReference{plainWG, peerA, peerB},
	}

	outbounds := []option.Outbound{
		{Type: "selector", Tag: "sel1", Options: selPeer0Default},
		{Type: "selector", Tag: "sel2", Options: selPlainDefault},
		{Type: "selector", Tag: "sel3", Options: selDedup},
		{Type: "urltest", Tag: "ut", Options: utDedup},
		{Type: "loadbalance", Tag: "lb1", Options: lbKeep},
		{Type: "loadbalance", Tag: "lb2", Options: lbDrop},
		{Type: autoselect.TypeAutoSelect, Tag: "as", Options: asDedup},
	}

	sanitizeOutboundsWithEndpoints(outbounds, endpoints)

	if selPeer0Default.Default.Tag != "wg" || string(selPeer0Default.Default.Parameters) != `{"peer":"peer-a"}` {
		t.Fatalf("expected peer-0 default alias preserved when plain wg is a member, got %+v", selPeer0Default.Default)
	}
	if selPlainDefault.Default.Tag != "wg" || len(selPlainDefault.Default.Parameters) != 0 {
		t.Fatalf("expected plain wg default preserved when peer-0 ref is a member, got %+v", selPlainDefault.Default)
	}
	if len(selDedup.Outbounds) != 2 {
		t.Fatalf("expected selector to dedup plain wg and peer-a to 2 items, got %+v", selDedup.Outbounds)
	}
	if len(utDedup.Outbounds) != 2 {
		t.Fatalf("expected urltest to dedup plain wg and peer-a to 2 items, got %+v", utDedup.Outbounds)
	}
	if len(lbKeep.Outbounds) != 2 || lbKeep.Default.Tag != "wg" || string(lbKeep.Default.Parameters) != `{"peer":"peer-b"}` {
		t.Fatalf("expected loadbalance dedup to 2 items and keep matching default, got outbounds=%+v default=%+v", lbKeep.Outbounds, lbKeep.Default)
	}
	if lbDrop.Default.Tag != "" || len(lbDrop.Default.Parameters) != 0 {
		t.Fatalf("expected loadbalance stale parameterized default cleared, got %+v", lbDrop.Default)
	}
	if len(asDedup.Outbounds) != 2 {
		t.Fatalf("expected autoselect to dedup plain wg and peer-a to 2 items, got %+v", asDedup.Outbounds)
	}
}
