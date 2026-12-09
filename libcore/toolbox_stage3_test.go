package libcore

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"
)

func TestNormalizeTrafficHost(t *testing.T) {
	cases := []struct {
		in   string
		want string
	}{
		{"sub.api.github.com.", "github.com"},
		{"WWW.GOOGLE.COM", "google.com"},
		{"1.1.1.1", "1.1.1.1"},
		{"::ffff:8.8.8.8", "8.8.8.8"},
		{"", ""},
	}
	for _, tc := range cases {
		if got := normalizeTrafficHost(tc.in); got != tc.want {
			t.Fatalf("normalizeTrafficHost(%q) = %q, want %q", tc.in, got, tc.want)
		}
	}
}

func TestLookupIPDetailDirectValidation(t *testing.T) {
	res := LookupIPDetailDirectJSON("not-an-ip", 500)
	var parsed toolboxIPDetailResult
	if err := json.Unmarshal([]byte(res), &parsed); err != nil {
		t.Fatalf("invalid json: %v", err)
	}
	if parsed.Error == "" {
		t.Fatalf("expected error for invalid IP input, got %+v", parsed)
	}
}

func TestDoBoxHTTPProbeLoopback(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("X-Region-Test", "SG")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte("loc=SG\nip=203.0.113.10\n"))
	}))
	defer srv.Close()

	res := doBoxHTTPProbe(&http.Client{Timeout: 2 * time.Second}, srv.URL, "OwnBox-Test/1.0")
	if res.Error != "" {
		t.Fatalf("unexpected probe error: %s", res.Error)
	}
	if res.StatusCode != 200 {
		t.Fatalf("statusCode = %d, want 200", res.StatusCode)
	}
	if res.Headers["x-region-test"] != "SG" {
		t.Fatalf("missing header x-region-test: %+v", res.Headers)
	}
}

func TestProbeHTTPWithBoxNilInstance(t *testing.T) {
	raw := ProbeHTTPWithBox(nil, "https://example.com", "", true, 1000)
	var parsed toolboxHTTPProbeResult
	if err := json.Unmarshal([]byte(raw), &parsed); err != nil {
		t.Fatalf("invalid json: %v", err)
	}
	if parsed.Error == "" {
		t.Fatalf("expected error for nil box instance")
	}
}
