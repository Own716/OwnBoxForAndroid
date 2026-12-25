package libcore

import (
	"testing"

	"libcore/protocol/autoselect"
	"libcore/protocol/vless"
	"libcore/protocol/vless/xhttp"

	"github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/option"
)

func testFingerprintTLS(fp string) *option.OutboundTLSOptions {
	return &option.OutboundTLSOptions{
		Enabled: true, ServerName: "test.example",
		UTLS: &option.OutboundUTLSOptions{Enabled: true, Fingerprint: fp},
	}
}

func TestUnsafeFingerprintCompatibility(t *testing.T) {
	plain := testFingerprintTLS(" Unsafe ")
	reality := testFingerprintTLS("unsafe")
	reality.Reality = &option.OutboundRealityOptions{Enabled: true, PublicKey: "key", ShortID: "0123"}
	download := &xhttp.V2RayXHTTPDownloadOptions{}
	download.TLS = testFingerprintTLS("unsafe")
	download.TLS.Insecure = true
	v := &vless.VLESSOutboundOptions{TLS: plain, Transport: &vless.V2RayTransportOptions{}}
	v.Transport.XHTTPOptions.Download = download
	trojan := &option.TrojanOutboundOptions{}
	trojan.TLS = reality
	sanitizeOutbounds([]option.Outbound{{Type: "vless", Options: v}, {Type: "trojan", Options: trojan}})
	if plain.UTLS != nil || !plain.Enabled || plain.Insecure || plain.ServerName != "test.example" {
		t.Fatal("expected native TLS without changing verification or SNI")
	}
	if download.TLS.UTLS != nil || !download.TLS.Insecure {
		t.Fatal("XHTTP download TLS settings not preserved")
	}
	if reality.UTLS == nil || !reality.UTLS.Enabled || reality.UTLS.Fingerprint != "chrome" ||
		reality.Insecure || reality.Reality.PublicKey != "key" || reality.Reality.ShortID != "0123" {
		t.Fatal("expected REALITY to retain its keys and use Chrome")
	}
}

func TestUnsupportedFingerprintIsolatedOnlyWithAlternatives(t *testing.T) {
	bad := &vless.VLESSOutboundOptions{TLS: testFingerprintTLS("unknown-test")}
	good := &vless.VLESSOutboundOptions{TLS: testFingerprintTLS("firefox")}
	group := &autoselect.AutoSelectOptions{Outbounds: []option.OutboundReference{{Tag: "bad"}}}
	out := []option.Outbound{
		{Type: "vless", Tag: "bad", Options: bad},
		{Type: "vless", Tag: "good", Options: good},
		{Type: "autoselect", Tag: "group", Options: group},
	}
	sanitizeOutbounds(out)
	if out[0].Type != "vless" || len(group.Outbounds) != 1 || group.Outbounds[0].Tag != "bad" {
		t.Fatal("must not route an invalid group to direct")
	}
	group.Outbounds = []option.OutboundReference{{Tag: "bad"}, {Tag: "good"}}
	sanitizeOutbounds(out)
	if out[0].Type != constant.TypeBlock || out[0].Tag != "bad" || len(group.Outbounds) != 1 || group.Outbounds[0].Tag != "good" {
		t.Fatal("only the unsupported member should be isolated")
	}
	if good.TLS.UTLS.Fingerprint != "firefox" || bad.TLS.UTLS.Fingerprint != "unknown-test" {
		t.Fatal("unexpected fingerprint rewrite")
	}
}

func TestVersionedUTLSFingerprintAliasesNormalized(t *testing.T) {
	cases := map[string]string{
		"chrome120":    "chrome",
		"Chrome133":    "chrome",
		"chrome_auto":  "chrome",
		"firefox120":   "firefox",
		"firefox148":   "firefox",
		"firefox_auto": "firefox",
		"safari16":     "safari",
		"safari_auto":  "safari",
		"edge_auto":    "edge",
		"ios_auto":     "ios",
		"android_auto": "android",
	}
	for input, expected := range cases {
		tlsOpts := testFingerprintTLS(input)
		if !normalizeUTLSFingerprint(tlsOpts) {
			t.Fatalf("expected alias %q to be supported", input)
		}
		if tlsOpts.UTLS.Fingerprint != expected {
			t.Fatalf("alias %q normalized to %q, want %q", input, tlsOpts.UTLS.Fingerprint, expected)
		}
	}
	unknown := testFingerprintTLS("unknown-test")
	if normalizeUTLSFingerprint(unknown) {
		t.Fatal("expected unknown fingerprint to remain rejected")
	}
}
