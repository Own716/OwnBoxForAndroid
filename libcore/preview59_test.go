package libcore

import (
	"bytes"
	"context"
	"fmt"
	"testing"
	"time"

	C "github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/option"
)

func TestPublicRulesFollowMainProxy(t *testing.T) {
	ruleDirs(t)
	good := ruleBinary(t, "public.invalid")
	stamp := time.Now().Add(-12 * time.Second)
	prepare := func(peer string, changed int) []remoteRule {
		t.Helper()
		o := option.Options{Route: &option.RouteOptions{Final: option.OutboundReference{Tag: peer}}}
		for i := 0; i < 19; i++ {
			tag := fmt.Sprintf("rule-%d", i)
			link := "https://raw.githubusercontent.com/example/project/main/" + tag + ".srs"
			if changed == i {
				link = "https://raw.githubusercontent.com/example/project/other/" + tag + ".srs"
			}
			opt := option.RemoteRuleSet{URL: link, InitialPath: RemoteRulePath(tag, link)}
			opt.DownloadDetour.Tag = peer
			opt.UpdateInterval = 24 * 60 * 60 * 1e9
			o.Route.RuleSet = append(o.Route.RuleSet, option.RuleSet{
				Tag: []string{tag}, Type: C.RuleSetTypeRemote, Format: C.RuleSetFormatBinary, RemoteOptions: opt,
			})
		}
		m, err := prepareRuntimeRules(&o, fmt.Sprintf(`{"outbounds":[{"tag":%q}]}`, peer))
		if err != nil || len(m) != 19 {
			t.Fatalf("managed rules = %d, err = %v", len(m), err)
		}
		return m
	}
	for _, r := range prepare("A", -1) {
		if err := writeRule(context.Background(), r.path, bytes.NewReader(good), stamp, true); err != nil {
			t.Fatal(err)
		}
	}
	for _, changed := range []int{-1, 4} {
		misses := 0
		for i, r := range prepare("B", changed) {
			if r.detour != "B" || r.interval != 24*time.Hour {
				t.Fatal("download method or interval changed")
			}
			if time.Until(lastRuleUpdate(r.path).Add(r.interval)) <= 0 {
				misses++
				if i != changed {
					t.Fatalf("unexpected cache miss for %d", i)
				}
			} else if i == changed {
				t.Fatal("old URL reused")
			}
		}
		t.Logf("changed index %d: %d/19 due for refresh", changed, misses)
	}
}

func TestPublicRulesRespectDownloadPolicy(t *testing.T) {
	ruleDirs(t)
	const link = "https://raw.githubusercontent.com/example/project/main/a.srs"
	for _, url := range []string{link + "?token=abc", "https://user@raw.githubusercontent.com/o/r/main/a.srs",
		"http://raw.githubusercontent.com/o/r/main/a.srs", "https://raw.githubusercontent.com.example/o/r/main/a.srs",
		"https://private.example/a.srs", "https://raw.githubusercontent.com/o/r/main/../a.srs"} {
		if publicRuleURL(url) {
			t.Fatalf("not eligible: %q", url)
		}
	}
	prepare := func(peer, detour string, customTrust bool) string {
		t.Helper()
		o := option.Options{Route: &option.RouteOptions{Final: option.OutboundReference{Tag: peer}}}
		if customTrust {
			o.Certificate = &option.CertificateOptions{}
		}
		opt := option.RemoteRuleSet{URL: link, InitialPath: RemoteRulePath("item", link)}
		opt.DownloadDetour.Tag = detour
		o.Route.RuleSet = []option.RuleSet{{Tag: []string{"item"}, Type: C.RuleSetTypeRemote, Format: C.RuleSetFormatBinary, RemoteOptions: opt}}
		m, err := prepareRuntimeRules(&o, fmt.Sprintf(`{"outbounds":[{"tag":%q}]}`, peer))
		if err != nil || len(m) != 1 {
			t.Fatal(err)
		}
		return m[0].path
	}
	if prepare("A", "dedicated", false) == prepare("B", "dedicated", false) ||
		prepare("A", "A", true) == prepare("B", "B", true) ||
		prepare("A", "A", false) == prepare("A", "dedicated", false) {
		t.Fatal("custom download or trust policy leaked")
	}
}

func TestMasqueClientEndpoint(t *testing.T) {
	const config = `{"endpoints":[{"type":"masque-client","tag":"warp","server":"192.0.2.3","server_port":443,
		"version":3,"tls":{"enabled":true,"server_name":"example.org"},"on_demand":true,
		"address":["10.1.1.2/32"],"headers":{"Host":"cloudflareaccess.com:443","cf-connect-proto":"cf-connect-ip","User-Agent":""},
		"protocol":"cf-connect-ip","path":"/","http2_connect_mode":"plain","disable_capsule_context_id":true}],
		"outbounds":[{"type":"selector","tag":"proxy","outbounds":["warp"]}],"route":{"final":"proxy"}}`
	_, o, err := parseCandidate(config)
	if err != nil {
		t.Fatal(err)
	}
	client, ok := o.Endpoints[0].Options.(*option.MASQUEClientEndpointOptions)
	if !ok || client.ServerPort != 443 || client.Version != 3 || !client.OnDemand || client.TLS.ServerName != "example.org" {
		t.Fatal("client settings lost")
	}
	if client.Protocol != "cf-connect-ip" || client.HTTP2ConnectMode != "plain" || !client.DisableCapsuleContextID {
		t.Fatal("CONNECT-IP options lost")
	}
	if _, ok := nekoboxAndroidEndpointRegistry().CreateOptions(C.TypeMASQUEServer); ok {
		t.Fatal("server must not be enabled")
	}
	instance, err := checkConfig(config)
	if err != nil {
		t.Fatal(err)
	}
	defer instance.Close()
}
