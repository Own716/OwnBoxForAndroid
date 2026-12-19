package libcore

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"
)

func TestIsolatedProbeCancellation(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	entered := make(chan struct{})
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		close(entered)
		<-r.Context().Done()
	}))
	defer server.Close()
	defer cancel()
	b := &BoxInstance{isURLTest: true, probeCtx: ctx, cancelProbe: cancel}
	result := make(chan error, 1)
	go func() {
		_, _, err := doUrlTestProbe(ctx, server.Client(), server.URL, 15000)
		result <- err
	}()
	select {
	case <-entered:
	case <-time.After(3 * time.Second):
		t.Fatal("probe did not reach local server")
	}
	b.CancelUrlTest()
	b.CancelUrlTest()
	select {
	case err := <-result:
		if !errors.Is(err, context.Canceled) {
			t.Fatalf("expected cancellation, got %v", err)
		}
	case <-time.After(time.Second):
		t.Fatal("probe kept waiting after cancellation")
	}
	if _, err := urlTest(ctx, b, "http://localhost/", 15000); !errors.Is(err, context.Canceled) {
		t.Fatalf("cancelled attempt should not dial a fallback: %v", err)
	}
}

func TestCancelUrlTestLeavesMainConnectionAlone(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	main := &BoxInstance{cancelProbe: cancel, cancel: cancel}
	main.CancelUrlTest()
	if ctx.Err() != nil {
		t.Fatal("main connection was cancelled")
	}
}
