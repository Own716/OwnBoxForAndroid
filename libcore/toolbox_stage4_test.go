package libcore

import (
	"context"
	"net/netip"
	"os"
	"path/filepath"
	"testing"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/common/srs"
	C "github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing/common"
	"github.com/sagernet/sing/common/json/badoption"
)

func TestStage4RouteTraceMatchesRuleOrderAndSRS(t *testing.T) {
	tmpDir := t.TempDir()
	srsPath := filepath.Join(tmpDir, "custom-ai.srs")
	f, err := os.Create(srsPath)
	if err != nil {
		t.Fatalf("create srs: %v", err)
	}
	err = srs.Write(f, option.PlainRuleSet{
		Rules: []option.HeadlessRule{
			{
				Type: C.RuleTypeDefault,
				DefaultOptions: option.DefaultHeadlessRule{
					DomainSuffix: []string{"openai.com"},
				},
			},
			{
				Type: C.RuleTypeDefault,
				DefaultOptions: option.DefaultHeadlessRule{
					IPCIDR: []*badoption.Prefixable{common.Ptr(badoption.Prefixable(netip.MustParsePrefix("203.0.113.0/24")))},
				},
			},
		},
	}, C.RuleSetVersionCurrent)
	_ = f.Close()
	if err != nil {
		t.Fatalf("write srs: %v", err)
	}

	b := &BoxInstance{
		routeOptions: &option.RouteOptions{
			Final: option.OutboundReference{Tag: "proxy"},
			Rules: []option.Rule{
				{
					Type: C.RuleTypeDefault,
					DefaultOptions: option.DefaultRule{
						RawDefaultRule: option.RawDefaultRule{
							DomainSuffix: []string{"cn.example"},
						},
						RuleAction: option.RuleAction{
							Action: C.RuleActionTypeRoute,
							RouteOptions: option.RouteActionOptions{
								Outbound: option.OutboundReference{Tag: "direct"},
							},
						},
					},
				},
				{
					Type: C.RuleTypeDefault,
					DefaultOptions: option.DefaultRule{
						RawDefaultRule: option.RawDefaultRule{
							RuleSet: []string{"custom-ai"},
						},
						RuleAction: option.RuleAction{
							Action: C.RuleActionTypeRoute,
							RouteOptions: option.RouteActionOptions{
								Outbound: option.OutboundReference{Tag: "ai-node"},
							},
						},
					},
				},
			},
		},
		ruleSetPaths: map[string]string{
			"custom-ai": srsPath,
		},
	}

	r1 := b.runRouteTrace(context.Background(), routeTraceParams{Target: "api.openai.com", Network: "tcp", Port: 443})
	if r1.Error != "" {
		t.Fatalf("unexpected error: %s", r1.Error)
	}
	if r1.Matched == nil || r1.FinalOutbound != "ai-node" {
		t.Fatalf("expected ai-node match, got %+v", r1)
	}

	rIp := b.runRouteTrace(context.Background(), routeTraceParams{Target: "203.0.113.5", Network: "tcp", Port: 443})
	if rIp.Matched == nil || rIp.FinalOutbound != "ai-node" {
		t.Fatalf("expected ip cidr srs match ai-node, got %+v", rIp)
	}

	r2 := b.runRouteTrace(context.Background(), routeTraceParams{Target: "unmatched.org", Network: "tcp", Port: 443})
	if !r2.FinalFallback || r2.FinalOutbound != "proxy" {
		t.Fatalf("expected final fallback proxy, got %+v", r2)
	}
}

func TestStage4DNSTraceAndRuleSetLookup(t *testing.T) {
	tmpDir := t.TempDir()
	srsDir := filepath.Join(tmpDir, "srs")
	if err := os.MkdirAll(srsDir, 0o755); err != nil {
		t.Fatalf("mkdir srs: %v", err)
	}
	srsPath := filepath.Join(srsDir, "geosite-github.srs")
	f, err := os.Create(srsPath)
	if err != nil {
		t.Fatalf("create srs: %v", err)
	}
	err = srs.Write(f, option.PlainRuleSet{
		Rules: []option.HeadlessRule{
			{
				Type: C.RuleTypeDefault,
				DefaultOptions: option.DefaultHeadlessRule{
					DomainSuffix: []string{"github.com"},
				},
			},
		},
	}, C.RuleSetVersionCurrent)
	_ = f.Close()
	if err != nil {
		t.Fatalf("write srs: %v", err)
	}

	origExternal := externalAssetsPath
	externalAssetsPath = tmpDir
	defer func() { externalAssetsPath = origExternal }()

	b := &BoxInstance{
		dnsOptions: &option.DNSOptions{
			RawDNSOptions: option.RawDNSOptions{
				Servers: []option.DNSServerOptions{
					{Tag: "remote", Type: "https"},
					{Tag: "local", Type: "local"},
				},
				Final: "remote",
				Rules: []option.DNSRule{
					{
						Type: C.RuleTypeDefault,
						DefaultOptions: option.DefaultDNSRule{
							RawDefaultDNSRule: option.RawDefaultDNSRule{
								DomainSuffix: []string{"cn.test"},
							},
							DNSRuleAction: option.DNSRuleAction{
								Action: C.RuleActionTypeRoute,
								RouteOptions: option.DNSRouteActionOptions{
									Server: "local",
								},
							},
						},
					},
				},
			},
		},
		ruleSetPaths: map[string]string{
			"geosite-github": srsPath,
		},
	}

	dnsRes := b.runDNSTrace(context.Background(), "www.cn.test")
	if dnsRes.Error != "" || dnsRes.MatchedServer != "local" {
		t.Fatalf("expected local dns server, got %+v", dnsRes)
	}

	lookupRes := runLookupRuleSets(b, "api.github.com", false)
	if lookupRes.Error != "" || len(lookupRes.Matches) == 0 {
		t.Fatalf("expected geosite-github match, got %+v", lookupRes)
	}
	if lookupRes.Matches[0].Name != "geosite-github" || !lookupRes.Matches[0].Referenced {
		t.Fatalf("unexpected match item: %+v", lookupRes.Matches[0])
	}
}

func TestStage4RouteTraceResolvesParameterizedOutboundReferences(t *testing.T) {
	const config = `{
  "log": { "disabled": true },
  "endpoints": [
    {
      "type": "wireguard",
      "tag": "wireguard-main",
      "address": ["10.0.0.2/32", "fd00::2/128"],
      "private_key": "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=",
      "peers": [
        {
          "tag": "peer-a",
          "address": "198.51.100.10",
          "port": 51820,
          "public_key": "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB="
        },
        {
          "tag": "peer-b",
          "address": "198.51.100.20",
          "port": 51820,
          "public_key": "CCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCC="
        }
      ]
    }
  ],
  "outbounds": [
    { "type": "direct", "tag": "direct" }
  ],
  "route": {
    "rules": [
      {
        "domain_suffix": ["rule.example"],
        "action": "route",
        "outbound": { "tag": "wireguard-main", "peer": "peer-b" }
      }
    ],
    "final": { "tag": "wireguard-main", "peer": "peer-b" }
  }
}`
	instance, err := checkConfig(config)
	if err != nil {
		t.Fatalf("checkConfig failed: %v", err)
	}
	defer instance.Close()

	b := &BoxInstance{
		Box: instance,
		routeOptions: &option.RouteOptions{
			Final: option.OutboundReference{Tag: "wireguard-main", Parameters: []byte(`{"peer":"peer-b"}`)},
			Rules: []option.Rule{
				{
					Type: C.RuleTypeDefault,
					DefaultOptions: option.DefaultRule{
						RawDefaultRule: option.RawDefaultRule{
							DomainSuffix: []string{"rule.example"},
						},
						RuleAction: option.RuleAction{
							Action: C.RuleActionTypeRoute,
							RouteOptions: option.RouteActionOptions{
								Outbound: option.OutboundReference{Tag: "wireguard-main", Parameters: []byte(`{"peer":"peer-b"}`)},
							},
						},
					},
				},
			},
		},
	}

	const wantTag = "wireguard-main[peer=peer-b]"
	rRule := b.runRouteTrace(context.Background(), routeTraceParams{Target: "api.rule.example", Network: "tcp", Port: 443})
	if rRule.Matched == nil || rRule.Matched.Outbound != wantTag || rRule.FinalOutbound != wantTag {
		t.Fatalf("expected rule trace outbound %q, got matched=%+v final=%q", wantTag, rRule.Matched, rRule.FinalOutbound)
	}
	rFinal := b.runRouteTrace(context.Background(), routeTraceParams{Target: "unmatched.example", Network: "tcp", Port: 443})
	if !rFinal.FinalFallback || rFinal.FinalOutbound != wantTag {
		t.Fatalf("expected final trace outbound %q, got %+v", wantTag, rFinal)
	}
}

type fakeRouteTraceDNSRouter struct {
	adapter.DNSRouter
	lookupFn func(ctx context.Context, domain string, options adapter.DNSQueryOptions) ([]netip.Addr, error)
}

func (f *fakeRouteTraceDNSRouter) Lookup(ctx context.Context, domain string, options adapter.DNSQueryOptions) ([]netip.Addr, error) {
	return f.lookupFn(ctx, domain, options)
}

func TestStage4RouteTraceFakeIPAndResolve(t *testing.T) {
	geoipRule := option.Rule{
		Type: C.RuleTypeDefault,
		DefaultOptions: option.DefaultRule{
			RawDefaultRule: option.RawDefaultRule{
				RuleSet: []string{"geoip-cn"},
			},
			RuleAction: option.RuleAction{
				Action: C.RuleActionTypeRoute,
				RouteOptions: option.RouteActionOptions{
					Outbound: option.OutboundReference{Tag: "bypass"},
				},
			},
		},
	}
	geositeRule := option.Rule{
		Type: C.RuleTypeDefault,
		DefaultOptions: option.DefaultRule{
			RawDefaultRule: option.RawDefaultRule{
				RuleSet: []string{"geosite-cn"},
			},
			RuleAction: option.RuleAction{
				Action: C.RuleActionTypeRoute,
				RouteOptions: option.RouteActionOptions{
					Outbound: option.OutboundReference{Tag: "bypass"},
				},
			},
		},
	}
	resolveRule := option.Rule{
		Type: C.RuleTypeDefault,
		DefaultOptions: option.DefaultRule{
			RuleAction: option.RuleAction{
				Action: C.RuleActionTypeResolve,
				ResolveOptions: option.RouteActionResolve{
					RouteOnly: true,
				},
			},
		},
	}

	inlineSets := map[string]option.PlainRuleSet{
		"geosite-cn": {
			Rules: []option.HeadlessRule{
				{
					Type: C.RuleTypeDefault,
					DefaultOptions: option.DefaultHeadlessRule{
						DomainSuffix: []string{"a.example"},
					},
				},
			},
		},
		"geoip-cn": {
			Rules: []option.HeadlessRule{
				{
					Type: C.RuleTypeDefault,
					DefaultOptions: option.DefaultHeadlessRule{
						IPCIDR: []*badoption.Prefixable{common.Ptr(badoption.Prefixable(netip.MustParsePrefix("223.5.5.0/24")))},
					},
				},
			},
		},
	}
	dnsStub := &fakeRouteTraceDNSRouter{
		lookupFn: func(ctx context.Context, domain string, options adapter.DNSQueryOptions) ([]netip.Addr, error) {
			if domain == "www.c.example" {
				return []netip.Addr{netip.MustParseAddr("223.5.5.5")}, nil
			}
			return nil, nil
		},
	}
	fakeDNS := &option.DNSOptions{
		RawDNSOptions: option.RawDNSOptions{
			Servers: []option.DNSServerOptions{
				{Tag: "dns-remote", Type: "https"},
				{Tag: "dns-fake", Type: C.DNSTypeFakeIP},
			},
		},
	}

	// 1. FakeIP active without resolve rule: geoip-cn must be skipped with "no-ip" and fall back to proxy.
	bNoResolve := &BoxInstance{
		dnsRouter:      dnsStub,
		dnsOptions:     fakeDNS,
		inlineRuleSets: inlineSets,
		routeOptions: &option.RouteOptions{
			Final: option.OutboundReference{Tag: "proxy"},
			Rules: []option.Rule{geositeRule, geoipRule},
		},
	}
	rNoResolve := bNoResolve.runRouteTrace(context.Background(), routeTraceParams{Target: "www.c.example", Network: "tcp", Port: 443})
	if !rNoResolve.FinalFallback || rNoResolve.FinalOutbound != "proxy" {
		t.Fatalf("expected fallback to proxy under FakeIP without resolve, got %+v", rNoResolve)
	}
	if len(rNoResolve.ResolvedIPs) != 0 {
		t.Fatalf("expected no pre-resolution under FakeIP without resolve, got %v", rNoResolve.ResolvedIPs)
	}
	if len(rNoResolve.Steps) < 2 || rNoResolve.Steps[1].Skipped != "no-ip" {
		t.Fatalf("expected geoip-cn step skipped with no-ip, got %+v", rNoResolve.Steps)
	}

	// 2. FakeIP active with unconditional resolve rule before geoip-cn: resolves at resolve step, then hits geoip-cn -> bypass.
	bWithResolve := &BoxInstance{
		dnsRouter:      dnsStub,
		dnsOptions:     fakeDNS,
		inlineRuleSets: inlineSets,
		routeOptions: &option.RouteOptions{
			Final: option.OutboundReference{Tag: "proxy"},
			Rules: []option.Rule{geositeRule, resolveRule, geoipRule},
		},
	}
	rWithResolve := bWithResolve.runRouteTrace(context.Background(), routeTraceParams{Target: "www.c.example", Network: "tcp", Port: 443})
	if rWithResolve.Matched == nil || rWithResolve.Matched.Index != 2 || rWithResolve.FinalOutbound != "bypass" {
		t.Fatalf("expected geoip-cn bypass after resolve under FakeIP, got %+v", rWithResolve)
	}
	if len(rWithResolve.ResolvedIPs) != 1 || rWithResolve.ResolvedIPs[0] != "223.5.5.5" {
		t.Fatalf("expected resolved IP 223.5.5.5, got %v", rWithResolve.ResolvedIPs)
	}
	if rWithResolve.Steps[1].Type != "resolve" || rWithResolve.Steps[1].Skipped != "non-terminal:resolve" {
		t.Fatalf("expected resolve step recorded cleanly, got %+v", rWithResolve.Steps[1])
	}

	// 3. Without FakeIP: pre-resolves domain and matches geoip-cn -> bypass.
	bNoFake := &BoxInstance{
		dnsRouter: dnsStub,
		dnsOptions: &option.DNSOptions{
			RawDNSOptions: option.RawDNSOptions{
				Servers: []option.DNSServerOptions{
					{Tag: "dns-remote", Type: "https"},
				},
			},
		},
		inlineRuleSets: inlineSets,
		routeOptions: &option.RouteOptions{
			Final: option.OutboundReference{Tag: "proxy"},
			Rules: []option.Rule{geositeRule, geoipRule},
		},
	}
	rNoFake := bNoFake.runRouteTrace(context.Background(), routeTraceParams{Target: "www.c.example", Network: "tcp", Port: 443})
	if rNoFake.Matched == nil || rNoFake.Matched.Index != 1 || rNoFake.FinalOutbound != "bypass" {
		t.Fatalf("expected geoip-cn bypass without FakeIP, got %+v", rNoFake)
	}

	t.Run("scoped resolve respects domain and order", func(t *testing.T) {
		scoped := resolveRule
		scoped.DefaultOptions.Domain = []string{"www.a.example", "www.c.example"}
		scoped.DefaultOptions.ResolveOptions.Strategy = option.DomainStrategy(C.DomainStrategyIPv4Only)
		lookups := 0
		b := &BoxInstance{
			dnsOptions:     fakeDNS,
			inlineRuleSets: inlineSets,
			dnsRouter: &fakeRouteTraceDNSRouter{
				lookupFn: func(ctx context.Context, domain string, opts adapter.DNSQueryOptions) ([]netip.Addr, error) {
					lookups++
					if domain != "www.c.example" || opts.Strategy != C.DomainStrategyIPv4Only {
						t.Fatalf("unexpected lookup: %s, strategy=%v", domain, opts.Strategy)
					}
					return []netip.Addr{netip.MustParseAddr("223.5.5.5")}, nil
				},
			},
			routeOptions: &option.RouteOptions{
				Final: option.OutboundReference{Tag: "proxy"},
				Rules: []option.Rule{geositeRule, scoped, geoipRule},
			},
		}
		for _, tc := range []struct{ host, want string }{
			{"www.a.example", "bypass"}, // Already routed by the domain rule.
			{"other.example", "proxy"},  // Outside the manual resolve rule.
			{"223.5.5.5", "bypass"},    // Literal IP needs no DNS lookup.
			{"www.c.example", "bypass"},
		} {
			r := b.runRouteTrace(context.Background(), routeTraceParams{Target: tc.host})
			if r.Error != "" || r.FinalOutbound != tc.want {
				t.Fatalf("%s: want %s, got %+v", tc.host, tc.want, r)
			}
		}
		if lookups != 1 {
			t.Fatalf("want exactly one explicit DNS lookup, got %d", lookups)
		}
	})
}

func TestRouteTraceResolveFailureDoesNotGuessOutbound(t *testing.T) {
	for _, tc := range []struct {
		name     string
		explicit bool
		err      error
	}{
		{"initial lookup failed", false, context.DeadlineExceeded},
		{"explicit lookup failed", true, context.DeadlineExceeded},
		{"explicit lookup returned no IP", true, nil},
	} {
		t.Run(tc.name, func(t *testing.T) {
			b := &BoxInstance{
				dnsRouter: &fakeRouteTraceDNSRouter{
					lookupFn: func(context.Context, string, adapter.DNSQueryOptions) ([]netip.Addr, error) {
						return nil, tc.err
					},
				},
				routeOptions: &option.RouteOptions{Final: option.OutboundReference{Tag: "proxy"}},
			}
			if tc.explicit {
				b.dnsOptions = &option.DNSOptions{RawDNSOptions: option.RawDNSOptions{
					Servers: []option.DNSServerOptions{{Tag: "dns-fake", Type: C.DNSTypeFakeIP}},
				}}
				b.routeOptions.Rules = []option.Rule{{
					Type: C.RuleTypeDefault,
					DefaultOptions: option.DefaultRule{
						RuleAction: option.RuleAction{Action: C.RuleActionTypeResolve},
					},
				}}
			}
			r := b.runRouteTrace(context.Background(), routeTraceParams{Target: "unresolved.example"})
			if r.Error != "resolve_failed" || r.ResolveError == "" || r.Matched != nil ||
				r.FinalFallback || r.FinalOutbound != "" || len(r.Chains) != 0 {
				t.Fatalf("DNS failure must not report a route: %+v", r)
			}
		})
	}
}
