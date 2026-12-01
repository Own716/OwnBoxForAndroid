package libcore

import (
	"fmt"
	"net"
	"net/netip"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"github.com/oschwald/maxminddb-golang"
	C "github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing/common"
	"github.com/sagernet/sing/common/json/badoption"
)

type geoip struct {
	geoipReader *maxminddb.Reader
}

func (g *geoip) Open(path string) error {
	geoipReader, err := maxminddb.Open(path)
	g.geoipReader = geoipReader
	return err
}

func (g *geoip) Rules(countryCode string) ([]option.HeadlessRule, error) {
	networks := g.geoipReader.Networks(maxminddb.SkipAliasedNetworks)
	var (
		ipNets          []*net.IPNet
		ipNet           *net.IPNet
		nextCountryCode string
		err             error
	)
	for networks.Next() {
		ipNet, err = networks.Network(&nextCountryCode)
		if err != nil {
			return nil, fmt.Errorf("failed to get network: %w", err)
		}
		if strings.EqualFold(nextCountryCode, countryCode) {
			ipNets = append(ipNets, ipNet)
		}
	}
	if err = networks.Err(); err != nil {
		return nil, fmt.Errorf("failed to iterate geoip networks: %w", err)
	}

	if len(ipNets) == 0 {
		return nil, fmt.Errorf("no networks found for country code: %s", countryCode)
	}

	var headlessRule option.DefaultHeadlessRule
	headlessRule.IPCIDR = make([]*badoption.Prefixable, 0, len(ipNets))
	for _, cidr := range ipNets {
		if prefix, err := netip.ParsePrefix(cidr.String()); err == nil {
			headlessRule.IPCIDR = append(headlessRule.IPCIDR, common.Ptr(badoption.Prefixable(prefix)))
		}
	}

	return []option.HeadlessRule{
		{
			Type:           C.RuleTypeDefault,
			DefaultOptions: headlessRule,
		},
	}, nil
}

// loadGeoIPRules 从 geoip.db 读取指定国家代码的规则
// （替代 fork 的 nekoutils.GetGeoIPHeadlessRules 钩子）。
func loadGeoIPRules(dbPath string, code string) ([]option.HeadlessRule, error) {
	g := new(geoip)
	if err := g.Open(dbPath); err != nil {
		return nil, err
	}
	defer g.geoipReader.Close()
	return g.Rules(code)
}

var (
	geoipCacheMu     sync.Mutex
	geoipCachePath   string
	geoipCacheMod    time.Time
	geoipCacheSize   int64
	geoipCacheReader *maxminddb.Reader

	geoipCgnatPrefix = netip.MustParsePrefix("100.64.0.0/10")
)

func normalizeGeoIPCountryCode(raw string) string {
	code := strings.ToUpper(strings.TrimSpace(raw))
	if code == "UK" {
		code = "GB"
	}
	if len(code) != 2 || code[0] < 'A' || code[0] > 'Z' || code[1] < 'A' || code[1] > 'Z' {
		return ""
	}
	return code
}

func isLookupablePublicAddr(addr netip.Addr) bool {
	if !addr.IsValid() {
		return false
	}
	addr = addr.Unmap()
	if addr.IsUnspecified() || addr.IsLoopback() || addr.IsPrivate() ||
		addr.IsLinkLocalUnicast() || addr.IsLinkLocalMulticast() || addr.IsMulticast() ||
		!addr.IsGlobalUnicast() {
		return false
	}
	if isFakeIPAddr(addr) || geoipCgnatPrefix.Contains(addr) {
		return false
	}
	return true
}

func lookupGeoIPCountryFromPath(dbPath string, rawIP string) string {
	trimmed := strings.TrimSpace(rawIP)
	trimmed = strings.TrimPrefix(trimmed, "[")
	trimmed = strings.TrimSuffix(trimmed, "]")
	if idx := strings.IndexByte(trimmed, '%'); idx >= 0 {
		trimmed = trimmed[:idx]
	}
	addr, err := netip.ParseAddr(trimmed)
	if err != nil || !isLookupablePublicAddr(addr) {
		return ""
	}
	addr = addr.Unmap()
	if dbPath == "" {
		return ""
	}

	geoipCacheMu.Lock()
	defer geoipCacheMu.Unlock()

	info, err := os.Stat(dbPath)
	if err != nil || info.IsDir() {
		return ""
	}
	if geoipCacheReader == nil ||
		geoipCachePath != dbPath ||
		!geoipCacheMod.Equal(info.ModTime()) ||
		geoipCacheSize != info.Size() {
		reader, openErr := maxminddb.Open(dbPath)
		if openErr != nil {
			return ""
		}
		if geoipCacheReader != nil {
			_ = geoipCacheReader.Close()
		}
		geoipCacheReader = reader
		geoipCachePath = dbPath
		geoipCacheMod = info.ModTime()
		geoipCacheSize = info.Size()
	}

	ip := net.IP(addr.AsSlice())
	var directCode string
	if err := geoipCacheReader.Lookup(ip, &directCode); err == nil {
		if iso := normalizeGeoIPCountryCode(directCode); iso != "" {
			return iso
		}
	}

	var structured struct {
		Country struct {
			ISOCode string `maxminddb:"iso_code"`
		} `maxminddb:"country"`
		RegisteredCountry struct {
			ISOCode string `maxminddb:"iso_code"`
		} `maxminddb:"registered_country"`
	}
	if err := geoipCacheReader.Lookup(ip, &structured); err == nil {
		if iso := normalizeGeoIPCountryCode(structured.Country.ISOCode); iso != "" {
			return iso
		}
		if iso := normalizeGeoIPCountryCode(structured.RegisteredCountry.ISOCode); iso != "" {
			return iso
		}
	}
	return ""
}

func resolveGeoipDbPath() string {
	if externalAssetsPath != "" {
		p := filepath.Join(externalAssetsPath, geoipDat)
		if info, err := os.Stat(p); err == nil && !info.IsDir() && info.Size() > 0 {
			return p
		}
	}
	EnsureGeoAssets()
	candidates := make([]string, 0, 2)
	if externalAssetsPath != "" {
		candidates = append(candidates, filepath.Join(externalAssetsPath, geoipDat))
	}
	if internalAssetsPath != "" {
		candidates = append(candidates, filepath.Join(internalAssetsPath, geoipDat))
	}
	for _, p := range candidates {
		if info, err := os.Stat(p); err == nil && !info.IsDir() && info.Size() > 0 {
			return p
		}
	}
	return ""
}

// HasGeoipDb reports whether a readable non-empty offline geoip.db is present.
func HasGeoipDb() bool {
	return resolveGeoipDbPath() != ""
}

// LookupGeoIPCountry looks up the 2-letter ISO country code for a public IP address
// using the local offline geoip.db without performing any network requests.
func LookupGeoIPCountry(ip string) string {
	dbPath := resolveGeoipDbPath()
	if dbPath == "" {
		return ""
	}
	return lookupGeoIPCountryFromPath(dbPath, ip)
}
