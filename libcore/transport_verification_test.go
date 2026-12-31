package libcore

import (
	"bytes"
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"io"
	"log"
	"math/big"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

// Use a private test CA in this client's trust store only. No global trust,
// insecure flag, dial to a public host, or reliance on the current system roots.
func TestSubscriptionCertificatePolicy(t *testing.T) {
	now := time.Now()
	makeKey := func() *ecdsa.PrivateKey {
		k, e := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
		if e != nil {
			t.Fatal(e)
		}
		return k
	}
	key := makeKey()
	root := &x509.Certificate{SerialNumber: big.NewInt(91), Subject: pkix.Name{CommonName: "OwnBox local test root"}, NotBefore: now.Add(-48 * time.Hour), NotAfter: now.Add(24 * time.Hour), IsCA: true, BasicConstraintsValid: true, KeyUsage: x509.KeyUsageCertSign}
	der, err := x509.CreateCertificate(rand.Reader, root, root, &key.PublicKey, key)
	if err != nil {
		t.Fatal(err)
	}
	ca, err := x509.ParseCertificate(der)
	if err != nil {
		t.Fatal(err)
	}
	for _, tc := range []struct {
		label, name        string
		trust, expired, ok bool
	}{
		{"valid", "fixture.test", true, false, true}, {"expired", "fixture.test", true, true, false},
		{"wrong-name", "other.test", true, false, false}, {"untrusted", "fixture.test", false, false, false},
	} {
		t.Run(tc.label, func(t *testing.T) {
			leafkey := makeKey()
			cert := &x509.Certificate{SerialNumber: big.NewInt(12), NotBefore: now.Add(-24 * time.Hour), NotAfter: now.Add(12 * time.Hour), DNSNames: []string{tc.name}, KeyUsage: x509.KeyUsageDigitalSignature, ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}}
			if tc.expired {
				cert.NotAfter = now.Add(-time.Hour)
			}
			leaf, e := x509.CreateCertificate(rand.Reader, cert, ca, &leafkey.PublicKey, key)
			if e != nil {
				t.Fatal(e)
			}
			var hits atomic.Int32
			var gotSNI atomic.Bool
			srv := httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { hits.Add(1); w.WriteHeader(200) }))
			srv.Config.ErrorLog = log.New(io.Discard, "", 0)
			srv.TLS = &tls.Config{Certificates: []tls.Certificate{{Certificate: [][]byte{leaf}, PrivateKey: leafkey}}, GetConfigForClient: func(hello *tls.ClientHelloInfo) (*tls.Config, error) {
				gotSNI.Store(hello.ServerName == "fixture.test")
				return nil, nil
			}}
			srv.StartTLS()
			defer srv.Close()
			c := NewHttpClient().(*httpClient)
			defer c.Close()
			c.tls.RootCAs = x509.NewCertPool()
			if tc.trust {
				c.tls.RootCAs.AddCert(ca)
			}
			c.h1h2Transport.DialContext = func(ctx context.Context, network, address string) (net.Conn, error) {
				var d net.Dialer
				return d.DialContext(ctx, network, srv.Listener.Addr().String())
			}
			req := c.NewRequest()
			if e := req.SetURL("https://fixture.test/profile?secret=synthetic-sensitive-marker"); e != nil {
				t.Fatal(e)
			}
			res, e := req.Execute()
			if res != nil {
				_, _ = res.GetContentString()
			}
			if tc.ok != (e == nil) || !gotSNI.Load() || tc.ok != (hits.Load() == 1) {
				t.Fatalf("SNI %v, HTTP hits %d, error %v", gotSNI.Load(), hits.Load(), e)
			}
			if e != nil && strings.Contains(e.Error(), "synthetic-sensitive-marker") {
				t.Fatal("URL leaked to error")
			}
		})
	}
}

func TestRuleUpdateOrdering(t *testing.T) {
	ruleDirs(t)
	old := ruleBinary(t, "old.example")
	slow := ruleBinary(t, "slow.example")
	fresh := ruleBinary(t, "new.example")
	started := make(chan struct{})
	release := make(chan struct{})
	var requests atomic.Int32
	s := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, req *http.Request) {
		switch requests.Add(1) {
		case 1:
			close(started)
			<-release
			w.Write(slow)
		case 2:
			w.Write(fresh)
		case 3:
			w.Write([]byte("invalid"))
		case 4:
			w.WriteHeader(500)
		}
	}))
	defer s.Close()
	path := RemoteRulePath("sequence", s.URL)
	if err := os.MkdirAll(remoteDir(), 0700); err != nil {
		t.Fatal(err)
	}
	if err := writeRule(context.Background(), path, bytes.NewReader(old), time.Now().Add(-time.Minute), true); err != nil {
		t.Fatal(err)
	}
	check := func(data []byte) {
		t.Helper()
		got, err := os.ReadFile(path)
		if err != nil || !bytes.Equal(data, got) {
			t.Error("unexpected cache content", err)
		}
	}
	done := make(chan error, 1)
	go func() { done <- RefreshRuleSet(nil, "sequence", s.URL) }()
	select {
	case <-started:
	case <-time.After(10 * time.Second):
		close(release)
		t.Fatal("request did not start")
	}
	check(old)
	time.Sleep(30 * time.Millisecond)
	err := RefreshRuleSet(nil, "sequence", s.URL)
	close(release)
	if e := <-done; e != nil || err != nil {
		t.Fatalf("refresh failed %v, %v", e, err)
	}
	check(fresh)
	for range 2 {
		if RefreshRuleSet(nil, "sequence", s.URL) == nil {
			t.Fatal("invalid response accepted")
		}
		check(fresh)
	}
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if writeRule(ctx, path, bytes.NewReader(slow), time.Now(), true) == nil {
		t.Fatal("cancellation not honored")
	}
	check(fresh)
}
