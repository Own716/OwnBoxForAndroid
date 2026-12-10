package libcore

import (
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestTopologyProbeRejectsUnverifiedIP(t *testing.T) {
	tests := map[string]string{
		"fl=1\nip=1.1.1.1\n": "1.1.1.1",
		"ip=2606:4700::1111\n": "2606:4700::1111",
		"ip=::ffff:1.1.1.1\n": "1.1.1.1",
		"ip=1.1.1.1\nip=8.8.8.8": "",
		"ip=127.0.0.1": "",
		"ip=100.64.1.1": "",
		"ip=192.0.2.1": "",
		"ip=fc00::1": "",
		"ip=2001:db8::1": "",
		"ip=not-an-address": "",
		"other=1.1.1.1": "",
	}
	for body, want := range tests {
		if got := parseTopologyProbeIP(body); got != want {
			t.Errorf("parse %q: got %q want %q", body, got, want)
		}
	}
}

func TestTopologyProbeReadsOnlySuccessfulBoundedResponse(t *testing.T) {
	for _, tc := range []struct { status int; body, want string }{
		{200, "ip=1.1.1.1\n", "1.1.1.1"},
		{503, "ip=1.1.1.1\n", ""},
		{200, "ip=1.1.1.1\n" + strings.Repeat("x", 8192), ""},
	} {
		func() {
			server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
				w.WriteHeader(tc.status)
				_, _ = fmt.Fprint(w, tc.body)
			}))
			defer server.Close()
			if got := readTopologyProbe(server.Client(), server.URL); got != tc.want {
				t.Errorf("status %d, len %d: got %q want %q", tc.status, len(tc.body), got, tc.want)
			}
		}()
	}
}
