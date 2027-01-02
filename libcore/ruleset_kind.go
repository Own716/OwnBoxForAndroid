package libcore

import (
	"io"
	"log"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"sync"

	"github.com/sagernet/sing-box/common/srs"
	C "github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing/common/json"
)

const (
	RuleSetKindUnknown      int32 = -1
	RuleSetKindNonIPOrMixed int32 = 0
	RuleSetKindPureIP       int32 = 1
)

type ruleSetKindCacheEntry struct {
	modTimeNano int64
	size        int64
	kind        int32
}

const maxRuleSetKindCacheEntries = 512

var (
	ruleSetKindCacheMu sync.Mutex
	ruleSetKindCache   = make(map[string]ruleSetKindCacheEntry)
)

// classifyHeadlessRules matches sing-box v1.15.0-beta.5 route/rule/rule_set.go:75-100.
// Binary .srs v2+ loaded via srs.Read populates IPSet/DomainMatcher while leaving
// IPCIDR/Domain slices empty, so both IPCIDR and IPSet (and reflect.DeepEqual against
// an IP-only rule) must be checked.
func classifyHeadlessRules(rules []option.HeadlessRule) (hasIP, hasNonIP bool) {
	for _, r := range rules {
		switch r.Type {
		case "", C.RuleTypeDefault:
			d := r.DefaultOptions
			if len(d.IPCIDR) > 0 || d.IPSet != nil {
				hasIP = true
			}
			ipOnly := option.DefaultHeadlessRule{
				IPCIDR: d.IPCIDR,
				IPSet:  d.IPSet,
				Invert: d.Invert,
			}
			if !reflect.DeepEqual(d, ipOnly) {
				hasNonIP = true
			}
		case C.RuleTypeLogical:
			subIP, subNonIP := classifyHeadlessRules(r.LogicalOptions.Rules)
			hasIP = hasIP || subIP
			hasNonIP = hasNonIP || subNonIP
		}
		if hasIP && hasNonIP {
			return true, true
		}
	}
	return hasIP, hasNonIP
}

func kindFromHeadlessRules(rules []option.HeadlessRule) int32 {
	if len(rules) == 0 {
		return RuleSetKindUnknown
	}
	hasIP, hasNonIP := classifyHeadlessRules(rules)
	if hasIP && !hasNonIP {
		return RuleSetKindPureIP
	}
	if hasNonIP {
		return RuleSetKindNonIPOrMixed
	}
	return RuleSetKindUnknown
}

// InspectRuleSetFileKind inspects a local .srs or .json rule-set file and returns
// RuleSetKindPureIP, RuleSetKindNonIPOrMixed, or RuleSetKindUnknown.
// Only lightweight (modTimeNano, size, kind) metadata is cached in memory.
func InspectRuleSetFileKind(path string) (kind int32) {
	kind = RuleSetKindUnknown
	defer func() {
		if recover() != nil {
			kind = RuleSetKindUnknown
		}
	}()
	clean := strings.TrimSpace(strings.TrimPrefix(path, "file://"))
	if clean == "" {
		return RuleSetKindUnknown
	}
	info, err := os.Stat(clean)
	if err != nil || info.IsDir() || info.Size() <= 0 {
		return RuleSetKindUnknown
	}
	modNano := info.ModTime().UnixNano()
	size := info.Size()

	ruleSetKindCacheMu.Lock()
	if cached, ok := ruleSetKindCache[clean]; ok && cached.modTimeNano == modNano && cached.size == size {
		ruleSetKindCacheMu.Unlock()
		return cached.kind
	}
	ruleSetKindCacheMu.Unlock()

	f, err := os.Open(clean)
	if err != nil {
		return RuleSetKindUnknown
	}
	defer f.Close()

	var set option.PlainRuleSetCompat
	if strings.HasSuffix(strings.ToLower(clean), ".json") {
		content, readErr := io.ReadAll(io.LimitReader(f, maxHTTPWriteBytes+1))
		if readErr != nil || int64(len(content)) > maxHTTPWriteBytes {
			return RuleSetKindUnknown
		}
		set, err = json.UnmarshalExtended[option.PlainRuleSetCompat](content)
	} else {
		set, err = srs.Read(f, false)
	}
	if err != nil {
		return RuleSetKindUnknown
	}
	plain, err := set.Upgrade()
	if err != nil {
		return RuleSetKindUnknown
	}
	kind = kindFromHeadlessRules(plain.Rules)
	if kind != RuleSetKindUnknown {
		ruleSetKindCacheMu.Lock()
		if len(ruleSetKindCache) >= maxRuleSetKindCacheEntries {
			clear(ruleSetKindCache)
		}
		ruleSetKindCache[clean] = ruleSetKindCacheEntry{
			modTimeNano: modNano,
			size:        size,
			kind:        kind,
		}
		ruleSetKindCacheMu.Unlock()
	}
	return kind
}

// InspectRuleSetKind resolves a local path or cached remote rule-set file for (tag, urlOrPath)
// and classifies its contents. Empty/bootstrap placeholders return RuleSetKindUnknown.
func InspectRuleSetKind(tag, urlOrPath string) int32 {
	tag = strings.TrimSpace(tag)
	clean := strings.TrimSpace(strings.TrimPrefix(urlOrPath, "file://"))
	if clean == "" {
		return RuleSetKindUnknown
	}
	if filepath.IsAbs(clean) {
		return InspectRuleSetFileKind(clean)
	}
	if internalAssetsPath != "" && tag != "" {
		p := RemoteRulePath(tag, clean)
		if !lastRuleUpdate(p).IsZero() {
			if k := InspectRuleSetFileKind(p); k != RuleSetKindUnknown {
				return k
			}
		}
	}
	if externalAssetsPath != "" && tag != "" {
		srsDir := filepath.Join(externalAssetsPath, "srs")
		hyphen := strings.ReplaceAll(tag, ":", "-")
		candidates := []string{
			tag + ".srs",
			strings.ReplaceAll(tag, ":", "_") + ".srs",
			hyphen + ".srs",
			strings.Replace(hyphen, "-", "_", 1) + ".srs",
		}
		for _, name := range candidates {
			if k := InspectRuleSetFileKind(filepath.Join(srsDir, name)); k != RuleSetKindUnknown {
				return k
			}
		}
	}
	return RuleSetKindUnknown
}

func prunePureIPRuleSetsFromDNSRules(options *option.Options) {
	if options == nil || options.DNS == nil || len(options.DNS.Rules) == 0 || options.Route == nil || len(options.Route.RuleSet) == 0 {
		return
	}
	ruleSetsByTag := make(map[string]option.RuleSet, len(options.Route.RuleSet))
	for _, rs := range options.Route.RuleSet {
		for _, tag := range rs.Tag {
			trimmed := strings.TrimSpace(tag)
			if trimmed != "" {
				ruleSetsByTag[trimmed] = rs
			}
		}
	}
	if len(ruleSetsByTag) == 0 {
		return
	}

	kindCache := make(map[string]int32)
	kindOfTag := func(tag string) int32 {
		if k, ok := kindCache[tag]; ok {
			return k
		}
		rs, ok := ruleSetsByTag[tag]
		k := RuleSetKindUnknown
		if ok {
			switch rs.Type {
			case "", C.RuleSetTypeInline:
				k = kindFromHeadlessRules(rs.InlineOptions.Rules)
			case C.RuleSetTypeLocal:
				k = InspectRuleSetFileKind(rs.LocalOptions.Path)
			case C.RuleSetTypeRemote:
				if rs.RemoteOptions.InitialPath != "" {
					k = InspectRuleSetFileKind(rs.RemoteOptions.InitialPath)
				}
			}
		}
		kindCache[tag] = k
		return k
	}

	var pruneRule func(rule option.DNSRule, path string) (option.DNSRule, bool)
	pruneRule = func(rule option.DNSRule, path string) (option.DNSRule, bool) {
		switch rule.Type {
		case "", C.RuleTypeDefault:
			d := rule.DefaultOptions
			if d.IPMatchPTR || d.MatchResponse.IsEnabled() || len(d.RuleSet) == 0 {
				return rule, true
			}
			kept := make([]string, 0, len(d.RuleSet))
			droppedAny := false
			for _, tag := range d.RuleSet {
				if kindOfTag(tag) == RuleSetKindPureIP {
					droppedAny = true
					continue
				}
				kept = append(kept, tag)
			}
			if !droppedAny {
				return rule, true
			}
			if len(kept) == 0 {
				log.Printf("prunePureIPRuleSetsFromDNSRules: drop %s referencing pure-IP rule_set=%v", path, []string(d.RuleSet))
				return option.DNSRule{}, false
			}
			log.Printf("prunePureIPRuleSetsFromDNSRules: strip pure-IP rule_set from %s, kept=%v", path, kept)
			d.RuleSet = kept
			rule.DefaultOptions = d
			return rule, true
		case C.RuleTypeLogical:
			origCount := len(rule.LogicalOptions.Rules)
			if origCount == 0 {
				return rule, true
			}
			kept := make([]option.DNSRule, 0, origCount)
			for i, sub := range rule.LogicalOptions.Rules {
				if prunedSub, keep := pruneRule(sub, path+".rules["+itoaSimple(i)+"]"); keep {
					kept = append(kept, prunedSub)
				}
			}
			if len(kept) == 0 {
				log.Printf("prunePureIPRuleSetsFromDNSRules: drop logical %s because all sub-rules were pure-IP", path)
				return option.DNSRule{}, false
			}
			if rule.LogicalOptions.Mode == C.LogicalTypeAnd && !rule.LogicalOptions.Invert && len(kept) < origCount {
				log.Printf("prunePureIPRuleSetsFromDNSRules: drop logical AND %s because a sub-rule was pure-IP", path)
				return option.DNSRule{}, false
			}
			rule.LogicalOptions.Rules = kept
			return rule, true
		default:
			return rule, true
		}
	}

	keptRules := make([]option.DNSRule, 0, len(options.DNS.Rules))
	for i, rule := range options.DNS.Rules {
		if pruned, keep := pruneRule(rule, "dns.rules["+itoaSimple(i)+"]"); keep {
			keptRules = append(keptRules, pruned)
		}
	}
	options.DNS.Rules = keptRules
}

func itoaSimple(n int) string {
	if n == 0 {
		return "0"
	}
	var buf [20]byte
	i := len(buf)
	for n > 0 {
		i--
		buf[i] = byte('0' + n%10)
		n /= 10
	}
	return string(buf[i:])
}
