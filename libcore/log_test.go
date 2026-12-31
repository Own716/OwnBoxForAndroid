package libcore

import (
	"os"
	"path/filepath"
	"testing"
)

func TestFileLogWriterTracksSizeAndTruncates(t *testing.T) {
	logPath := filepath.Join(t.TempDir(), "test.log")
	f, err := os.OpenFile(logPath, os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0644)
	if err != nil {
		t.Fatalf("open temp log: %v", err)
	}
	defer func() { _ = f.Close() }()

	w := &fileLogWriter{
		file:    f,
		path:    logPath,
		maxSize: 16,
	}

	if _, err := w.Write([]byte("12345678")); err != nil {
		t.Fatalf("first write: %v", err)
	}
	if w.currentSize != 8 {
		t.Fatalf("expected currentSize=8, got %d", w.currentSize)
	}
	if _, err := w.Write([]byte("abcdefgh")); err != nil {
		t.Fatalf("second write: %v", err)
	}
	if w.currentSize != 16 {
		t.Fatalf("expected currentSize=16, got %d", w.currentSize)
	}
	// Exceeds maxSize (16): truncates and keeps only the new payload.
	if _, err := w.Write([]byte("new!")); err != nil {
		t.Fatalf("third write: %v", err)
	}
	if w.currentSize != 4 {
		t.Fatalf("expected currentSize=4 after rollover, got %d", w.currentSize)
	}
	got, err := os.ReadFile(logPath)
	if err != nil {
		t.Fatalf("read log: %v", err)
	}
	if string(got) != "new!" {
		t.Fatalf("expected 'new!' after rollover, got %q", string(got))
	}

	w.Truncate()
	if w.currentSize != 0 {
		t.Fatalf("expected currentSize=0 after Truncate, got %d", w.currentSize)
	}
	got, err = os.ReadFile(logPath)
	if err != nil {
		t.Fatalf("read truncated log: %v", err)
	}
	if len(got) != 0 {
		t.Fatalf("expected empty file after Truncate, got %q", string(got))
	}
}

func TestFileLogWriterExternalTruncateDoesNotWipeNewLogs(t *testing.T) {
	logPath := filepath.Join(t.TempDir(), "dual.log")
	f, err := os.OpenFile(logPath, os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0644)
	if err != nil {
		t.Fatalf("open temp log: %v", err)
	}
	defer func() { _ = f.Close() }()

	w := &fileLogWriter{
		file:    f,
		path:    logPath,
		maxSize: 16,
	}

	if _, err := w.Write([]byte("12345678901234")); err != nil {
		t.Fatalf("initial write: %v", err)
	}
	// Simulate another process (e.g. NekoLogClear) truncating the shared file.
	if err := os.Truncate(logPath, 0); err != nil {
		t.Fatalf("external truncate: %v", err)
	}
	// Write "fresh" (5 bytes): stale currentSize (14+5 > 16) must trigger Stat() first and keep "fresh".
	if _, err := w.Write([]byte("fresh")); err != nil {
		t.Fatalf("post-clear write: %v", err)
	}
	if w.currentSize != 5 {
		t.Fatalf("expected currentSize=5 after Stat sync, got %d", w.currentSize)
	}
	got, err := os.ReadFile(logPath)
	if err != nil {
		t.Fatalf("read log: %v", err)
	}
	if string(got) != "fresh" {
		t.Fatalf("expected 'fresh' after external truncate, got %q", string(got))
	}
}

