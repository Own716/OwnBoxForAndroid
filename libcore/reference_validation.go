package libcore

import (
	"fmt"
	"net/netip"
	"strconv"
	"strings"

	"libcore/protocol/autoselect"
	"libcore/protocol/loadbalance"
	"libcore/protocol/urltest"

	C "github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/option"
)

func tagOrIndex(tag string, i int) string {
	if tag == "" {
		return strconv.Itoa(i)
	}
	return tag
}

func validateReferences(o *option.Options) error {
	peer0 := wireGuardPeer0Map(o.Endpoints)
	nodes := make(map[string]bool)
	dns := make(map[string]bool)
	deps := make(map[string][]string)
	sources := make(map[string]string)
	add := func(tag, path string) error {
		if nodes[tag] || strings.TrimSpace(tag) == "" {
			return fmt.Errorf("%s: duplicate or blank tag", path)
		}
		nodes[tag] = true
		sources[tag] = path
		return nil
	}
	for i, ep := range o.Endpoints {
		if err := add(tagOrIndex(ep.Tag, i), fmt.Sprintf("endpoints[%d]", i)); err != nil {
			return err
		}
	}
	for i, ob := range o.Outbounds {
		if err := add(tagOrIndex(ob.Tag, i), fmt.Sprintf("outbounds[%d]", i)); err != nil {
			return err
		}
	}
	if len(nodes) == 0 {
		nodes["direct"] = true
	}
	if o.DNS != nil {
		for i, s := range o.DNS.Servers {
			tag := tagOrIndex(s.Tag, i)
			if dns[tag] || strings.TrimSpace(tag) == "" {
				return fmt.Errorf("dns.servers[%d]: duplicate or blank tag", i)
			}
			dns[tag] = true
		}
	}
	if len(dns) == 0 {
		dns["local"] = true
	}
	check := func(tag, path string) error {
		if tag != "" && !nodes[tag] {
			return fmt.Errorf("%s: missing outbound", path)
		}
		return nil
	}
	server := func(tag, path string) error {
		if tag != "" && !dns[tag] {
			return fmt.Errorf("%s: missing DNS server", path)
		}
		return nil
	}
	dial := func(source, path string, input any) error {
		if wrapper, ok := input.(option.DialerOptionsWrapper); ok {
			d := wrapper.TakeDialerOptions()
			if err := check(d.Detour.Tag, path+".detour"); err != nil {
				return err
			}
			if source != "" && d.Detour.Tag != "" {
				deps[source] = append(deps[source], d.Detour.Tag)
			}
			if d.DomainResolver != nil {
				return server(d.DomainResolver.Server, path+".domain_resolver")
			}
		}
		return nil
	}
	for i, ep := range o.Endpoints {
		if err := dial(tagOrIndex(ep.Tag, i), fmt.Sprintf("endpoints[%d]", i), ep.Options); err != nil {
			return err
		}
		if wg, ok := ep.Options.(*option.WireGuardEndpointOptions); ok && wg.ListenPort != 0 && wg.Detour.Tag != "" {
			return fmt.Errorf("endpoints[%d].listen_port conflicts with detour", i)
		}
	}
	for i, ob := range o.Outbounds {
		src, path := tagOrIndex(ob.Tag, i), fmt.Sprintf("outbounds[%d]", i)
		if err := dial(src, path, ob.Options); err != nil {
			return err
		}
		var members []option.OutboundReference
		switch g := ob.Options.(type) {
		case *option.SelectorOutboundOptions:
			members = g.Outbounds
			if g.Default.Tag != "" && sanitizeDefaultReference(g.Default, members, peer0).Tag == "" {
				return fmt.Errorf("%s.default: not a member", path)
			}
		case *option.URLTestOutboundOptions:
			members = g.Outbounds
		case *urltest.URLTestOptions:
			members = g.Outbounds
		case *loadbalance.LoadBalanceOptions:
			members = g.Outbounds
		case *autoselect.AutoSelectOptions:
			members = g.Outbounds
		case *option.DirectOutboundOptions:
			if g.Detour.Tag != "" {
				return fmt.Errorf("%s.detour: direct does not support detour", path)
			}
			continue
		default:
			continue
		}
		if len(members) == 0 {
			return fmt.Errorf("%s.outbounds: empty group", path)
		}
		seen := make(map[outboundRefKey]bool)
		for n, m := range members {
			if strings.TrimSpace(m.Tag) == "" || !nodes[m.Tag] {
				return fmt.Errorf("%s.outbounds[%d]: missing member", path, n)
			}
			key := canonicalOutboundRefKey(m, peer0)
			if seen[key] {
				return fmt.Errorf("%s.outbounds[%d]: duplicate resolved member", path, n)
			}
			seen[key] = true
			deps[src] = append(deps[src], m.Tag)
		}
	}
	state := make(map[string]uint8)
	var visit func(string) error
	visit = func(tag string) error {
		switch state[tag] {
		case 1:
			return fmt.Errorf("outbound dependency cycle at %s", sources[tag])
		case 2:
			return nil
		}
		state[tag] = 1
		for _, dep := range deps[tag] {
			if err := visit(dep); err != nil {
				return err
			}
		}
		state[tag] = 2
		return nil
	}
	for tag := range deps {
		if err := visit(tag); err != nil {
			return err
		}
	}
	if o.DNS != nil {
		if err := server(o.DNS.Final, "dns.final"); err != nil {
			return err
		}
		for i, s := range o.DNS.Servers {
			if err := dial("", fmt.Sprintf("dns.servers[%d]", i), s.Options); err != nil {
				return err
			}
		}
		var walkDNS func([]option.DNSRule, string) error
		walkDNS = func(rules []option.DNSRule, path string) error {
			for i, r := range rules {
				p := fmt.Sprintf("%s[%d]", path, i)
				action := r.DefaultOptions.DNSRuleAction
				if r.Type == C.RuleTypeLogical {
					action = r.LogicalOptions.DNSRuleAction
					if err := walkDNS(r.LogicalOptions.Rules, p+".rules"); err != nil {
						return err
					}
				}
				if err := server(dnsRuleActionServerTag(action), p+".server"); err != nil {
					return err
				}
			}
			return nil
		}
		if err := walkDNS(o.DNS.Rules, "dns.rules"); err != nil {
			return err
		}
	}
	if o.Route == nil {
		return nil
	}
	if err := check(o.Route.Final.Tag, "route.final"); err != nil {
		return err
	}
	if r := o.Route.DefaultDomainResolver; r != nil {
		if err := server(r.Server, "route.default_domain_resolver"); err != nil {
			return err
		}
	}
	for i, rs := range o.Route.RuleSet {
		if err := check(rs.RemoteOptions.DownloadDetour.Tag, fmt.Sprintf("route.rule_set[%d].download_detour", i)); err != nil {
			return err
		}
	}
	var walk func([]option.Rule, string) error
	walk = func(rules []option.Rule, path string) error {
		for i, r := range rules {
			p := fmt.Sprintf("%s[%d]", path, i)
			action := r.DefaultOptions.RuleAction
			if r.Type == C.RuleTypeLogical {
				action = r.LogicalOptions.RuleAction
				if err := walk(r.LogicalOptions.Rules, p+".rules"); err != nil {
					return err
				}
			}
			out, resolver := ruleActionRefs(action)
			if err := check(out, p+".outbound"); err != nil {
				return err
			}
			if err := server(resolver, p+".server"); err != nil {
				return err
			}
		}
		return nil
	}
	return walk(o.Route.Rules, "route.rules")
}

// Only synthetic loopback mappings are needed by external protocols in tests.
// Never start a user-supplied controller, TUN, cache writer or background service.
func isolateTestOptions(o *option.Options) error {
	if len(o.Services) != 0 || o.Log != nil && o.Log.Output != "" && o.Log.Output != "stderr" && o.Log.Output != "stdout" {
		return fmt.Errorf("test instance cannot isolate services or log file")
	}
	for _, in := range o.Inbounds {
		d, ok := in.Options.(*option.DirectInboundOptions)
		if !ok || !strings.Contains(in.Tag, "-mapping-") || d.Listen == nil || !netip.Addr(*d.Listen).IsLoopback() {
			return fmt.Errorf("test instance cannot isolate configured inbound")
		}
	}
	if x := o.Experimental; x != nil {
		if x.ClashAPI != nil && x.ClashAPI.DefaultMode != "" {
			return fmt.Errorf("test instance cannot isolate explicit Clash mode")
		}
		x.CacheFile, x.ClashAPI, x.V2RayAPI, x.Debug = nil, nil, nil, nil
	}
	return nil
}

// A first Peer shares the endpoint's tag. Scope selection history by ordered
// peer identity, so a reordered endpoint cannot inherit another peer's choice.
