package libcore

import (
	"context"
	"net/netip"
	"os"
	"path/filepath"
	"testing"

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
			Final: "proxy",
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
								Outbound: "direct",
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
								Outbound: "ai-node",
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
