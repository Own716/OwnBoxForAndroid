package libcore

import (
	"context"
	"errors"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"sync/atomic"
	"testing"

	"github.com/sagernet/sing/common/metadata"
)

func TestBoxProxyUnixSocketRelayWithRequireProxy(t *testing.T) {
	origSock, origMain, origBg := boxProxySocketPath, mainInstance, isBgProcess
	defer func() { boxProxySocketPath, mainInstance, isBgProcess = origSock, origMain, origBg }()

	mainInstance = nil
	isBgProcess = false
	sockPath := filepath.Join(t.TempDir(), "box_proxy_path")
	boxProxySocketPath = sockPath

	var hits atomic.Int32
	dst := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		hits.Add(1)
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte("proxied-ok"))
	}))
	defer dst.Close()

	var relayed atomic.Int32
	srv := serveBoxProxy(sockPath, func(ctx context.Context, network string, dest metadata.Socksaddr) (net.Conn, error) {
		relayed.Add(1)
		var d net.Dialer
		return d.DialContext(ctx, network, dest.String())
	})
	if srv == nil {
		t.Fatal("serveBoxProxy returned nil")
	}

	info, err := os.Stat(sockPath)
	if err != nil {
		srv.Close()
		t.Fatalf("stat socket failed: %v", err)
	}
	if perm := info.Mode().Perm(); perm != 0600 {
		srv.Close()
		t.Fatalf("expected socket perm 0600, got %o", perm)
	}

	c := NewHttpClient()
	defer c.Close()
	c.RequireProxy()
	c.TryBoxOutbound()
	req := c.NewRequest()
	if err := req.SetURL(dst.URL); err != nil {
		srv.Close()
		t.Fatal(err)
	}
	resp, err := req.Execute()
	if err != nil {
		srv.Close()
		t.Fatalf("expected proxied request to succeed, got %v", err)
	}
	body, err := resp.GetContentString()
	if err != nil || body == nil || body.Value != "proxied-ok" {
		srv.Close()
		t.Fatalf("unexpected response body=%v err=%v", body, err)
	}
	if relayed.Load() != 1 || hits.Load() != 1 {
		srv.Close()
		t.Fatalf("expected relayed=1 hits=1, got relayed=%d hits=%d", relayed.Load(), hits.Load())
	}

	if err := srv.Close(); err != nil {
		t.Fatalf("close server failed: %v", err)
	}
	if _, err := os.Stat(sockPath); !os.IsNotExist(err) {
		t.Fatalf("expected socket to be removed after Close, got err=%v", err)
	}
}

func TestBoxProxyUnixSocketUnavailableFailClosed(t *testing.T) {
	origSock, origMain, origBg := boxProxySocketPath, mainInstance, isBgProcess
	defer func() { boxProxySocketPath, mainInstance, isBgProcess = origSock, origMain, origBg }()

	mainInstance = nil
	isBgProcess = false
	boxProxySocketPath = filepath.Join(t.TempDir(), "missing_box_proxy")

	var hits atomic.Int32
	dst := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		hits.Add(1)
		w.WriteHeader(http.StatusOK)
	}))
	defer dst.Close()

	c := NewHttpClient()
	defer c.Close()
	c.RequireProxy()
	c.TryBoxOutbound()
	req := c.NewRequest()
	if err := req.SetURL(dst.URL); err != nil {
		t.Fatal(err)
	}
	_, err := req.Execute()
	if !errors.Is(err, errFailConnectSocks5) {
		t.Fatalf("expected errFailConnectSocks5, got %v", err)
	}
	if hits.Load() != 0 {
		t.Fatalf("expected 0 direct hits, got %d", hits.Load())
	}
}

func TestBoxProxyUpstreamDialFailureDoesNotFallbackAsSocks5Unavailable(t *testing.T) {
	origSock, origMain, origBg := boxProxySocketPath, mainInstance, isBgProcess
	defer func() { boxProxySocketPath, mainInstance, isBgProcess = origSock, origMain, origBg }()

	mainInstance = nil
	isBgProcess = false
	sockPath := filepath.Join(t.TempDir(), "box_proxy_path")
	boxProxySocketPath = sockPath

	var hits atomic.Int32
	dst := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		hits.Add(1)
		w.WriteHeader(http.StatusOK)
	}))
	defer dst.Close()

	srv := serveBoxProxy(sockPath, func(ctx context.Context, network string, dest metadata.Socksaddr) (net.Conn, error) {
		return nil, errors.New("outbound unreachable")
	})
	if srv == nil {
		t.Fatal("serveBoxProxy returned nil")
	}
	defer srv.Close()

	c := NewHttpClient()
	defer c.Close()
	c.RequireProxy()
	c.TryBoxOutbound()
	req := c.NewRequest()
	if err := req.SetURL(dst.URL); err != nil {
		t.Fatal(err)
	}
	_, err := req.Execute()
	if err == nil {
		t.Fatal("expected error when upstream dial fails")
	}
	if errors.Is(err, errFailConnectSocks5) {
		t.Fatalf("upstream failure must not be reported as errFailConnectSocks5: %v", err)
	}
	if hits.Load() != 0 {
		t.Fatalf("expected 0 direct hits, got %d", hits.Load())
	}
}

func TestBoxProxyNonRequiredFallbackWhenUnavailable(t *testing.T) {
	origSock, origMain, origBg := boxProxySocketPath, mainInstance, isBgProcess
	defer func() { boxProxySocketPath, mainInstance, isBgProcess = origSock, origMain, origBg }()

	mainInstance = nil
	isBgProcess = false
	boxProxySocketPath = filepath.Join(t.TempDir(), "missing_box_proxy")

	var hits atomic.Int32
	dst := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		hits.Add(1)
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte("direct-ok"))
	}))
	defer dst.Close()

	c := NewHttpClient()
	defer c.Close()
	c.TryBoxOutbound()
	req := c.NewRequest()
	if err := req.SetURL(dst.URL); err != nil {
		t.Fatal(err)
	}
	resp, err := req.Execute()
	if err != nil {
		t.Fatalf("expected non-required fallback to succeed, got %v", err)
	}
	body, err := resp.GetContentString()
	if err != nil || body == nil || body.Value != "direct-ok" {
		t.Fatalf("unexpected response body=%v err=%v", body, err)
	}
	if hits.Load() != 1 {
		t.Fatalf("expected 1 direct hit, got %d", hits.Load())
	}
}
