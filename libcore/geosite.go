package libcore

import (
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"

	geosites "github.com/sagernet/sing-box/common/geosite"
	C "github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/option"
)

type geosite struct {
	geositeReader *geosites.Reader
}

func (g *geosite) Open(path string) error {
	geositeReader, _, err := geosites.Open(path)
	g.geositeReader = geositeReader
	return err
}

func (g *geosite) Rules(code string) ([]option.HeadlessRule, error) {
	sourceSet, err := g.geositeReader.Read(code)
	if err != nil {
		return nil, fmt.Errorf("failed to read geosite code %s :%w", code, err)
	}

	if len(sourceSet) == 0 {
		return nil, fmt.Errorf("empty geosite code %s", code)
	}
	var headlessRule option.DefaultHeadlessRule

	defaultRule := geosites.Compile(sourceSet)

	headlessRule.Domain = defaultRule.Domain
	headlessRule.DomainSuffix = defaultRule.DomainSuffix
	headlessRule.DomainKeyword = defaultRule.DomainKeyword
	headlessRule.DomainRegex = defaultRule.DomainRegex

	return []option.HeadlessRule{
		{
			Type:           C.RuleTypeDefault,
			DefaultOptions: headlessRule,
		},
	}, nil
}

// loadGeoSiteRules 从 geosite.db 读取指定代码的规则
// （替代 fork 的 nekoutils.GetGeoSiteHeadlessRules 钩子）。
func loadGeoSiteRules(dbPath string, code string) ([]option.HeadlessRule, error) {
	g := new(geosite)
	if err := g.Open(dbPath); err != nil {
		return nil, err
	}
	if g.geositeReader != nil {
		defer func() {
			if closer, ok := g.geositeReader.Upstream().(io.Closer); ok {
				_ = closer.Close()
			}
		}()
	}
	return g.Rules(code)
}

func resolveGeositeDbPath() string {
	if externalAssetsPath != "" {
		p := filepath.Join(externalAssetsPath, geositeDat)
		if info, err := os.Stat(p); err == nil && !info.IsDir() && info.Size() > 0 {
			return p
		}
	}
	EnsureGeoAssets()
	candidates := make([]string, 0, 2)
	if externalAssetsPath != "" {
		candidates = append(candidates, filepath.Join(externalAssetsPath, geositeDat))
	}
	if internalAssetsPath != "" {
		candidates = append(candidates, filepath.Join(internalAssetsPath, geositeDat))
	}
	for _, p := range candidates {
		if info, err := os.Stat(p); err == nil && !info.IsDir() && info.Size() > 0 {
			return p
		}
	}
	return ""
}

// HasGeositeCode checks whether the given category code has entries in the local offline geosite.db.
func HasGeositeCode(code string) bool {
	trimmed := strings.ToLower(strings.TrimSpace(code))
	if trimmed == "" {
		return false
	}
	dbPath := resolveGeositeDbPath()
	if dbPath == "" {
		return false
	}
	g := new(geosite)
	if err := g.Open(dbPath); err != nil {
		return false
	}
	if g.geositeReader != nil {
		defer func() {
			if closer, ok := g.geositeReader.Upstream().(io.Closer); ok {
				_ = closer.Close()
			}
		}()
	}
	items, err := g.geositeReader.Read(trimmed)
	return err == nil && len(items) > 0
}
