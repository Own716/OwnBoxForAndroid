package libcore

import (
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
)

func TestSubscriptionProxyUnavailable(t *testing.T) {
	var hits atomic.Int32
	dst := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { hits.Add(1); w.WriteHeader(204) }))
	defer dst.Close()
	for _, authFailed := range []bool{false, true} {
		l, err := net.Listen("tcp", "127.0.0.1:0")
		if err != nil {
			t.Fatal(err)
		}
		port := int32(l.Addr().(*net.TCPAddr).Port)
		if authFailed {
			go func() {
				c, err := l.Accept()
				if err != nil {
					return
				}
				defer c.Close()
				var b [6]byte
				_, _ = c.Read(b[:])
				_, _ = c.Write([]byte{5, 255})
			}()
		} else {
			l.Close()
		}
		c := NewHttpClient()
		c.RequireProxy()
		c.TrySocks5(port, "test", "synthetic")
		req := c.NewRequest()
		if err := req.SetURL(dst.URL); err != nil {
			t.Fatal(err)
		}
		resp, err := req.Execute()
		if resp != nil {
			_, _ = resp.GetContent()
		}
		c.Close()
		l.Close()
		if n := hits.Swap(0); n != 0 || err == nil {
			t.Errorf("rejected=%t direct requests=%d error=%v", authFailed, n, err)
		}
	}
}
func TestSubscriptionCrossOrigin(t *testing.T) {
	var hits atomic.Int32
	sink := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("X-HWID") != "" || r.Header.Get("Authorization") != "" {
			hits.Add(1)
		}
		w.WriteHeader(204)
	}))
	defer sink.Close()
	src := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { http.Redirect(w, r, sink.URL, http.StatusFound) }))
	defer src.Close()
	c := NewHttpClient()
	defer c.Close()
	req := c.NewRequest()
	if err := req.SetURL(src.URL); err != nil {
		t.Fatal(err)
	}
	req.SetHeader("X-HWID", "synthetic")
	req.SetHeader("Authorization", "Bearer synthetic")
	resp, _ := req.Execute()
	if resp != nil {
		_, _ = resp.GetContent()
	}
	if hits.Load() != 0 {
		t.Fatalf("identity header reached another origin %d time(s)", hits.Load())
	}
}

func TestSubscriptionRequireProxyNoImplicitNetwork(t *testing.T) {
	var hits atomic.Int32
	dst := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { hits.Add(1) }))
	defer dst.Close()
	for _, mode := range []string{"missing", "box-not-running", "direct-conflict", "h3-conflict"} {
		c := NewHttpClient()
		c.RequireProxy()
		switch mode {
		case "box-not-running":
			c.TryBoxOutbound()
		case "direct-conflict":
			c.ForceDirect()
		case "h3-conflict":
			c.TryH3Direct()
		}
		req := c.NewRequest()
		if err := req.SetURL(dst.URL + "/?token=mock-sensitive-marker"); err != nil {
			t.Fatal(err)
		}
		if _, err := req.Execute(); err == nil || strings.Contains(err.Error(), "mock-sensitive-marker") {
			t.Errorf("%s: unsafe error", mode)
		}
		c.Close()
	}
	if hits.Load() != 0 {
		t.Fatalf("direct requests %d", hits.Load())
	}
}
func TestSubscriptionSameOriginRedirect(t *testing.T) {
	var hits atomic.Int32
	dst := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/" {
			http.Redirect(w, r, "/next", http.StatusFound)
			return
		}
		if r.Header.Get("X-HWID") == "synthetic" {
			hits.Add(1)
		}
		w.WriteHeader(204)
	}))
	defer dst.Close()
	c := NewHttpClient()
	defer c.Close()
	req := c.NewRequest()
	if err := req.SetURL(dst.URL); err != nil {
		t.Fatal(err)
	}
	req.SetHeader("X-HWID", "synthetic")
	resp, err := req.Execute()
	if err != nil {
		t.Fatal(err)
	}
	_, _ = resp.GetContent()
	if hits.Load() != 1 {
		t.Fatalf("same origin header count %d", hits.Load())
	}
}
