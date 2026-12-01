package libcore

import (
	"net/netip"
	"path/filepath"
	"testing"
)

func TestNormalizeGeoIPCountryCode(t *testing.T) {
	cases := map[string]string{
		"us":      "US",
		" JP ":    "JP",
		"uk":      "GB",
		"private": "",
		"cn":      "CN",
		"12":      "",
		"":        "",
	}
	for input, want := range cases {
		if got := normalizeGeoIPCountryCode(input); got != want {
			t.Fatalf("normalizeGeoIPCountryCode(%q) = %q, want %q", input, got, want)
		}
	}
}

func TestIsLookupablePublicAddr(t *testing.T) {
	valid := []string{"1.1.1.1", "8.8.8.8", "2606:4700:4700::1111"}
	for _, s := range valid {
		addr := netip.MustParseAddr(s)
		if !isLookupablePublicAddr(addr) {
			t.Fatalf("expected %s to be lookupable", s)
		}
	}

	invalid := []string{
		"127.0.0.1",
		"10.0.0.1",
		"192.168.1.1",
		"172.16.0.1",
		"100.64.0.1",
		"198.18.0.5",
		"fc00::1",
		"::1",
	}
	for _, s := range invalid {
		addr := netip.MustParseAddr(s)
		if isLookupablePublicAddr(addr) {
			t.Fatalf("expected %s NOT to be lookupable", s)
		}
	}
}

func TestLookupGeoIPCountryFromMissingPathReturnsEmpty(t *testing.T) {
	missing := filepath.Join(t.TempDir(), "missing-geoip.db")
	if got := lookupGeoIPCountryFromPath(missing, "1.1.1.1"); got != "" {
		t.Fatalf("expected empty country for missing DB, got %q", got)
	}
	if got := lookupGeoIPCountryFromPath(missing, "not-an-ip"); got != "" {
		t.Fatalf("expected empty country for invalid IP, got %q", got)
	}
}
