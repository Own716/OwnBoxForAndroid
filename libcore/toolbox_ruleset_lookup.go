package libcore

import (
	"context"
	"encoding/json"
	"io"
	"net/netip"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"time"

	"github.com/sagernet/sing-box/adapter"
	geosites "github.com/sagernet/sing-box/common/geosite"
	C "github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/option"
)

type localRuleSetSummary struct {
	SRSCount     int      `json:"srsCount"`
	GeositeCount int      `json:"geositeCount"`
	GeoIPReady   bool     `json:"geoipReady"`
	SRSNames     []string `json:"srsNames"`
	Error        string   `json:"error,omitempty"`
}

type ruleSetMatchItem struct {
	Kind       string `json:"kind"` // srs | geosite | geoip
	Name       string `json:"name"`
	File       string `json:"file"`
	Count      int    `json:"count"`
	Via        string `json:"via"`
	Referenced bool   `json:"referenced"`
}

type ruleSetLookupResult struct {
	Target    string             `json:"target"`
	Host      string             `json:"host"`
	IPs       []string           `json:"ips"`
	Matches   []ruleSetMatchItem `json:"matches"`
	ElapsedMs float64            `json:"elapsedMs"`
	Error     string             `json:"error,omitempty"`
}

type ruleSetSampleResult struct {
	Kind    string   `json:"kind"`
	Name    string   `json:"name"`
	Total   int      `json:"total"`
	Samples []string `json:"samples"`
	Error   string   `json:"error,omitempty"`
}

type discoveredSRSFile struct {
	name string
	file string
	path string
}

func discoverLocalSRSFiles() []discoveredSRSFile {
	seen := make(map[string]bool)
	result := make([]discoveredSRSFile, 0, 32)
	dirs := []string{remoteDir()}
	if externalAssetsPath != "" {
		dirs = append(dirs, filepath.Join(externalAssetsPath, "srs"), externalAssetsPath)
	}
	for _, dir := range dirs {
		entries, err := os.ReadDir(dir)
		if err != nil {
			continue
		}
		for _, e := range entries {
			if e.IsDir() {
				continue
			}
			fn := e.Name()
			if !strings.HasSuffix(strings.ToLower(fn), ".srs") || strings.HasSuffix(strings.ToLower(fn), ".empty.srs") {
				continue
			}
			name := strings.TrimSuffix(fn, filepath.Ext(fn))
			if dir == remoteDir() {
				if i := strings.LastIndex(name, "--"); i > 0 {
					name = name[:i]
				}
			}
			if seen[name] {
				continue
			}
			full := filepath.Join(dir, fn)
			if !isPopulatedSRSFile(full) {
				continue
			}
			seen[name] = true
			result = append(result, discoveredSRSFile{
				name: name,
				file: fn,
				path: full,
			})
		}
	}
	slices.SortFunc(result, func(a, b discoveredSRSFile) int {
		return strings.Compare(a.name, b.name)
	})
	return result
}

func countHeadlessEntries(rules []option.HeadlessRule) int {
	total := 0
	for _, r := range rules {
		switch r.Type {
		case "", C.RuleTypeDefault:
			d := r.DefaultOptions
			total += len(d.Domain) + len(d.DomainSuffix) + len(d.DomainKeyword) + len(d.DomainRegex) + len(d.IPCIDR)
		case C.RuleTypeLogical:
			total += countHeadlessEntries(r.LogicalOptions.Rules)
		}
	}
	return total
}

func collectHeadlessSamples(rules []option.HeadlessRule, limit int, out *[]string) {
	if limit <= 0 || len(*out) >= limit {
		return
	}
	add := func(prefix, v string) bool {
		if len(*out) >= limit {
			return false
		}
		*out = append(*out, prefix+v)
		return len(*out) < limit
	}
	for _, r := range rules {
		if len(*out) >= limit {
			return
		}
		switch r.Type {
		case "", C.RuleTypeDefault:
			d := r.DefaultOptions
			for _, v := range d.Domain {
				if !add("domain: ", v) {
					return
				}
			}
			for _, v := range d.DomainSuffix {
				if !add("suffix: .", strings.TrimPrefix(v, ".")) {
					return
				}
			}
			for _, v := range d.DomainKeyword {
				if !add("keyword: ", v) {
					return
				}
			}
			for _, v := range d.DomainRegex {
				if !add("regex: ", v) {
					return
				}
			}
			for _, p := range d.IPCIDR {
				if p != nil {
					if !add("ip: ", netip.Prefix(*p).String()) {
						return
					}
				}
			}
		case C.RuleTypeLogical:
			collectHeadlessSamples(r.LogicalOptions.Rules, limit, out)
		}
	}
}

func activeReferencedTags(activeBox *BoxInstance) map[string]bool {
	refs := make(map[string]bool)
	if activeBox == nil {
		return refs
	}
	for tag := range activeBox.ruleSetPaths {
		refs[strings.ToLower(tag)] = true
		refs[strings.ToLower(strings.ReplaceAll(tag, ":", "-"))] = true
		refs[strings.ToLower(strings.ReplaceAll(tag, ":", "_"))] = true
	}
	for tag := range activeBox.inlineRuleSets {
		refs[strings.ToLower(tag)] = true
	}
	return refs
}

// ListLocalRuleSetsJSON returns counts and names of local SRS files, GeoSite codes, and GeoIP DB status.
func ListLocalRuleSetsJSON(activeBox *BoxInstance) string {
	srsFiles := discoverLocalSRSFiles()
	names := make([]string, 0, len(srsFiles))
	for _, f := range srsFiles {
		names = append(names, f.name)
	}

	geositeCount := 0
	if gsPath := resolveGeositeDbPath(); gsPath != "" {
		if reader, codes, err := geosites.Open(gsPath); err == nil {
			geositeCount = len(codes)
			if closer, ok := reader.Upstream().(io.Closer); ok {
				_ = closer.Close()
			}
		}
	}
	geoipReady := resolveGeoipDbPath() != ""

	out, _ := json.Marshal(localRuleSetSummary{
		SRSCount:     len(srsFiles),
		GeositeCount: geositeCount,
		GeoIPReady:   geoipReady,
		SRSNames:     names,
	})
	return string(out)
}

func runLookupRuleSets(activeBox *BoxInstance, rawTarget string, resolveIP bool) ruleSetLookupResult {
	started := time.Now()
	res := ruleSetLookupResult{
		Target:  rawTarget,
		IPs:     []string{},
		Matches: []ruleSetMatchItem{},
	}

	host, parsedIP, ok := toolboxParseTarget(rawTarget)
	if !ok {
		res.Error = "invalid"
		return res
	}

	ips := make([]netip.Addr, 0, 6)
	if parsedIP.IsValid() {
		u := parsedIP.Unmap()
		ips = append(ips, u)
		res.IPs = append(res.IPs, u.String())
	} else {
		res.Host = host
		if resolveIP {
			ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
			var resolved []netip.Addr
			if activeBox != nil && activeBox.dnsRouter != nil {
				if addrs, err := activeBox.dnsRouter.Lookup(ctx, host, adapter.DNSQueryOptions{}); err == nil {
					resolved = addrs
				}
			}
			if len(resolved) == 0 {
				if addrs, err := resolveProtectedDirectAddrs(ctx, host, newProtectedDirectDialer(3*time.Second)); err == nil {
					resolved = addrs
				}
			}
			cancel()
			for _, a := range resolved {
				u := a.Unmap()
				if isFakeIPAddr(u) {
					continue
				}
				ips = append(ips, u)
				res.IPs = append(res.IPs, u.String())
				if len(ips) >= 6 {
					break
				}
			}
		}
	}

	refs := activeReferencedTags(activeBox)
	srsFiles := discoverLocalSRSFiles()

	var mu sync.Mutex
	addMatch := func(item ruleSetMatchItem) {
		mu.Lock()
		res.Matches = append(res.Matches, item)
		mu.Unlock()
	}

	// Scan local .srs files with bounded 2-worker pool
	if len(srsFiles) > 0 {
		ch := make(chan discoveredSRSFile, len(srsFiles))
		for _, f := range srsFiles {
			ch <- f
		}
		close(ch)
		var wg sync.WaitGroup
		for w := 0; w < 2; w++ {
			wg.Add(1)
			go func() {
				defer wg.Done()
				for f := range ch {
					rules, err := loadHeadlessRulesFromFile(f.path)
					if err != nil || len(rules) == 0 {
						continue
					}
					hit, via := matchHeadlessRuleList(rules, res.Host, ips, "tcp", 443)
					if hit {
						if via == "" {
							via = "domain"
						}
						addMatch(ruleSetMatchItem{
							Kind:       "srs",
							Name:       f.name,
							File:       f.file,
							Count:      countHeadlessEntries(rules),
							Via:        via,
							Referenced: refs[strings.ToLower(f.name)],
						})
					}
				}
			}()
		}
		wg.Wait()
	}

	// Scan geosite.db if host is a domain
	if res.Host != "" {
		if gsPath := resolveGeositeDbPath(); gsPath != "" {
			if reader, codes, err := geosites.Open(gsPath); err == nil {
				for _, code := range codes {
					items, rErr := reader.Read(code)
					if rErr != nil || len(items) == 0 {
						continue
					}
					compiled := geosites.Compile(items)
					if matchDomainExact(res.Host, compiled.Domain) ||
						matchDomainSuffix(res.Host, compiled.DomainSuffix) ||
						matchDomainKeyword(res.Host, compiled.DomainKeyword) ||
						matchDomainRegex(res.Host, compiled.DomainRegex) {
						cnt := len(compiled.Domain) + len(compiled.DomainSuffix) + len(compiled.DomainKeyword) + len(compiled.DomainRegex)
						addMatch(ruleSetMatchItem{
							Kind:       "geosite",
							Name:       code,
							File:       geositeDat,
							Count:      cnt,
							Via:        "domain",
							Referenced: refs["geosite:"+strings.ToLower(code)] || refs["geosite-"+strings.ToLower(code)],
						})
					}
				}
				if closer, ok := reader.Upstream().(io.Closer); ok {
					_ = closer.Close()
				}
			}
		}
	}

	// Lookup geoip.db for each IP
	if len(ips) > 0 {
		if gpPath := resolveGeoipDbPath(); gpPath != "" {
			seenCountry := make(map[string]bool)
			for _, ip := range ips {
				code := lookupGeoIPCountryFromPath(gpPath, ip.String())
				if code == "" {
					continue
				}
				lowerCode := strings.ToLower(code)
				if seenCountry[lowerCode] {
					continue
				}
				seenCountry[lowerCode] = true
				addMatch(ruleSetMatchItem{
					Kind:       "geoip",
					Name:       lowerCode,
					File:       geoipDat,
					Count:      0,
					Via:        "ip:" + ip.String(),
					Referenced: refs["geoip:"+lowerCode] || refs["geoip-"+lowerCode],
				})
			}
		}
	}

	slices.SortFunc(res.Matches, func(a, b ruleSetMatchItem) int {
		if a.Referenced != b.Referenced {
			if a.Referenced {
				return -1
			}
			return 1
		}
		if a.Kind != b.Kind {
			return strings.Compare(a.Kind, b.Kind)
		}
		return strings.Compare(a.Name, b.Name)
	})
	res.ElapsedMs = float64(time.Since(started).Microseconds()) / 1000.0
	return res
}

// LookupRuleSetsJSON searches all local SRS files, GeoSite categories, and GeoIP DB for a target domain/IP.
func LookupRuleSetsJSON(activeBox *BoxInstance, paramsJson string) string {
	var p struct {
		Target    string `json:"target"`
		ResolveIP bool   `json:"resolveIp"`
	}
	p.ResolveIP = true
	_ = json.Unmarshal([]byte(paramsJson), &p)
	res := runLookupRuleSets(activeBox, p.Target, p.ResolveIP)
	out, _ := json.Marshal(res)
	return string(out)
}

// InspectRuleSetSampleJSON returns sample rule entries from a local SRS or GeoSite rule-set.
func InspectRuleSetSampleJSON(kind string, name string, limit int32) string {
	maxItems := int(limit)
	if maxItems <= 0 || maxItems > 200 {
		maxItems = 50
	}
	res := ruleSetSampleResult{
		Kind:    kind,
		Name:    name,
		Samples: []string{},
	}
	switch strings.ToLower(strings.TrimSpace(kind)) {
	case "srs":
		for _, f := range discoverLocalSRSFiles() {
			if strings.EqualFold(f.name, name) {
				rules, err := loadHeadlessRulesFromFile(f.path)
				if err != nil {
					res.Error = err.Error()
				} else {
					res.Total = countHeadlessEntries(rules)
					collectHeadlessSamples(rules, maxItems, &res.Samples)
				}
				break
			}
		}
	case "geosite":
		if gsPath := resolveGeositeDbPath(); gsPath != "" {
			if rules, err := loadGeoSiteRules(gsPath, name); err == nil {
				res.Total = countHeadlessEntries(rules)
				collectHeadlessSamples(rules, maxItems, &res.Samples)
			} else {
				res.Error = err.Error()
			}
		}
	case "geoip":
		if gpPath := resolveGeoipDbPath(); gpPath != "" {
			if rules, err := loadGeoIPRules(gpPath, name); err == nil {
				res.Total = countHeadlessEntries(rules)
				collectHeadlessSamples(rules, maxItems, &res.Samples)
			} else {
				res.Error = err.Error()
			}
		}
	}
	out, _ := json.Marshal(res)
	return string(out)
}
