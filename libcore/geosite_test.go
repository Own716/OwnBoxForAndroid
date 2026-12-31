package libcore

import (
	"bytes"
	"os"
	"path/filepath"
	"testing"

	geosites "github.com/sagernet/sing-box/common/geosite"
)

func TestGeositeRejectsEmptyCountryCategory(t *testing.T) {
	old := externalAssetsPath
	externalAssetsPath = t.TempDir()
	t.Cleanup(func() { externalAssetsPath = old })
	var buf bytes.Buffer
	err := geosites.Write(&buf, map[string][]geosites.Item{
		"ir":          {},
		"category-ir": {{Value: "example.ir"}},
	})
	if err != nil {
		t.Fatal(err)
	}
	path := filepath.Join(externalAssetsPath, geositeDat)
	if err := os.WriteFile(path, buf.Bytes(), 0600); err != nil {
		t.Fatal(err)
	}
	if HasGeositeCode("ir") || HasGeositeCode("missing") || !HasGeositeCode("category-ir") {
		t.Fatal("only populated categories should be available")
	}
	if _, err := loadGeoSiteRules(path, "ir"); err == nil {
		t.Fatal("empty code must not compile to a match-all rule")
	}
}
