package libcore

import (
	"errors"
	"fmt"
	"os"
	"testing"
	"time"
)

func TestBoxCloseAfterStartFailureNormalizesAlreadyClosed(t *testing.T) {
	startErr := errors.New("missing outbound dependency")
	closeCalls := 0
	instance := &BoxInstance{
		startBox: func() error {
			return startErr
		},
		closeBox: func() error {
			closeCalls++
			return fmt.Errorf("rollback completed: %w", os.ErrClosed)
		},
	}

	if err := instance.Start(); !errors.Is(err, startErr) {
		t.Fatalf("Start() error = %v, want original error %v", err, startErr)
	}
	if instance.state != boxStateStartFailed {
		t.Fatalf("state after failed Start() = %s, want %s", instance.state, boxStateStartFailed)
	}
	if !errors.Is(instance.startErr, startErr) {
		t.Fatalf("recorded start error = %v, want %v", instance.startErr, startErr)
	}

	if err := instance.Close(); err != nil {
		t.Fatalf("Close() after rollback error = %v, want nil", err)
	}
	if instance.state != boxStateClosed {
		t.Fatalf("state after Close() = %s, want %s", instance.state, boxStateClosed)
	}
	if err := instance.Close(); err != nil {
		t.Fatalf("repeated Close() error = %v, want nil", err)
	}
	if closeCalls != 1 {
		t.Fatalf("underlying Close() calls = %d, want 1", closeCalls)
	}
}

func TestBoxCloseReturnsUnknownErrorOnceAndThenIsIdempotent(t *testing.T) {
	closeErr := errors.New("unexpected close failure")
	closeCalls := 0
	instance := &BoxInstance{
		startBox: func() error { return nil },
		closeBox: func() error {
			closeCalls++
			return closeErr
		},
	}

	if err := instance.Start(); err != nil {
		t.Fatalf("Start() error = %v, want nil", err)
	}
	if err := instance.Close(); !errors.Is(err, closeErr) {
		t.Fatalf("Close() error = %v, want %v", err, closeErr)
	}
	if instance.state != boxStateClosed {
		t.Fatalf("state after failed Close() = %s, want %s", instance.state, boxStateClosed)
	}
	if err := instance.Close(); err != nil {
		t.Fatalf("repeated Close() error = %v, want nil", err)
	}
	if closeCalls != 1 {
		t.Fatalf("underlying Close() calls = %d, want 1", closeCalls)
	}
}

func TestManualCheckTimeoutScaling(t *testing.T) {
	if got := manualCheckTimeout(0); got != 20*time.Second {
		t.Fatalf("manualCheckTimeout(0) = %s, want 20s", got)
	}
	if got := manualCheckTimeout(4); got != 20*time.Second {
		t.Fatalf("manualCheckTimeout(4) = %s, want 20s", got)
	}
	if got := manualCheckTimeout(8); got != 22*time.Second {
		t.Fatalf("manualCheckTimeout(8) = %s, want 22s", got)
	}
	if got := manualCheckTimeout(17); got != 43*time.Second {
		t.Fatalf("manualCheckTimeout(17) = %s, want 43s", got)
	}
	if got := manualCheckTimeout(78); got != 60*time.Second {
		t.Fatalf("manualCheckTimeout(78) = %s, want 60s", got)
	}
}
