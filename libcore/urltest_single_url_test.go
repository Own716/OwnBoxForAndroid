package libcore

import (
	"context"
	"net/http"
	"net/http/httptest"
	"sync/atomic"
	"testing"
	"time"

	box "github.com/sagernet/sing-box"
	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/adapter/outbound"
	singUrltest "github.com/sagernet/sing-box/common/urltest"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	N "github.com/sagernet/sing/common/network"
)

func TestUrlTestDirectSingleURLAndTotalTimeout(t *testing.T) {
	t.Run("http500FailsWithoutFallback", func(t *testing.T) {
		var hits atomic.Int32
		srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			hits.Add(1)
			w.WriteHeader(http.StatusInternalServerError)
		}))
		defer srv.Close()

		_, err := UrlTest(nil, srv.URL+"/generate_204", 1000)
		if err == nil {
			t.Fatalf("expected HTTP 500 error")
		}
		if hits.Load() != 2 {
			// HEAD + GET on the same single URL only; never any fallback URL.
			t.Fatalf("expected only HEAD+GET on single URL (2 hits), got %d", hits.Load())
		}
	})

	t.Run("hangingServerRespectsSingleDeadline", func(t *testing.T) {
		srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			<-r.Context().Done()
		}))
		defer srv.Close()

		start := time.Now()
		_, err := UrlTest(nil, srv.URL+"/generate_204", 1000)
		if err == nil {
			t.Fatalf("expected timeout error")
		}
		if elapsed := time.Since(start); elapsed > 1800*time.Millisecond {
			t.Fatalf("expected direct UrlTest to honor 1000ms total timeout, took %v", elapsed)
		}
	})

	t.Run("slowPass1PreservedWhenPass2TimesOut", func(t *testing.T) {
		var hits atomic.Int32
		srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			if hits.Add(1) == 1 {
				time.Sleep(700 * time.Millisecond)
				w.WriteHeader(http.StatusNoContent)
				return
			}
			time.Sleep(800 * time.Millisecond)
			w.WriteHeader(http.StatusNoContent)
		}))
		defer srv.Close()

		lat, err := UrlTest(nil, srv.URL+"/generate_204", 1000)
		if err != nil {
			t.Fatalf("expected pass1 latency to be preserved, got err: %v", err)
		}
		if lat < 600 {
			t.Fatalf("expected pass1 latency >= 600ms, got %dms", lat)
		}
	})
}

func TestUrlTestProxySingleURLAndTotalTimeout(t *testing.T) {
	newInst := func(t *testing.T, targetAddr string, dials *atomic.Int32) (*BoxInstance, func()) {
		t.Helper()
		outRegistry := nekoboxAndroidOutboundRegistry()
		outbound.Register(outRegistry, "mock-single", func(ctx context.Context, router adapter.Router, logger log.ContextLogger, tag string, options cacheTestMockOptions) (adapter.Outbound, error) {
			return &cacheTestMockOutbound{
				Adapter: outbound.NewAdapter("mock-single", tag, []string{N.NetworkTCP}, nil),
				target:  options.Target,
				dials:   dials,
			}, nil
		})
		history := singUrltest.NewHistoryStorage()
		ctx := newCacheTestContext(outRegistry, history)
		cfg := `{
  "log": { "disabled": true },
  "outbounds": [
    { "type": "mock-single", "tag": "proxy", "target": "` + targetAddr + `" }
  ],
  "route": { "final": "proxy" }
}`
		var opts option.Options
		if err := opts.UnmarshalJSONContext(ctx, []byte(cfg)); err != nil {
			t.Fatalf("unmarshal failed: %v", err)
		}
		b, err := box.New(box.Options{Options: opts, Context: ctx})
		if err != nil {
			t.Fatalf("box.New failed: %v", err)
		}
		inst := &BoxInstance{
			Box:       b,
			isURLTest: true,
			probeCtx:  context.Background(),
		}
		return inst, func() { _ = b.Close() }
	}

	t.Run("http500FailsWithoutFallback", func(t *testing.T) {
		srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			w.WriteHeader(http.StatusInternalServerError)
		}))
		defer srv.Close()

		var dials atomic.Int32
		inst, cleanup := newInst(t, srv.Listener.Addr().String(), &dials)
		defer cleanup()

		if _, err := UrlTest(inst, srv.URL+"/generate_204", 1000); err == nil {
			t.Fatalf("expected HTTP 500 error")
		}
		if dials.Load() != 1 {
			t.Fatalf("expected exactly 1 dial with no fallback retry, got %d", dials.Load())
		}
	})

	t.Run("slowPass1PreservedWhenPass2TimesOut", func(t *testing.T) {
		var hits atomic.Int32
		srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			if hits.Add(1) == 1 {
				time.Sleep(700 * time.Millisecond)
				w.WriteHeader(http.StatusNoContent)
				return
			}
			time.Sleep(800 * time.Millisecond)
			w.WriteHeader(http.StatusNoContent)
		}))
		defer srv.Close()

		var dials atomic.Int32
		inst, cleanup := newInst(t, srv.Listener.Addr().String(), &dials)
		defer cleanup()

		lat, err := UrlTest(inst, srv.URL+"/generate_204", 1000)
		if err != nil {
			t.Fatalf("expected pass1 latency to be preserved, got err: %v", err)
		}
		if lat < 600 {
			t.Fatalf("expected pass1 latency >= 600ms, got %dms", lat)
		}
	})
}
