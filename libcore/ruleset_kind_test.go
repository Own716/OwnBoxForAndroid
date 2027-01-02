package libcore

import (
	"bytes"
	"context"
	"net/netip"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	box "github.com/sagernet/sing-box"
	"github.com/sagernet/sing-box/common/srs"
	C "github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing/common/json/badoption"
	"github.com/sagernet/sing/service"
)

func ipPrefix(s string) *badoption.Prefixable {
	p := badoption.Prefixable(netip.MustParsePrefix(s))
	return &p
}

func writeSRSFile(t *testing.T, path string, rules []option.HeadlessRule) []byte {
	t.Helper()
	var buf bytes.Buffer
	if err := srs.Write(&buf, option.PlainRuleSet{Rules: rules}, C.RuleSetVersionCurrent); err != nil {
		t.Fatal(err)
	}
	if err := os.MkdirAll(filepath.Dir(path), 0700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, buf.Bytes(), 0600); err != nil {
		t.Fatal(err)
	}
	return buf.Bytes()
}

func TestRuleSetKindClassification(t *testing.T) {
	ruleDirs(t)
	dir := t.TempDir()

	pureIPRules := []option.HeadlessRule{{
		Type: C.RuleTypeDefault,
		DefaultOptions: option.DefaultHeadlessRule{
			IPCIDR: badoption.Listable[*badoption.Prefixable]{ipPrefix("149.154.160.0/20"), ipPrefix("2001:67c:4e8::/48")},
		},
	}}
	pureDomainRules := []option.HeadlessRule{{
		Type: C.RuleTypeDefault,
		DefaultOptions: option.DefaultHeadlessRule{
			DomainSuffix: []string{"telegram.org"},
		},
	}}
	mixedRules := []option.HeadlessRule{
		pureDomainRules[0],
		pureIPRules[0],
	}
	logicalPureIP := []option.HeadlessRule{{
		Type: C.RuleTypeLogical,
		LogicalOptions: option.LogicalHeadlessRule{
			Mode:  C.LogicalTypeOr,
			Rules: pureIPRules,
		},
	}}
	logicalMixed := []option.HeadlessRule{{
		Type: C.RuleTypeLogical,
		LogicalOptions: option.LogicalHeadlessRule{
			Mode:  C.LogicalTypeOr,
			Rules: mixedRules,
		},
	}}

	// Binary .srs (SRS v2+ populates IPSet instead of IPCIDR on srs.Read).
	pureIPSrs := filepath.Join(dir, "opaque_a.srs")
	pureIPBytes := writeSRSFile(t, pureIPSrs, pureIPRules)
	// Sanity-check that srs.Read indeed yields IPSet != nil and IPCIDR == nil.
	f, err := os.Open(pureIPSrs)
	if err != nil {
		t.Fatal(err)
	}
	compat, err := srs.Read(f, false)
	_ = f.Close()
	if err != nil {
		t.Fatal(err)
	}
	upgraded, err := compat.Upgrade()
	if err != nil {
		t.Fatal(err)
	}
	if len(upgraded.Rules[0].DefaultOptions.IPCIDR) != 0 || upgraded.Rules[0].DefaultOptions.IPSet == nil {
		t.Fatalf("expected binary SRS v%d to decode into IPSet with empty IPCIDR", C.RuleSetVersionCurrent)
	}

	pureDomainSrs := filepath.Join(dir, "opaque_b.srs")
	writeSRSFile(t, pureDomainSrs, pureDomainRules)
	mixedSrs := filepath.Join(dir, "opaque_c.srs")
	writeSRSFile(t, mixedSrs, mixedRules)
	emptySrs := filepath.Join(dir, "opaque_empty.srs")
	writeSRSFile(t, emptySrs, nil)
	logicalPureIPSrs := filepath.Join(dir, "logical_ip.srs")
	writeSRSFile(t, logicalPureIPSrs, logicalPureIP)
	logicalMixedSrs := filepath.Join(dir, "logical_mixed.srs")
	writeSRSFile(t, logicalMixedSrs, logicalMixed)

	cases := []struct {
		name string
		path string
		want int32
	}{
		{"binary pure IP", pureIPSrs, RuleSetKindPureIP},
		{"binary pure domain", pureDomainSrs, RuleSetKindNonIPOrMixed},
		{"binary mixed", mixedSrs, RuleSetKindNonIPOrMixed},
		{"binary empty bootstrap", emptySrs, RuleSetKindUnknown},
		{"binary logical pure IP", logicalPureIPSrs, RuleSetKindPureIP},
		{"binary logical mixed", logicalMixedSrs, RuleSetKindNonIPOrMixed},
		{"missing file", filepath.Join(dir, "nonexistent.srs"), RuleSetKindUnknown},
	}
	for _, tc := range cases {
		if got := InspectRuleSetFileKind(tc.path); got != tc.want {
			t.Errorf("%s: got %d, want %d", tc.name, got, tc.want)
		}
	}

	// JSON source rule-sets.
	pureIPJson := filepath.Join(dir, "pure_ip.json")
	if err := os.WriteFile(pureIPJson, []byte(`{"version":3,"rules":[{"ip_cidr":["149.154.160.0/20"]}]}`), 0600); err != nil {
		t.Fatal(err)
	}
	mixedJson := filepath.Join(dir, "mixed.json")
	if err := os.WriteFile(mixedJson, []byte(`{"version":3,"rules":[{"domain_suffix":["t.me"],"ip_cidr":["149.154.160.0/20"]}]}`), 0600); err != nil {
		t.Fatal(err)
	}
	emptyJson := filepath.Join(dir, "empty.json")
	if err := os.WriteFile(emptyJson, []byte(`{"version":3,"rules":[]}`), 0600); err != nil {
		t.Fatal(err)
	}
	if got := InspectRuleSetFileKind(pureIPJson); got != RuleSetKindPureIP {
		t.Errorf("json pure IP: got %d, want %d", got, RuleSetKindPureIP)
	}
	if got := InspectRuleSetFileKind(mixedJson); got != RuleSetKindNonIPOrMixed {
		t.Errorf("json mixed: got %d, want %d", got, RuleSetKindNonIPOrMixed)
	}
	if got := InspectRuleSetFileKind(emptyJson); got != RuleSetKindUnknown {
		t.Errorf("json empty: got %d, want %d", got, RuleSetKindUnknown)
	}

	// Empty bootstrap placeholder transitions to PureIP after atomic writeRule overwrite.
	link := "https://example.org/opaque.srs"
	tag := "opaque-srs"
	remotePath := RemoteRulePath(tag, link)
	options := []option.RuleSet{{
		Tag:    []string{tag},
		Type:   C.RuleSetTypeRemote,
		Format: C.RuleSetFormatBinary,
		RemoteOptions: option.RemoteRuleSet{
			URL:         link,
			InitialPath: remotePath,
		},
	}}
	if _, err := prepareManagedRules(options); err != nil {
		t.Fatal(err)
	}
	if got := InspectRuleSetKind(tag, link); got != RuleSetKindUnknown {
		t.Fatalf("bootstrap placeholder: got %d, want Unknown", got)
	}
	if err := writeRule(context.Background(), remotePath, bytes.NewReader(pureIPBytes), time.Now(), true); err != nil {
		t.Fatal(err)
	}
	if got := InspectRuleSetKind(tag, link); got != RuleSetKindPureIP {
		t.Fatalf("after download overwrite: got %d, want PureIP", got)
	}
	// Absolute local path works too.
	if got := InspectRuleSetKind("local-opaque", "file://"+pureIPSrs); got != RuleSetKindPureIP {
		t.Fatalf("local file:// pure IP: got %d, want PureIP", got)
	}
}

func TestPrunePureIPRuleSetsFromDNSRulesEndToEnd(t *testing.T) {
	dir := t.TempDir()
	pureIPSrs := filepath.Join(dir, "tg_pure.srs")
	mixedSrs := filepath.Join(dir, "tg_mixed.srs")
	domainSrs := filepath.Join(dir, "tg_domain.srs")

	writeSRSFile(t, pureIPSrs, []option.HeadlessRule{{
		Type: C.RuleTypeDefault,
		DefaultOptions: option.DefaultHeadlessRule{
			IPCIDR: badoption.Listable[*badoption.Prefixable]{ipPrefix("149.154.160.0/20")},
		},
	}})
	writeSRSFile(t, mixedSrs, []option.HeadlessRule{
		{
			Type: C.RuleTypeDefault,
			DefaultOptions: option.DefaultHeadlessRule{
				DomainSuffix: []string{"t.me"},
			},
		},
		{
			Type: C.RuleTypeDefault,
			DefaultOptions: option.DefaultHeadlessRule{
				IPCIDR: badoption.Listable[*badoption.Prefixable]{ipPrefix("149.154.160.0/20")},
			},
		},
	})
	writeSRSFile(t, domainSrs, []option.HeadlessRule{{
		Type: C.RuleTypeDefault,
		DefaultOptions: option.DefaultHeadlessRule{
			DomainSuffix: []string{"telegram.org"},
		},
	}})

	buildOptions := func() (context.Context, option.Options) {
		ctx := box.Context(
			context.Background(),
			nekoboxAndroidInboundRegistry(),
			nekoboxAndroidOutboundRegistry(),
			nekoboxAndroidEndpointRegistry(),
			nekoboxAndroidDNSTransportRegistry(nil),
			nekoboxAndroidServiceRegistry(),
			nekoboxAndroidCertificateProviderRegistry(),
		)
		ctx = service.ContextWithDefaultRegistry(ctx)
		cfg := `{
			"dns": {
				"servers": [
					{"type": "local", "tag": "dns-direct"},
					{"type": "fakeip", "tag": "dns-fake", "inet4_range": "198.18.0.0/15"}
				],
				"rules": [
					{"query_type": ["HTTPS", "SVCB"], "action": "predefined"},
					{"query_type": ["A", "AAAA"], "rule_set": ["tg-pure"], "server": "dns-fake"},
					{"query_type": ["A", "AAAA"], "rule_set": ["tg-pure", "tg-domain"], "server": "dns-fake"},
					{"query_type": ["A", "AAAA"], "rule_set": ["tg-mixed"], "server": "dns-fake"},
					{"type": "logical", "mode": "and", "rules": [{"rule_set": ["tg-pure"]}, {"domain_suffix": ["example.com"]}], "server": "dns-fake"},
					{"type": "logical", "mode": "or", "rules": [{"rule_set": ["tg-pure"]}, {"rule_set": ["tg-domain"]}], "server": "dns-fake"}
				],
				"final": "dns-direct"
			},
			"outbounds": [{"type": "direct", "tag": "direct"}],
			"route": {
				"rule_set": [
					{"type": "local", "tag": "tg-pure", "format": "binary", "path": "` + filepath.ToSlash(pureIPSrs) + `"},
					{"type": "local", "tag": "tg-mixed", "format": "binary", "path": "` + filepath.ToSlash(mixedSrs) + `"},
					{"type": "local", "tag": "tg-domain", "format": "binary", "path": "` + filepath.ToSlash(domainSrs) + `"}
				],
				"rules": [
					{"rule_set": ["tg-pure"], "outbound": "direct"},
					{"rule_set": ["tg-mixed"], "outbound": "direct"}
				],
				"final": "direct"
			}
		}`
		var opts option.Options
		if err := opts.UnmarshalJSONContext(ctx, []byte(cfg)); err != nil {
			t.Fatalf("unmarshal config: %v", err)
		}
		return ctx, opts
	}

	// Confirm unpruned config reproduces the exact sing-box 1.14+ rejection.
	ctxRaw, optsRaw := buildOptions()
	rawBox, err := box.New(box.Options{Options: optsRaw, Context: ctxRaw})
	if err == nil {
		err = rawBox.Start()
		_ = rawBox.Close()
	}
	if err == nil || !strings.Contains(err.Error(), "Legacy Address Filter Fields") {
		t.Fatalf("expected unpruned config to fail with Legacy Address Filter Fields, got: %v", err)
	}

	// Pruned config must succeed, drop pure-IP DNS rule entirely, strip pure-IP from multi-set rule,
	// drop logical AND containing pure-IP, keep logical OR's domain branch, preserve mixed set in DNS,
	// and retain all rule_sets in route.rules.
	ctx, opts := buildOptions()
	prunePureIPRuleSetsFromDNSRules(&opts)

	if len(opts.DNS.Rules) != 4 {
		t.Fatalf("expected 4 DNS rules after pruning, got %d: %+v", len(opts.DNS.Rules), opts.DNS.Rules)
	}
	// Rule 0: HTTPS/SVCB predefined
	if opts.DNS.Rules[0].DefaultOptions.Action != "predefined" {
		t.Errorf("rule[0] unexpected: %+v", opts.DNS.Rules[0])
	}
	// Rule 1: originally [tg-pure, tg-domain] -> now [tg-domain] only
	if got := []string(opts.DNS.Rules[1].DefaultOptions.RuleSet); len(got) != 1 || got[0] != "tg-domain" {
		t.Errorf("rule[1] rule_set = %v, want [tg-domain]", got)
	}
	// Rule 2: mixed rule_set preserved in DNS
	if got := []string(opts.DNS.Rules[2].DefaultOptions.RuleSet); len(got) != 1 || got[0] != "tg-mixed" {
		t.Errorf("rule[2] rule_set = %v, want [tg-mixed]", got)
	}
	// Rule 3: logical OR preserved with only tg-domain sub-rule
	if opts.DNS.Rules[3].Type != C.RuleTypeLogical || len(opts.DNS.Rules[3].LogicalOptions.Rules) != 1 {
		t.Errorf("rule[3] logical OR unexpected: %+v", opts.DNS.Rules[3])
	}
	// All route.rules stay untouched
	if len(opts.Route.Rules) != 2 {
		t.Errorf("expected route.rules untouched (len=2), got %d", len(opts.Route.Rules))
	}

	prunedBox, err := box.New(box.Options{Options: opts, Context: ctx})
	if err != nil {
		t.Fatalf("pruned box.New failed: %v", err)
	}
	if err := prunedBox.Start(); err != nil {
		_ = prunedBox.Close()
		t.Fatalf("pruned box.Start failed: %v", err)
	}
	if err := prunedBox.Close(); err != nil {
		t.Fatalf("pruned box.Close failed: %v", err)
	}
}

func TestPTRRuleKeepsIPSetWhileOrdinaryQueriesArePruned(t *testing.T) {
	_, opts, err := parseCandidate(`{
		"dns":{"servers":[{"type":"local","tag":"local"}],"rules":[
			{"rule_set":"ips","query_type":"A","server":"local"},
			{"type":"logical","mode":"and","rules":[
				{"query_type":"PTR"},{"rule_set":"ips","ip_match_ptr":true}
			],"server":"local"}
		]},
		"route":{"rule_set":[{"type":"inline","tag":"ips","rules":[{"ip_cidr":["192.0.2.0/24","2001:db8::/32"]}]}]}
	}`)
	if err != nil {
		t.Fatal(err)
	}
	prunePureIPRuleSetsFromDNSRules(opts)
	if len(opts.DNS.Rules) != 1 || len(opts.DNS.Rules[0].LogicalOptions.Rules) != 2 {
		t.Fatalf("lost PTR rule or kept ordinary IP filter: %+v", opts.DNS.Rules)
	}
	ptr := opts.DNS.Rules[0].LogicalOptions.Rules[1].DefaultOptions
	if !ptr.IPMatchPTR || len(ptr.RuleSet) != 1 || ptr.RuleSet[0] != "ips" {
		t.Fatalf("changed PTR match: %+v", ptr)
	}
}
