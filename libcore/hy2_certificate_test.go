package libcore

import (
	"context"
	"crypto/sha256"
	"crypto/tls"
	"encoding/hex"
	"encoding/json"
	"errors"
	"net"
	"net/http/httptest"
	"testing"
	"time"

	"github.com/sagernet/quic-go"
	"github.com/sagernet/sing-quic/hysteria2"
)

func TestHy2CertificateProbe(t *testing.T) {
	httpServer := httptest.NewTLSServer(nil)
	defer httpServer.Close()
	expected := sha256.Sum256(httpServer.Certificate().Raw)
	for _, password := range []string{"", "synthetic-obfs"} {
		name := "plain"
		if password != "" {
			name = "salamander"
		}
		t.Run(name, func(t *testing.T) {
			sock, err := net.ListenPacket("udp4", "127.0.0.1:0")
			if err != nil {
				t.Fatal(err)
			}
			defer sock.Close()
			tr := &quic.Transport{Conn: sock}
			if password != "" {
				tr.PacketCodec = hysteria2.NewSalamanderCodec([]byte(password))
			}
			defer tr.Close()
			sni := make(chan string, 1)
			listener, err := tr.Listen(&tls.Config{
				Certificates: httpServer.TLS.Certificates,
				NextProtos:   []string{"h3"},
				GetConfigForClient: func(hello *tls.ClientHelloInfo) (*tls.Config, error) {
					sni <- hello.ServerName
					return nil, nil
				},
			}, nil)
			if err != nil {
				t.Fatal(err)
			}
			defer listener.Close()
			probe := NewCertificateProbe()
			port := sock.LocalAddr().(*net.UDPAddr).Port
			raw, err := probe.Fetch("127.0.0.1", int32(port), "node.example", "h3", password, true)
			if err != nil {
				t.Fatal(err)
			}
			var got hy2Observation
			if err := json.Unmarshal([]byte(raw), &got); err != nil || got.SHA256 != hex.EncodeToString(expected[:]) ||
				got.Port != port || got.Verified || !got.ValidNow || got.Expires != httpServer.Certificate().NotAfter.Unix() {
				t.Fatalf("wrong certificate or trust status: %v", err)
			}
			if <-sni != "node.example" {
				t.Fatal("SNI ignored")
			}
			if again, err := probe.Fetch("127.0.0.1", int32(port), "", "", "", false); err == nil || again != "" {
				t.Fatal("probe reused")
			}
		})
	}
}

func TestHy2CertificateCancel(t *testing.T) {
	p := NewCertificateProbe()
	p.Cancel()
	if got, err := p.Fetch("127.0.0.1", 443, "", "", "", false); !errors.Is(err, context.Canceled) || got != "" {
		t.Fatal("pre-cancelled probe returned a value")
	}
	sock, err := net.ListenPacket("udp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer sock.Close()
	p = NewCertificateProbe()
	time.AfterFunc(50*time.Millisecond, p.Cancel)
	start := time.Now()
	if got, err := p.Fetch("127.0.0.1", int32(sock.LocalAddr().(*net.UDPAddr).Port), "", "", "", false); !errors.Is(err, context.Canceled) || got != "" || time.Since(start) > 2*time.Second {
		t.Fatal("in-flight cancellation failed")
	}
	for _, port := range []int32{-1, 0, 65536} {
		if got, err := NewCertificateProbe().Fetch("127.0.0.1", port, "", "", "", false); err == nil || got != "" {
			t.Fatal("invalid port accepted")
		}
	}
}
