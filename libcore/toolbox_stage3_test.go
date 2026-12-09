package libcore

import (
	"encoding/json"
	"testing"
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
