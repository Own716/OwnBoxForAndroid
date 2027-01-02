package amneziawg

import (
	"crypto/ecdh"
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"strings"
	"testing"
	"time"
)

func TestHandshakeStatus(t *testing.T) {
	for _, tc := range []struct{ state, want string }{
		{"private_key=secret\nlast_handshake_time_sec=0\ntx_bytes=0\n", "pending"},
		{"tx_bytes=148\nrx_bytes=0\nlast_handshake_time_sec=0\n", "pending_tx"},
		{"tx_bytes=148\nrx_bytes=92\nlast_handshake_time_sec=bad\n", "pending_rx"},
		{"tx_bytes=148\nlast_handshake_time_sec=1730000000\n", "confirmed"},
		{"last_handshake_time_nsec=10\nlast_handshake_time_sec=-1\n", "pending"},
	} {
		if got := handshakeStatus(tc.state); got != tc.want {
			t.Errorf("got %q, want %q", got, tc.want)
		}
	}
}

func TestAmneziaWGParameters(t *testing.T) {
	for _, tc := range []struct {
		name, value string
		valid       bool
	}{
		{"i1", "<b 0x494e56495445><r 16>", true},
		{"i2", "<b 0x534950><t><rc 4><rd 3><dz 2>", true},
		{"i3", "<b 0x11>\nprivate_key=secret", false},
		{"i4", "<b 0x123>", false},
		{"i5", "<r 65500><rc 20>", false},
		{"i1", "<r 999999999>", false},
		{"i2", "<b 0x" + strings.Repeat("11", 2050) + ">", false},
		{"h1", "4294967290-4294967295", true},
		{"h2", "9-5", false},
		{"h3", "4294967296", false},
		{"s3", "0", true},
		{"s4", "12", true},
		{"header_protection_key", strings.Repeat("a1", 32), true},
		{"header_protection_key", strings.Repeat("zz", 32), false},
	} {
		var settings strings.Builder
		err := appendParameter(&settings, tc.name, tc.value)
		if (err == nil) != tc.valid {
			t.Errorf("%s validity should be %v", tc.name, tc.valid)
		}
		if err != nil && (settings.Len() != 0 || strings.Contains(err.Error(), tc.value)) {
			t.Errorf("invalid %s leaked its value", tc.name)
		}
	}
}

func TestCloseInterruptsTunnelLookup(t *testing.T) {
	key, err := ecdh.X25519().GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	remote, err := ecdh.X25519().GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	settings, err := json.Marshal(config{
		Addresses: []string{"192.0.2.2/32"}, DNS: []string{"192.0.2.1"},
		PrivateKey: base64.StdEncoding.EncodeToString(key.Bytes()),
		PublicKey:  base64.StdEncoding.EncodeToString(remote.PublicKey().Bytes()), Port: 12345,
	})
	if err != nil {
		t.Fatal(err)
	}
	bridge, err := Start(string(settings), 0, "test", true)
	if err != nil {
		t.Fatal(err)
	}
	defer bridge.Close()
	stack, err := bridge.tunnel()
	if err != nil {
		t.Fatal(err)
	}
	launched := make(chan struct{})
	bridge.streams.Go(func() {
		close(launched)
		_, _ = stack.LookupContextHost(bridge.ctx, "pending.invalid")
	})
	<-launched
	time.Sleep(60 * time.Millisecond)
	start := time.Now()
	if err = bridge.Close(); err != nil {
		t.Fatal(err)
	}
	if elapsed := time.Since(start); elapsed > 2*time.Second {
		t.Fatalf("closing a DNS lookup waited for a socket timeout: %v", elapsed)
	}
	if bridge.PollHandshake() != "closed" {
		t.Fatal("shutdown still accepts handshake requests")
	}
	// The in-flight lookup has two 5-second attempts with this DNS server.
	select {
	case <-bridge.active.Wait():
	case <-time.After(15 * time.Second):
		t.Fatal("device was not released after pending DNS writes drained")
	}
}
