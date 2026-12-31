package libcore

import (
	"errors"
	"golang.org/x/sys/unix"
	"net"
	"os"
	"path/filepath"
	"sync"
	"testing"
	"time"
)

// Standalone go tests run without a Java VM or an active Android VPN.
// Production always requires a platform to make this decision.
type testProtection struct {
	BoxPlatformInterface
	idle     bool
	callback func(int32) error
}

func (p testProtection) MaySkipProtect() bool { return p.idle }
func (p testProtection) AutoDetectInterfaceControl(fd int32) error {
	if p.callback == nil {
		return errors.New("unexpected protect callback")
	}
	return p.callback(fd)
}
func TestMain(m *testing.M) {
	intfBox = testProtection{idle: true}
	os.Exit(m.Run())
}

func TestVPNProtectAcknowledgements(t *testing.T) {
	path := filepath.Join(t.TempDir(), "p")
	r, w, err := os.Pipe()
	if err != nil {
		t.Fatal(err)
	}
	defer r.Close()
	defer w.Close()
	fd := int(w.Fd())
	for _, tt := range []struct {
		name     string
		good     bool
		callback func(int) error
	}{
		{"success", true, func(received int) error {
			if received == fd {
				return errors.New("not duplicated")
			}
			_, e := unix.Write(received, []byte{77})
			return e
		}},
		{"rejected", false, func(int) error { return errors.New("platform refused") }},
		{"panic", false, func(int) error { panic("simulated callback") }},
	} {
		t.Run(tt.name, func(t *testing.T) {
			srv := serveProtect(path, tt.callback)
			if srv == nil {
				t.Fatal("cannot start socket")
			}
			defer srv.Close()
			info, err := os.Stat(path)
			if err != nil || info.Mode().Perm() != 0600 {
				t.Fatal("socket not private", err)
			}
			if e := sendFdToProtect(fd, path); (e == nil) != tt.good {
				t.Fatalf("bad result %v", e)
			}
			if tt.good {
				var b [1]byte
				r.SetReadDeadline(time.Now().Add(time.Second))
				if _, e := r.Read(b[:]); e != nil || b[0] != 77 {
					t.Fatal("passed descriptor not usable")
				}
			}
		})
	}
	for _, tt := range []struct {
		name string
		ack  byte
		wait time.Duration
	}{{"unknown", 9, 0}, {"eof", 0, 0}, {"timeout", 1, 2400 * time.Millisecond}} {
		t.Run(tt.name, func(t *testing.T) {
			srv, e := net.ListenUnix("unix", &net.UnixAddr{Name: path, Net: "unix"})
			if e != nil {
				t.Fatal(e)
			}
			defer srv.Close()
			done := make(chan struct{})
			go func() {
				defer close(done)
				c, e := srv.AcceptUnix()
				if e != nil {
					return
				}
				defer c.Close()
				var b [1]byte
				if _, e = c.Read(b[:]); e != nil {
					return
				}
				time.Sleep(tt.wait)
				if tt.ack != 0 {
					c.Write([]byte{tt.ack})
				}
			}()
			start := time.Now()
			if e := sendFdToProtect(fd, path); e == nil {
				t.Error("unexpected success")
			}
			if tt.wait > 0 && (time.Since(start) < time.Second || time.Since(start) > 4*time.Second) {
				t.Error("timeout outside bound")
			}
			<-done
		})
	}
}
func TestVPNControlPolicy(t *testing.T) {
	orig, bg, path := intfBox, isBgProcess, protectSocketPath
	defer func() { intfBox, isBgProcess, protectSocketPath = orig, bg, path }()
	protectSocketPath = filepath.Join(t.TempDir(), "missing")
	intfBox = nil
	if protectSocketFd(1) == nil {
		t.Fatal("missing platform allowed")
	}
	intfBox = testProtection{}
	if protectSocketFd(1) == nil {
		t.Fatal("unknown listener allowed")
	}
	intfBox = testProtection{idle: true}
	if err := protectSocketFd(1); err != nil {
		t.Fatal("known idle", err)
	}
	isBgProcess = true
	calls := 0
	intfBox = testProtection{callback: func(fd int32) error {
		calls++
		if fd != 1 {
			return errors.New("rejected")
		}
		return nil
	}}
	if protectSocketFd(1) != nil || protectSocketFd(2) == nil || calls != 2 {
		t.Fatal("local callback result lost")
	}
}
func TestVPNConcurrentDescriptors(t *testing.T) {
	path := filepath.Join(t.TempDir(), "p")
	r, w, e := os.Pipe()
	if e != nil {
		t.Fatal(e)
	}
	defer r.Close()
	defer w.Close()
	srv := serveProtect(path, func(fd int) error { return nil })
	if srv == nil {
		t.Fatal("cannot start listener")
	}
	count := func() int {
		d, e := os.ReadDir("/proc/self/fd")
		if e != nil {
			t.Fatal(e)
		}
		return len(d)
	}
	start := count()
	for j := 0; j < 5; j++ {
		var wg sync.WaitGroup
		for i := 0; i < 12; i++ {
			wg.Add(1)
			go func() {
				defer wg.Done()
				if e := sendFdToProtect(int(w.Fd()), path); e != nil {
					t.Error(e)
				}
			}()
		}
		wg.Wait()
	}
	srv.Close()
	time.Sleep(70 * time.Millisecond)
	end := count()
	t.Logf("60 callbacks, descriptors before=%d after=%d", start, end)
	if end > start+1 {
		t.Error("fd count drifted")
	}
	if _, e := os.Stat(path); !os.IsNotExist(e) {
		t.Error("socket still present")
	}
}
