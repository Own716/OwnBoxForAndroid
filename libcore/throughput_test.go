package libcore

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/sagernet/sing-box/option"
)

func TestLegacyTLSFragmentMigration(t *testing.T) {
	const legacy = `{"version":9007199254740993,"outbounds":[{"tls":{"enabled":true,"fragment":true,"record_fragment":true,"fragment_fallback_delay":"75ms"}},{"tls":{"fragment":"disorder"}}]}`
	got := migrateLegacyTLS(legacy)
	var cfg struct {
		Outbounds []struct {
			TLS json.RawMessage `json:"tls"`
		} `json:"outbounds"`
	}
	if err := json.Unmarshal([]byte(got), &cfg); err != nil || len(cfg.Outbounds) != 2 || !strings.Contains(got, "9007199254740993") {
		t.Fatalf("unexpected migration: %s", got)
	}
	for i, want := range []string{"segment", "disorder"} {
		var tls option.OutboundTLSOptions
		if err := tls.UnmarshalJSONContext(context.Background(), cfg.Outbounds[i].TLS); err != nil || string(tls.Fragment) != want {
			t.Fatalf("outbound %d: %v, %v", i, tls.Fragment, err)
		}
		if i == 0 && time.Duration(tls.FragmentFallbackDelay) != 75*time.Millisecond {
			t.Fatal("lost custom fallback delay")
		}
	}
	for _, raw := range []string{got, legacy + " trailing", `{"outbounds":[{"tls":{"fragment":false,"record_fragment":true}}]}`, `{"outbounds":[{"tls":{"fragment":"record","record_fragment":false}}]}`} {
		if migrateLegacyTLS(raw) != raw {
			t.Fatalf("modified unrelated settings: %s", raw)
		}
	}
}

func TestToolboxSpeedProxyLossNeverStartsDirect(t *testing.T) {
	proxy := false
	for _, run := range []func(*toolboxSpeedTester, context.Context){(*toolboxSpeedTester).probeOnly, (*toolboxSpeedTester).run} {
		tester := newToolboxSpeedTester(ToolboxSpeedTestParams{Direct: &proxy}, true, nil)
		run(tester, context.Background())
		if state := tester.snapshot(); state.Direct || state.Outbound == "DIRECT" || state.Error != tbSpeedErrorRoute || state.Bytes != 0 {
			t.Fatalf("route not honored: %+v", state)
		}
	}
	direct := true
	tester := newToolboxSpeedTester(ToolboxSpeedTestParams{Direct: &direct}, false, nil)
	defer tester.close()
	if !tester.snapshot().Direct {
		t.Fatal("explicit direct run was blocked")
	}
}

func TestToolboxSpeedProtocolFallbackPreservesPreference(t *testing.T) {
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { w.WriteHeader(http.StatusOK) }))
	defer server.Close()
	tester := newToolboxSpeedTester(ToolboxSpeedTestParams{Protocol: "h2"}, true, nil)
	defer tester.close()
	tester.setupProtocolClients(context.Background(), &tbSpeedTarget{latencyURL: server.URL})
	if s := tester.snapshot(); !s.Fallback || s.Protocol != "h1" || tester.params.Protocol != "h2" {
		t.Fatalf("expected HTTP/1.1 fallback with HTTP/2 preference retained: %+v", s)
	}
}

func TestToolboxSpeedWarmConnectionKeepsSettings(t *testing.T) {
	for _, streams := range []int{1, 8} {
		tester := newToolboxSpeedTester(ToolboxSpeedTestParams{Protocol: "h1", Streams: streams, Duration: 15, UseSystemDns: true}, true, nil)
		tester.setupProtocolClients(context.Background(), &tbSpeedTarget{})
		if tester.load[0].Transport != tester.latency.Transport || tester.load[0].Transport == tester.probe.Transport || tester.load[0].Timeout != 0 || tester.latency.Timeout == 0 {
			t.Fatal("idle connection not shared or probes not isolated")
		}
		if tester.params.Streams != streams || tester.params.Duration != 15 || !tester.params.UseSystemDns || tester.snapshot().Protocol != "h1" || tester.snapshot().Fallback {
			t.Fatal("changed settings")
		}
		tester.close()
	}
}

func TestToolboxSpeedConfirmedUploadWindow(t *testing.T) {
	start := time.Now()
	totals := tbUploadTotals{start: start, deadline: start.Add(3 * time.Second), intervals: make([]float64, 30)}
	totals.accept(start, start.Add(2*time.Second), 20000000)
	totals.accept(start.Add(time.Second), start.Add(2*time.Second), 5000000)
	totals.accept(start.Add(2*time.Second), start.Add(4*time.Second), 10000000)
	samples := totals.uploadSamples(3 * time.Second)
	if samples[10].bytes != 10000000 || samples[30].bytes != 25000000 || tbPeakMbps(samples) != 120 || tbPeakMbps(samples[:9]) != 0 {
		t.Fatalf("wrong upload windows: %+v", samples)
	}
}

func TestToolboxSpeedMixedUploadResponses(t *testing.T) {
	var attempts atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method == http.MethodPost {
			_, _ = io.Copy(io.Discard, r.Body)
			if attempts.Add(1) > 1 {
				w.WriteHeader(http.StatusForbidden)
				return
			}
		}
		w.WriteHeader(http.StatusNoContent)
	}))
	defer srv.Close()
	tester := newToolboxSpeedTester(ToolboxSpeedTestParams{Streams: 1, Duration: 3}, true, nil)
	defer tester.close()
	tester.setupProtocolClients(context.Background(), &tbSpeedTarget{})
	_, confirmed, _ := tester.measurePhase(context.Background(), tbSpeedPhaseUpload, &tbSpeedTarget{uploadURL: srv.URL, latencyURL: srv.URL}, true)
	if attempts.Load() < 2 || confirmed != tbUploadInitialBytes || tester.snapshot().Bytes <= confirmed {
		t.Fatalf("attempts %d, confirmed %d, traffic %d", attempts.Load(), confirmed, tester.snapshot().Bytes)
	}
}

func TestToolboxSpeedSlowUploadGetsAcknowledged(t *testing.T) {
	// A 10 MB POST per stream would not finish within the three-second run.
	tester := newToolboxSpeedTester(ToolboxSpeedTestParams{Streams: 8, Duration: 3}, true, nil)
	defer tester.close()
	const endpoint = "https://slow.invalid/"
	var accepted atomic.Int64
	client := &http.Client{Transport: toolboxRegionTransport(func(r *http.Request) (*http.Response, error) {
		if r.Method == http.MethodPost {
			defer r.Body.Close()
			if _, err := io.Copy(io.Discard, r.Body); err != nil {
				return nil, err
			}
			if !sleepPhaseCtx(r.Context(), 100*time.Millisecond+time.Duration(r.ContentLength)*time.Second/250_000) {
				return nil, r.Context().Err()
			}
			accepted.Add(r.ContentLength)
		}
		return &http.Response{StatusCode: http.StatusNoContent, Body: http.NoBody, Request: r}, nil
	})}
	tester.load, tester.probe = []*http.Client{client}, client
	target := &tbSpeedTarget{uploadURL: endpoint, latencyURL: endpoint}
	_, confirmed, _ := tester.measurePhase(context.Background(), tbSpeedPhaseUpload, target, true)
	if confirmed <= 0 || confirmed > accepted.Load() || tester.snapshot().Upload <= 0 {
		t.Fatalf("confirmed %d, accepted %d, upload %f", confirmed, accepted.Load(), tester.snapshot().Upload)
	}
}

func TestToolboxSpeedPayloadValidation(t *testing.T) {
	for _, tc := range []struct {
		mime, body      string
		upload, invalid bool
	}{
		{"text/html; charset=UTF-8", "Sign in", true, true},
		{"text/html", "<html>blocked</html>", false, true},
		{"application/octet-stream", "<!DOCTYPE html><html>", true, true},
		{"application/json", `{"ok":true}`, true, false},
		{"application/json", `{"error":"timeout"}`, false, true},
		{"", "", true, false},
		{"", "", false, true},
		{"application/octet-stream", "binary data", false, false},
	} {
		h := http.Header{"Content-Type": {tc.mime}}
		if tbInvalidSpeedPayload(h, []byte(tc.body), tc.upload) != tc.invalid {
			t.Errorf("unexpected classification: %+v", tc)
		}
	}
}

func TestToolboxSpeedAutoRegionUsesDetectedCountry(t *testing.T) {
	for _, mode := range []string{"auto", ""} {
		tester := newToolboxSpeedTester(ToolboxSpeedTestParams{Provider: "speedtest", ServerCountry: mode}, true, nil)
		defer tester.close()
		tester.client.Transport = toolboxRegionTransport(func(r *http.Request) (*http.Response, error) {
			if r.URL.Hostname() == "api-ipv4.ip.sb" {
				return toolboxRegionResponse(200, `{"ip":"192.0.2.1","country_code":"CN"}`), nil
			}
			if r.URL.Query().Get("search") == "China" {
				return toolboxRegionResponse(200, `[{"host":"local.invalid","cc":"CN"}]`), nil
			}
			return toolboxRegionResponse(200, `[{"host":"foreign.invalid","cc":"US"}]`), nil
		})
		servers, err := tester.speedtestNetCandidates(context.Background(), "")
		if err != nil || len(servers) != 1 || (servers[0].Cc == "CN") != (mode == "auto") {
			t.Errorf("region %q: %v, %v", mode, servers, err)
		}
	}
}
