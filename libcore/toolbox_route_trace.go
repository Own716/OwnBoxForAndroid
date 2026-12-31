package libcore

import (
	"context"
	"encoding/json"
	"fmt"
	"net/netip"
	"os"
	"reflect"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/common/srs"
	C "github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing/service"
)

const routeTraceMaxSteps = 1000

type routeTraceParams struct {
	Target  string `json:"target"`
	Network string `json:"network"`
	Port    int    `json:"port"`
}

type routeTraceStep struct {
	Index      int    `json:"index"`
	Type       string `json:"type"`
	Payload    string `json:"payload"`
	Action     string `json:"action"`
	Outbound   string `json:"outbound"`
	Matched    bool   `json:"matched"`
	Skipped    string `json:"skipped,omitempty"`
	DurationUs int64  `json:"durationUs"`
}

type routeTraceChainNode struct {
	Tag  string `json:"tag"`
	Type string `json:"type"`
}

type routeTraceResult struct {
	Target        string                `json:"target"`
	Host          string                `json:"host"`
	Network       string                `json:"network"`
	Port          int                   `json:"port"`
	DstIP         string                `json:"dstIp"`
	ResolvedIPs   []string              `json:"resolvedIps"`
	IsFakeIP      bool                  `json:"isFakeIp"`
	ResolveTimeMs float64               `json:"resolveTimeMs"`
	ResolveError  string                `json:"resolveError,omitempty"`
	TotalRules    int                   `json:"totalRules"`
	CheckedRules  int                   `json:"checkedRules"`
	Truncated     bool                  `json:"truncated"`
	Steps         []routeTraceStep      `json:"steps"`
	Matched       *routeTraceStep       `json:"matched,omitempty"`
	FinalFallback bool                  `json:"finalFallback"`
	FinalOutbound string                `json:"finalOutbound"`
	Chains        []routeTraceChainNode `json:"chains"`
	MatchTimeMs   float64               `json:"matchTimeMs"`
	Error         string                `json:"error,omitempty"`
}

type dnsTraceServerInfo struct {
	Tag  string `json:"tag"`
	Type string `json:"type"`
}

type dnsTraceStep struct {
	Index      int    `json:"index"`
	Payload    string `json:"payload"`
	Action     string `json:"action"`
	Server     string `json:"server"`
	Matched    bool   `json:"matched"`
	Skipped    string `json:"skipped,omitempty"`
	DurationUs int64  `json:"durationUs"`
}

type dnsTraceResult struct {
	Target        string               `json:"target"`
	Domain        string               `json:"domain"`
	FakeIPEnabled bool                 `json:"fakeIpEnabled"`
	FinalServer   string               `json:"finalServer"`
	Servers       []dnsTraceServerInfo `json:"servers"`
	TotalRules    int                  `json:"totalRules"`
	Steps         []dnsTraceStep       `json:"steps"`
	Matched       *dnsTraceStep        `json:"matched,omitempty"`
	MatchedServer string               `json:"matchedServer"`
	FinalFallback bool                 `json:"finalFallback"`
	ResolvedIPs   []string             `json:"resolvedIps"`
	IsFakeIP      bool                 `json:"isFakeIp"`
	ElapsedMs     float64              `json:"elapsedMs"`
	ResolveError  string               `json:"resolveError,omitempty"`
	Error         string               `json:"error,omitempty"`
}

type cachedSRSFile struct {
	modTime time.Time
	size    int64
	rules   []option.HeadlessRule
}

var (
	srsFileCacheMu sync.Mutex
	srsFileCache   = make(map[string]*cachedSRSFile)
)

func loadHeadlessRulesFromFile(path string) ([]option.HeadlessRule, error) {
	info, err := os.Stat(path)
	if err != nil || info.IsDir() {
		return nil, fmt.Errorf("missing file")
	}

	srsFileCacheMu.Lock()
	if cached, ok := srsFileCache[path]; ok && cached.modTime.Equal(info.ModTime()) && cached.size == info.Size() {
		rules := cached.rules
		srsFileCacheMu.Unlock()
		return rules, nil
	}
	srsFileCacheMu.Unlock()

	var rules []option.HeadlessRule
	if strings.HasSuffix(strings.ToLower(path), ".json") {
		raw, readErr := os.ReadFile(path)
		if readErr != nil {
			return nil, readErr
		}
		var plain option.PlainRuleSet
		if uErr := json.Unmarshal(raw, &plain); uErr != nil {
			return nil, uErr
		}
		rules = plain.Rules
	} else {
		f, openErr := os.Open(path)
		if openErr != nil {
			return nil, openErr
		}
		defer f.Close()
		compat, rErr := srs.Read(f, true)
		if rErr != nil {
			return nil, rErr
		}
		rules = compat.Options.Rules
	}

	srsFileCacheMu.Lock()
	if len(srsFileCache) > 64 {
		srsFileCache = make(map[string]*cachedSRSFile)
	}
	srsFileCache[path] = &cachedSRSFile{
		modTime: info.ModTime(),
		size:    info.Size(),
		rules:   rules,
	}
	srsFileCacheMu.Unlock()

	return rules, nil
}

func matchDomainExact(host string, domains []string) bool {
	if host == "" || len(domains) == 0 {
		return false
	}
	for _, d := range domains {
		if strings.EqualFold(host, strings.TrimSuffix(strings.TrimSpace(d), ".")) {
			return true
		}
	}
	return false
}

func matchDomainSuffix(host string, suffixes []string) bool {
	if host == "" || len(suffixes) == 0 {
		return false
	}
	for _, s := range suffixes {
		suf := strings.ToLower(strings.TrimSuffix(strings.TrimPrefix(strings.TrimSpace(s), "."), "."))
		if suf == "" {
			continue
		}
		if host == suf || strings.HasSuffix(host, "."+suf) {
			return true
		}
	}
	return false
}

func matchDomainKeyword(host string, keywords []string) bool {
	if host == "" || len(keywords) == 0 {
		return false
	}
	for _, kw := range keywords {
		k := strings.ToLower(strings.TrimSpace(kw))
		if k != "" && strings.Contains(host, k) {
			return true
		}
	}
	return false
}

func matchDomainRegex(host string, patterns []string) bool {
	if host == "" || len(patterns) == 0 {
		return false
	}
	for _, p := range patterns {
		if re, err := regexp.Compile(p); err == nil && re.MatchString(host) {
			return true
		}
	}
	return false
}

func matchPortList(port int, ports []uint16, ranges []string) bool {
	if port <= 0 {
		return false
	}
	for _, p := range ports {
		if int(p) == port {
			return true
		}
	}
	for _, pr := range ranges {
		parts := strings.SplitN(strings.TrimSpace(pr), ":", 2)
		if len(parts) != 2 {
			continue
		}
		start, err1 := strconv.Atoi(strings.TrimSpace(parts[0]))
		end, err2 := strconv.Atoi(strings.TrimSpace(parts[1]))
		if err1 == nil && err2 == nil && port >= start && port <= end {
			return true
		}
	}
	return false
}

func matchHeadlessRuleList(rules []option.HeadlessRule, host string, ips []netip.Addr, network string, port int) (bool, string) {
	for _, rule := range rules {
		if ok, via := matchHeadlessRule(rule, host, ips, network, port); ok {
			return true, via
		}
	}
	return false, ""
}

func matchHeadlessRule(rule option.HeadlessRule, host string, ips []netip.Addr, network string, port int) (bool, string) {
	switch rule.Type {
	case "", C.RuleTypeDefault:
		d := rule.DefaultOptions
		hasCondition := false
		allMatched := true
		via := ""

		if len(d.Network) > 0 {
			hasCondition = true
			found := false
			for _, n := range d.Network {
				if strings.EqualFold(n, network) {
					found = true
					break
				}
			}
			if !found {
				allMatched = false
			}
		}

		domainCond := len(d.Domain) > 0 || len(d.DomainSuffix) > 0 || len(d.DomainKeyword) > 0 || len(d.DomainRegex) > 0
		if domainCond {
			hasCondition = true
			domHit := matchDomainExact(host, d.Domain) ||
				matchDomainSuffix(host, d.DomainSuffix) ||
				matchDomainKeyword(host, d.DomainKeyword) ||
				matchDomainRegex(host, d.DomainRegex)
			if domHit {
				via = "domain"
			} else {
				allMatched = false
			}
		}

		if len(d.IPCIDR) > 0 {
			hasCondition = true
			ipHit := ""
			for _, ip := range ips {
				if !ip.IsValid() {
					continue
				}
				u := ip.Unmap()
				for _, p := range d.IPCIDR {
					if p != nil && netip.Prefix(*p).Contains(u) {
						ipHit = u.String()
						break
					}
				}
				if ipHit != "" {
					break
				}
			}
			if ipHit != "" {
				if via == "" {
					via = "ip:" + ipHit
				}
			} else {
				allMatched = false
			}
		}

		if len(d.Port) > 0 || len(d.PortRange) > 0 {
			hasCondition = true
			if !matchPortList(port, d.Port, d.PortRange) {
				allMatched = false
			}
		}

		matched := hasCondition && allMatched
		if d.Invert {
			matched = !matched
		}
		return matched, via

	case C.RuleTypeLogical:
		l := rule.LogicalOptions
		if len(l.Rules) == 0 {
			return false, ""
		}
		isOr := strings.EqualFold(l.Mode, C.LogicalTypeOr)
		matched := !isOr
		via := ""
		for _, sub := range l.Rules {
			subHit, subVia := matchHeadlessRule(sub, host, ips, network, port)
			if isOr {
				if subHit {
					matched = true
					via = subVia
					break
				}
			} else {
				if !subHit {
					matched = false
					break
				}
				if via == "" {
					via = subVia
				}
			}
		}
		if l.Invert {
			matched = !matched
		}
		return matched, via
	}
	return false, ""
}

func isPrivateIPAddr(ip netip.Addr) bool {
	if !ip.IsValid() {
		return false
	}
	u := ip.Unmap()
	return u.IsPrivate() || u.IsLoopback() || u.IsLinkLocalUnicast() || u.IsUnspecified()
}

func summarizeDefaultRule(d option.DefaultRule) (string, string) {
	parts := make([]string, 0, 4)
	kind := "rule"
	if len(d.RuleSet) > 0 {
		kind = "rule_set"
		parts = append(parts, "rule_set="+strings.Join(d.RuleSet, ","))
	}
	if len(d.Domain) > 0 {
		if kind == "rule" {
			kind = "domain"
		}
		parts = append(parts, fmt.Sprintf("domain(%d):%s", len(d.Domain), previewStrings(d.Domain, 2)))
	}
	if len(d.DomainSuffix) > 0 {
		if kind == "rule" {
			kind = "domain_suffix"
		}
		parts = append(parts, fmt.Sprintf("suffix(%d):%s", len(d.DomainSuffix), previewStrings(d.DomainSuffix, 2)))
	}
	if len(d.DomainKeyword) > 0 {
		if kind == "rule" {
			kind = "domain_keyword"
		}
		parts = append(parts, fmt.Sprintf("keyword:%s", previewStrings(d.DomainKeyword, 2)))
	}
	if len(d.DomainRegex) > 0 {
		if kind == "rule" {
			kind = "domain_regex"
		}
		parts = append(parts, fmt.Sprintf("regex(%d)", len(d.DomainRegex)))
	}
	if len(d.IPCIDR) > 0 {
		if kind == "rule" {
			kind = "ip_cidr"
		}
		parts = append(parts, fmt.Sprintf("ip_cidr(%d)", len(d.IPCIDR)))
	}
	if d.IPIsPrivate {
		if kind == "rule" {
			kind = "ip_is_private"
		}
		parts = append(parts, "ip_is_private")
	}
	if len(d.Port) > 0 || len(d.PortRange) > 0 {
		if kind == "rule" {
			kind = "port"
		}
		parts = append(parts, fmt.Sprintf("port(%d)", len(d.Port)+len(d.PortRange)))
	}
	if len(d.Network) > 0 {
		parts = append(parts, "net="+strings.Join(d.Network, ","))
	}
	if len(parts) == 0 {
		if isUnconditionalDefaultRule(d) && d.RuleAction.Action == C.RuleActionTypeResolve {
			kind = "resolve"
			if srv := strings.TrimSpace(d.RuleAction.ResolveOptions.Server); srv != "" {
				parts = append(parts, "resolve · "+srv)
			} else {
				parts = append(parts, "resolve")
			}
		} else {
			parts = append(parts, "other")
		}
	}
	if d.Invert {
		parts = append(parts, "[invert]")
	}
	return kind, strings.Join(parts, " · ")
}

func previewStrings(list []string, limit int) string {
	if len(list) <= limit {
		return strings.Join(list, ",")
	}
	return strings.Join(list[:limit], ",") + ",…"
}

func (b *BoxInstance) hasFakeIPServer() bool {
	if b == nil || b.dnsOptions == nil {
		return false
	}
	for _, s := range b.dnsOptions.Servers {
		if strings.EqualFold(s.Type, C.DNSTypeFakeIP) {
			return true
		}
	}
	return false
}

func isUnconditionalDefaultRule(d option.DefaultRule) bool {
	empty := option.RawDefaultRule{Invert: d.RawDefaultRule.Invert}
	return reflect.DeepEqual(d.RawDefaultRule, empty)
}

func headlessRulesMatchOnlyIP(rules []option.HeadlessRule) bool {
	if len(rules) == 0 {
		return false
	}
	for _, rule := range rules {
		switch rule.Type {
		case "", C.RuleTypeDefault:
			d := rule.DefaultOptions
			hasDomain := len(d.Domain) > 0 || len(d.DomainSuffix) > 0 || len(d.DomainKeyword) > 0 || len(d.DomainRegex) > 0
			hasIP := len(d.IPCIDR) > 0
			if hasDomain || !hasIP {
				return false
			}
		case C.RuleTypeLogical:
			if !headlessRulesMatchOnlyIP(rule.LogicalOptions.Rules) {
				return false
			}
		default:
			return false
		}
	}
	return true
}

func (b *BoxInstance) ruleSetMatchesOnlyIP(tag string) bool {
	if b != nil {
		if inline, ok := b.inlineRuleSets[tag]; ok {
			return headlessRulesMatchOnlyIP(inline.Rules)
		}
		if p, ok := b.ruleSetPaths[tag]; ok && p != "" {
			if rules, err := loadHeadlessRulesFromFile(p); err == nil {
				return headlessRulesMatchOnlyIP(rules)
			}
		}
	}
	lower := strings.ToLower(strings.TrimSpace(tag))
	return lower != "geoip:private" && lower != "geoip-private" && (strings.HasPrefix(lower, "geoip:") || strings.HasPrefix(lower, "geoip-"))
}

func (b *BoxInstance) resolveRouteTraceDomain(ctx context.Context, host string, options option.RouteActionResolve) ([]netip.Addr, bool, float64, error) {
	if b == nil || b.dnsRouter == nil {
		return nil, false, 0, fmt.Errorf("DNS router unavailable")
	}
	opts := adapter.DNSQueryOptions{Strategy: C.DomainStrategy(options.Strategy)}
	if options.Server != "" {
		if b.rulesContext != nil {
			if mgr := service.FromContext[adapter.DNSTransportManager](b.rulesContext); mgr != nil {
				opts.Transport, _ = mgr.Transport(options.Server)
			}
		}
		if opts.Transport == nil {
			return nil, false, 0, fmt.Errorf("DNS server not found: %s", options.Server)
		}
	}
	resolveStart := time.Now()
	resolveCtx, cancel := context.WithTimeout(ctx, 5*time.Second)
	addrs, err := b.dnsRouter.Lookup(resolveCtx, host, opts)
	cancel()
	elapsedMs := float64(time.Since(resolveStart).Microseconds()) / 1000.0
	if err != nil {
		return nil, false, elapsedMs, err
	}
	if len(addrs) == 0 {
		return nil, false, elapsedMs, fmt.Errorf("empty DNS result")
	}
	ips := make([]netip.Addr, 0, len(addrs))
	isFake := false
	for _, a := range addrs {
		u := a.Unmap()
		ips = append(ips, u)
		if isFakeIPAddr(u) {
			isFake = true
		}
	}
	return ips, isFake, elapsedMs, nil
}

func (b *BoxInstance) matchRuleSetTag(tag string, host string, ips []netip.Addr, network string, port int) bool {
	if b == nil {
		return false
	}
	if inline, ok := b.inlineRuleSets[tag]; ok {
		hit, _ := matchHeadlessRuleList(inline.Rules, host, ips, network, port)
		return hit
	}
	if p, ok := b.ruleSetPaths[tag]; ok && p != "" {
		if rules, err := loadHeadlessRulesFromFile(p); err == nil {
			hit, _ := matchHeadlessRuleList(rules, host, ips, network, port)
			return hit
		}
	}
	return false
}

func (b *BoxInstance) evalRouteRule(rule option.Rule, host string, ips []netip.Addr, network string, port int) (matched bool, skipped string) {
	switch rule.Type {
	case "", C.RuleTypeDefault:
		d := rule.DefaultOptions
		hasMatchable := false
		allOK := true
		hasFailedIP := false
		hasFailedNonIP := false

		if len(d.Network) > 0 {
			hasMatchable = true
			ok := false
			for _, n := range d.Network {
				if strings.EqualFold(n, network) {
					ok = true
					break
				}
			}
			if !ok {
				allOK = false
				hasFailedNonIP = true
			}
		}
		if len(d.Domain) > 0 || len(d.DomainSuffix) > 0 || len(d.DomainKeyword) > 0 || len(d.DomainRegex) > 0 {
			hasMatchable = true
			hit := matchDomainExact(host, d.Domain) ||
				matchDomainSuffix(host, d.DomainSuffix) ||
				matchDomainKeyword(host, d.DomainKeyword) ||
				matchDomainRegex(host, d.DomainRegex)
			if !hit {
				allOK = false
				hasFailedNonIP = true
			}
		}
		if len(d.IPCIDR) > 0 {
			hasMatchable = true
			ipHit := false
			for _, ip := range ips {
				u := ip.Unmap()
				for _, p := range d.IPCIDR {
					if p != nil && netip.Prefix(*p).Contains(u) {
						ipHit = true
						break
					}
				}
				if ipHit {
					break
				}
			}
			if !ipHit {
				allOK = false
				hasFailedIP = true
			}
		}
		if d.IPIsPrivate {
			hasMatchable = true
			privHit := false
			for _, ip := range ips {
				if isPrivateIPAddr(ip) {
					privHit = true
					break
				}
			}
			if !privHit {
				allOK = false
				hasFailedIP = true
			}
		}
		if len(d.Port) > 0 || len(d.PortRange) > 0 {
			hasMatchable = true
			if !matchPortList(port, d.Port, d.PortRange) {
				allOK = false
				hasFailedNonIP = true
			}
		}
		if len(d.RuleSet) > 0 {
			hasMatchable = true
			rsHit := false
			allIPOnly := true
			for _, tag := range d.RuleSet {
				if !b.ruleSetMatchesOnlyIP(tag) {
					allIPOnly = false
				}
				if b.matchRuleSetTag(tag, host, ips, network, port) {
					rsHit = true
					break
				}
			}
			if !rsHit {
				allOK = false
				if allIPOnly {
					hasFailedIP = true
				} else {
					hasFailedNonIP = true
				}
			}
		}

		if !hasMatchable {
			if isUnconditionalDefaultRule(d) {
				return !d.Invert, ""
			}
			return false, "context-only"
		}
		if len(ips) == 0 && host != "" && !allOK && hasFailedIP && !hasFailedNonIP && !d.Invert {
			return false, "no-ip"
		}
		res := allOK
		if d.Invert {
			res = !res
		}
		return res, ""

	case C.RuleTypeLogical:
		l := rule.LogicalOptions
		if len(l.Rules) == 0 {
			return false, "empty"
		}
		isOr := strings.EqualFold(l.Mode, C.LogicalTypeOr)
		res := !isOr
		for _, sub := range l.Rules {
			subHit, _ := b.evalRouteRule(sub, host, ips, network, port)
			if isOr {
				if subHit {
					res = true
					break
				}
			} else {
				if !subHit {
					res = false
					break
				}
			}
		}
		if l.Invert {
			res = !res
		}
		return res, ""
	}
	return false, "unsupported"
}

func (b *BoxInstance) resolveOutboundChain(tag string, network string) []routeTraceChainNode {
	if tag == "" {
		return nil
	}
	chain := make([]routeTraceChainNode, 0, 4)
	if b == nil || b.Box == nil || b.Outbound() == nil {
		return append(chain, routeTraceChainNode{Tag: tag, Type: "outbound"})
	}
	outboundMgr := b.Outbound()
	visited := make(map[string]bool)
	curTag := tag
	for curTag != "" && len(chain) < 8 {
		if visited[curTag] {
			break
		}
		visited[curTag] = true
		ob, ok := outboundMgr.Outbound(curTag)
		if !ok || ob == nil {
			chain = append(chain, routeTraceChainNode{Tag: curTag, Type: "outbound"})
			break
		}
		chain = append(chain, routeTraceChainNode{Tag: ob.Tag(), Type: ob.Type()})
		if grp, isGrp := ob.(adapter.OutboundGroup); isGrp {
			sel := grp.Selected(network)
			if sel != nil && sel.Tag() != curTag {
				curTag = sel.Tag()
				continue
			}
		}
		if nowGrp, hasNow := ob.(interface{ Now() string }); hasNow {
			nextTag := nowGrp.Now()
			if nextTag != "" && nextTag != curTag {
				curTag = nextTag
				continue
			}
		}
		break
	}
	return chain
}

func (b *BoxInstance) resolveOutboundReferenceTag(ref option.OutboundReference) string {
	if len(ref.Parameters) > 0 && b != nil && b.Box != nil && b.Outbound() != nil {
		var resolved string
		if err := b.Outbound().BindReference(ref, &resolved); err == nil && resolved != "" {
			return resolved
		}
	}
	return ref.Tag
}

func ruleActionSummary(action option.RuleAction) (string, string, bool) {
	act := action.Action
	if act == "" {
		act = C.RuleActionTypeRoute
	}
	outTag, _ := ruleActionRefs(action)
	isTerminal := act == C.RuleActionTypeRoute || act == C.RuleActionTypeReject || act == C.RuleActionTypeBypass || act == C.RuleActionTypeHijackDNS
	return act, outTag, isTerminal
}

func (b *BoxInstance) runRouteTrace(ctx context.Context, params routeTraceParams) routeTraceResult {
	netName := strings.ToLower(strings.TrimSpace(params.Network))
	if netName != "udp" {
		netName = "tcp"
	}
	port := params.Port
	if port <= 0 || port > 65535 {
		port = 443
	}

	res := routeTraceResult{
		Target:      params.Target,
		Network:     netName,
		Port:        port,
		ResolvedIPs: []string{},
		Steps:       []routeTraceStep{},
		Chains:      []routeTraceChainNode{},
	}

	if b == nil || b.routeOptions == nil {
		res.Error = "stopped"
		return res
	}

	host, parsedIP, ok := toolboxParseTarget(params.Target)
	if !ok {
		res.Error = "invalid"
		return res
	}

	rules := b.routeOptions.Rules
	res.TotalRules = len(rules)
	var ips []netip.Addr
	// No lookup requested is a normal no-ip skip. A failed lookup cannot
	// establish an outbound, even if the configuration has a default route.
	resolve := func(options option.RouteActionResolve) bool {
		resolved, isFake, elapsedMs, err := b.resolveRouteTraceDomain(ctx, host, options)
		res.ResolveTimeMs += elapsedMs
		if err != nil {
			res.ResolveError = err.Error()
			res.Error = "resolve_failed"
			return false
		}
		ips = resolved
		for _, ip := range ips {
			res.ResolvedIPs = append(res.ResolvedIPs, ip.String())
		}
		res.IsFakeIP = isFake
		res.DstIP = ips[0].String()
		return true
	}
	if parsedIP.IsValid() {
		ips = append(ips, parsedIP.Unmap())
		res.DstIP = parsedIP.Unmap().String()
		res.IsFakeIP = isFakeIPAddr(parsedIP)
	} else {
		res.Host = host
		if !b.hasFakeIPServer() && b.dnsRouter != nil && !resolve(option.RouteActionResolve{}) {
			return res
		}
	}

	matchStart := time.Now()

	matchedOutbound := ""
	for i, rule := range rules {
		stepStart := time.Now()
		var kind, payload string
		var action option.RuleAction
		switch rule.Type {
		case "", C.RuleTypeDefault:
			kind, payload = summarizeDefaultRule(rule.DefaultOptions)
			action = rule.DefaultOptions.RuleAction
		case C.RuleTypeLogical:
			kind = "logical(" + rule.LogicalOptions.Mode + ")"
			payload = fmt.Sprintf("%d sub-rules", len(rule.LogicalOptions.Rules))
			action = rule.LogicalOptions.RuleAction
		default:
			kind = rule.Type
			payload = rule.Type
		}

		actName, outTag, isTerminal := ruleActionSummary(action)
		switch actName {
		case C.RuleActionTypeRoute:
			outTag = b.resolveOutboundReferenceTag(action.RouteOptions.Outbound)
		case C.RuleActionTypeBypass:
			outTag = b.resolveOutboundReferenceTag(action.BypassOptions.Outbound)
		}
		hit, skipped := b.evalRouteRule(rule, res.Host, ips, netName, port)
		if hit && actName == C.RuleActionTypeResolve && res.Host != "" && len(ips) == 0 {
			if !resolve(action.ResolveOptions) {
				res.MatchTimeMs = float64(time.Since(matchStart).Microseconds()) / 1000.0
				return res
			}
		}
		if hit && !isTerminal {
			skipped = "non-terminal:" + actName
			hit = false
		}

		step := routeTraceStep{
			Index:      i,
			Type:       kind,
			Payload:    payload,
			Action:     actName,
			Outbound:   outTag,
			Matched:    hit,
			Skipped:    skipped,
			DurationUs: time.Since(stepStart).Microseconds(),
		}
		res.CheckedRules++
		if len(res.Steps) < routeTraceMaxSteps {
			res.Steps = append(res.Steps, step)
		} else {
			res.Truncated = true
		}

		if hit {
			sCopy := step
			res.Matched = &sCopy
			matchedOutbound = outTag
			if matchedOutbound == "" {
				matchedOutbound = actName
			}
			break
		}
	}

	res.MatchTimeMs = float64(time.Since(matchStart).Microseconds()) / 1000.0
	if res.Matched == nil {
		res.FinalFallback = true
		matchedOutbound = b.resolveOutboundReferenceTag(b.routeOptions.Final)
		if matchedOutbound == "" && b.Box != nil && b.Outbound() != nil && b.Outbound().Default() != nil {
			matchedOutbound = b.Outbound().Default().Tag()
		}
		if matchedOutbound == "" {
			matchedOutbound = "proxy"
		}
	}
	res.FinalOutbound = matchedOutbound
	res.Chains = b.resolveOutboundChain(matchedOutbound, netName)
	return res
}

// TraceRouteJSON evaluates active sing-box routing rules step-by-step for the requested target.
func (b *BoxInstance) TraceRouteJSON(paramsJson string) string {
	var params routeTraceParams
	_ = json.Unmarshal([]byte(paramsJson), &params)
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	res := b.runRouteTrace(ctx, params)
	out, _ := json.Marshal(res)
	return string(out)
}

func summarizeDefaultDNSRule(d option.DefaultDNSRule) string {
	parts := make([]string, 0, 4)
	if len(d.RuleSet) > 0 {
		parts = append(parts, "rule_set="+strings.Join(d.RuleSet, ","))
	}
	if len(d.Domain) > 0 {
		parts = append(parts, fmt.Sprintf("domain(%d):%s", len(d.Domain), previewStrings(d.Domain, 2)))
	}
	if len(d.DomainSuffix) > 0 {
		parts = append(parts, fmt.Sprintf("suffix(%d):%s", len(d.DomainSuffix), previewStrings(d.DomainSuffix, 2)))
	}
	if len(d.DomainKeyword) > 0 {
		parts = append(parts, fmt.Sprintf("keyword:%s", previewStrings(d.DomainKeyword, 2)))
	}
	if len(d.DomainRegex) > 0 {
		parts = append(parts, fmt.Sprintf("regex(%d)", len(d.DomainRegex)))
	}
	if len(d.QueryType) > 0 {
		parts = append(parts, fmt.Sprintf("qtype(%d)", len(d.QueryType)))
	}
	if len(parts) == 0 {
		parts = append(parts, "other")
	}
	if d.Invert {
		parts = append(parts, "[invert]")
	}
	return strings.Join(parts, " · ")
}

func (b *BoxInstance) evalDNSRule(rule option.DNSRule, host string) (bool, string) {
	switch rule.Type {
	case "", C.RuleTypeDefault:
		d := rule.DefaultOptions
		hasCond := false
		allOK := true
		if len(d.Domain) > 0 || len(d.DomainSuffix) > 0 || len(d.DomainKeyword) > 0 || len(d.DomainRegex) > 0 {
			hasCond = true
			hit := matchDomainExact(host, d.Domain) ||
				matchDomainSuffix(host, d.DomainSuffix) ||
				matchDomainKeyword(host, d.DomainKeyword) ||
				matchDomainRegex(host, d.DomainRegex)
			if !hit {
				allOK = false
			}
		}
		if len(d.RuleSet) > 0 {
			hasCond = true
			rsHit := false
			for _, tag := range d.RuleSet {
				if b.matchRuleSetTag(tag, host, nil, "udp", 53) {
					rsHit = true
					break
				}
			}
			if !rsHit {
				allOK = false
			}
		}
		if !hasCond {
			return false, "context-only"
		}
		res := allOK
		if d.Invert {
			res = !res
		}
		return res, ""
	case C.RuleTypeLogical:
		l := rule.LogicalOptions
		if len(l.Rules) == 0 {
			return false, "empty"
		}
		isOr := strings.EqualFold(l.Mode, C.LogicalTypeOr)
		res := !isOr
		for _, sub := range l.Rules {
			subHit, _ := b.evalDNSRule(sub, host)
			if isOr {
				if subHit {
					res = true
					break
				}
			} else {
				if !subHit {
					res = false
					break
				}
			}
		}
		if l.Invert {
			res = !res
		}
		return res, ""
	}
	return false, "unsupported"
}

func (b *BoxInstance) runDNSTrace(ctx context.Context, rawTarget string) dnsTraceResult {
	res := dnsTraceResult{
		Target:      rawTarget,
		Servers:     []dnsTraceServerInfo{},
		Steps:       []dnsTraceStep{},
		ResolvedIPs: []string{},
	}
	if b == nil || b.dnsOptions == nil {
		res.Error = "stopped"
		return res
	}
	for _, s := range b.dnsOptions.Servers {
		res.Servers = append(res.Servers, dnsTraceServerInfo{Tag: s.Tag, Type: s.Type})
		if strings.EqualFold(s.Type, "fakeip") {
			res.FakeIPEnabled = true
		}
	}
	res.FinalServer = b.dnsOptions.Final
	if res.FinalServer == "" && len(b.dnsOptions.Servers) > 0 {
		res.FinalServer = b.dnsOptions.Servers[0].Tag
	}
	res.TotalRules = len(b.dnsOptions.Rules)

	host, ip, ok := toolboxParseTarget(rawTarget)
	if !ok || ip.IsValid() || host == "" {
		res.Error = "invalid"
		return res
	}
	res.Domain = host

	for i, rule := range b.dnsOptions.Rules {
		st := time.Now()
		var payload string
		var action option.DNSRuleAction
		switch rule.Type {
		case "", C.RuleTypeDefault:
			payload = summarizeDefaultDNSRule(rule.DefaultOptions)
			action = rule.DefaultOptions.DNSRuleAction
		case C.RuleTypeLogical:
			payload = fmt.Sprintf("logical(%s, %d)", rule.LogicalOptions.Mode, len(rule.LogicalOptions.Rules))
			action = rule.LogicalOptions.DNSRuleAction
		}
		act := action.Action
		if act == "" {
			act = C.RuleActionTypeRoute
		}
		srvTag := dnsRuleActionServerTag(action)
		hit, skipped := b.evalDNSRule(rule, host)
		step := dnsTraceStep{
			Index:      i,
			Payload:    payload,
			Action:     act,
			Server:     srvTag,
			Matched:    hit,
			Skipped:    skipped,
			DurationUs: time.Since(st).Microseconds(),
		}
		if len(res.Steps) < routeTraceMaxSteps {
			res.Steps = append(res.Steps, step)
		}
		if hit {
			sCopy := step
			res.Matched = &sCopy
			res.MatchedServer = srvTag
			if res.MatchedServer == "" {
				res.MatchedServer = act
			}
			break
		}
	}
	if res.Matched == nil {
		res.FinalFallback = true
		res.MatchedServer = res.FinalServer
	}

	if b.dnsRouter != nil {
		start := time.Now()
		qCtx, cancel := context.WithTimeout(ctx, 5*time.Second)
		addrs, err := b.dnsRouter.Lookup(qCtx, host, adapter.DNSQueryOptions{})
		cancel()
		res.ElapsedMs = float64(time.Since(start).Microseconds()) / 1000.0
		if err != nil {
			res.ResolveError = err.Error()
		} else {
			for _, a := range addrs {
				u := a.Unmap()
				res.ResolvedIPs = append(res.ResolvedIPs, u.String())
				if isFakeIPAddr(u) {
					res.IsFakeIP = true
				}
			}
		}
	}
	return res
}

// TraceDNSJSON evaluates active sing-box DNS rules step-by-step and performs live lookup.
func (b *BoxInstance) TraceDNSJSON(paramsJson string) string {
	var p struct {
		Target string `json:"target"`
	}
	_ = json.Unmarshal([]byte(paramsJson), &p)
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	res := b.runDNSTrace(ctx, p.Target)
	out, _ := json.Marshal(res)
	return string(out)
}
