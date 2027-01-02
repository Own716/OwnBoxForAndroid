package libcore

import (
	"context"
	"encoding/json"
	"strings"
	"testing"

	box "github.com/sagernet/sing-box"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing/service"
)

func TestEffectiveConfigCaptureBoundaries(t *testing.T) {
	var nilBox *BoxInstance
	if got := nilBox.GetEffectiveConfigJSON(); got != "" {
		t.Fatalf("nil BoxInstance GetEffectiveConfigJSON() = %q, want empty", got)
	}

	prev := GetLastEffectiveConfigJSON()
	t.Cleanup(func() { lastEffectiveConfigJSON.Store(prev) })

	lastEffectiveConfigJSON.Store("sentinel")

	testCfg := `{
		"log": {"disabled": true},
		"outbounds": [{"type": "direct", "tag": "direct"}],
		"route": {"final": "direct"}
	}`
	testInst, err := NewTestSingBoxInstance(testCfg, nil)
	if err != nil {
		t.Fatalf("NewTestSingBoxInstance() failed: %v", err)
	}
	defer testInst.Close()

	if got := testInst.GetEffectiveConfigJSON(); got != "" {
		t.Fatalf("URLTest instance GetEffectiveConfigJSON() = %q, want empty", got)
	}
	if got := GetLastEffectiveConfigJSON(); got != "sentinel" {
		t.Fatalf("NewTestSingBoxInstance() overwrote lastEffectiveConfigJSON: got %q, want %q", got, "sentinel")
	}

	if _, err := newSingBoxInstance("{invalid", nil, true, nil); err == nil {
		t.Fatalf("expected decode error for invalid JSON")
	}
	if got := GetLastEffectiveConfigJSON(); got != "" {
		t.Fatalf("failed main decode left stale lastEffectiveConfigJSON: got %q, want empty", got)
	}
}

func TestEffectiveConfigMarshalAfterSanitization(t *testing.T) {
	raw := `{
		"log": {"disabled": true},
		"inbounds": [{
			"type": "tun",
			"tag": "tun-in",
			"address": ["172.19.0.1/30"],
			"stack": "gvisor"
		}],
		"outbounds": [{"type": "direct", "tag": "direct"}],
		"route": {"final": "direct"}
	}`
	sanitized := sanitizeTunStack(migrateLegacyTLS(raw))
	if !strings.Contains(sanitized, `"stack": "go"`) || strings.Contains(sanitized, "gvisor") {
		t.Fatalf("sanitizeTunStack() did not rewrite gvisor to go: %s", sanitized)
	}
	ctx := box.Context(
		context.Background(),
		nekoboxAndroidInboundRegistry(),
		wrapOutboundRegistry(nekoboxAndroidOutboundRegistry()),
		nekoboxAndroidEndpointRegistry(),
		nekoboxAndroidDNSTransportRegistry(nil),
		nekoboxAndroidServiceRegistry(),
		nekoboxAndroidCertificateProviderRegistry(),
	)
	ctx = service.ContextWithDefaultRegistry(ctx)

	var options option.Options
	if err := options.UnmarshalJSONContext(ctx, []byte(sanitized)); err != nil {
		t.Fatalf("UnmarshalJSONContext() failed: %v", err)
	}
	sanitizeOutboundsWithEndpoints(options.Outbounds, options.Endpoints)
	sanitizeConfigOptions(&options)

	encoded, err := options.MarshalJSONContext(ctx)
	if err != nil {
		t.Fatalf("MarshalJSONContext() failed: %v", err)
	}
	if !json.Valid(encoded) {
		t.Fatalf("MarshalJSONContext() produced invalid JSON: %s", string(encoded))
	}
	encodedStr := string(encoded)
	if strings.Contains(encodedStr, "gvisor") {
		t.Fatalf("marshaled config still contains gvisor: %s", encodedStr)
	}
	if !strings.Contains(encodedStr, `"type":"tun"`) || !strings.Contains(encodedStr, `"tag":"tun-in"`) {
		t.Fatalf("marshaled config missing tun inbound: %s", encodedStr)
	}
}
