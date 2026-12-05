//go:build with_utls

package vless

import (
	"bytes"
	"context"
	stdtls "crypto/tls"
	"encoding/base64"
	"encoding/json"
	"errors"
	"io"
	"net"
	"testing"
	"time"

	utls "github.com/metacubex/utls"
	"github.com/sagernet/sing-box/option"
	M "github.com/sagernet/sing/common/metadata"
	aTLS "github.com/sagernet/sing/common/tls"
)

func TestCompactRealityClientHelloStripsX25519MLKEM768(t *testing.T) {
	rawPub := make([]byte, 32)
	for i := range rawPub {
		rawPub[i] = byte(i + 1)
	}
	pubB64 := base64.RawURLEncoding.EncodeToString(rawPub)

	cfgAny, err := newCompactRealityConfig(
		context.Background(),
		"example.com",
		option.OutboundTLSOptions{
			Enabled:    true,
			ServerName: "www.icloud.com",
			UTLS: &option.OutboundUTLSOptions{
				Enabled:     true,
				Fingerprint: "chrome",
			},
			Reality: &option.OutboundRealityOptions{
				Enabled:   true,
				PublicKey: pubB64,
				ShortID:   "0123abcd",
			},
		},
	)
	if err != nil {
		t.Fatalf("newCompactRealityConfig failed: %v", err)
	}
	cfg := cfgAny.(*compactRealityConfig)

	c1, c2 := net.Pipe()
	defer c1.Close()
	defer c2.Close()

	uConn, _, err := cfg.buildCompactRealityUConn(c1, time.Unix(1700000000, 0))
	if err != nil {
		t.Fatalf("buildCompactRealityUConn failed: %v", err)
	}

	var hasX25519Curve, hasMLKEMCurve bool
	var hasX25519Share, hasMLKEMShare bool
	for _, ext := range uConn.Extensions {
		if ce, ok := ext.(*utls.SupportedCurvesExtension); ok {
			for _, curve := range ce.Curves {
				if curve == utls.X25519 {
					hasX25519Curve = true
				}
				if curve == utls.X25519MLKEM768 {
					hasMLKEMCurve = true
				}
			}
		}
		if ks, ok := ext.(*utls.KeyShareExtension); ok {
			for _, share := range ks.KeyShares {
				if share.Group == utls.X25519 {
					hasX25519Share = true
				}
				if share.Group == utls.X25519MLKEM768 {
					hasMLKEMShare = true
				}
			}
		}
	}

	if hasMLKEMCurve || hasMLKEMShare {
		t.Fatalf("expected X25519MLKEM768 stripped (curve=%v, share=%v)", hasMLKEMCurve, hasMLKEMShare)
	}
	if !hasX25519Curve || !hasX25519Share {
		t.Fatalf("expected X25519 kept (curve=%v, share=%v)", hasX25519Curve, hasX25519Share)
	}

	hello := uConn.HandshakeState.Hello
	if len(hello.Raw) == 0 || len(hello.Raw) >= 1000 {
		t.Fatalf("expected compact ClientHello < 1000 bytes, got %d", len(hello.Raw))
	}
	if len(hello.SessionId) != 32 || bytes.Equal(hello.SessionId, make([]byte, 32)) {
		t.Fatalf("expected non-zero 32-byte sealed SessionId, got len=%d", len(hello.SessionId))
	}
}

type fakeTCPDialer struct {
	dialErr error
	conns   int
}

func (f *fakeTCPDialer) DialContext(_ context.Context, _ string, _ M.Socksaddr) (net.Conn, error) {
	f.conns++
	if f.dialErr != nil {
		return nil, f.dialErr
	}
	c1, c2 := net.Pipe()
	_ = c2.Close()
	return c1, nil
}

func (f *fakeTCPDialer) ListenPacket(_ context.Context, _ M.Socksaddr) (net.PacketConn, error) {
	return nil, errors.New("unsupported")
}

type fakeTLSConn struct {
	net.Conn
}

func (f *fakeTLSConn) NetConn() net.Conn                     { return f.Conn }
func (f *fakeTLSConn) HandshakeContext(_ context.Context) error { return nil }
func (f *fakeTLSConn) ConnectionState() stdtls.ConnectionState { return stdtls.ConnectionState{} }

type fakeTLSConfig struct {
	attempts int
	err      error
}

func (f *fakeTLSConfig) ServerName() string                { return "example.com" }
func (f *fakeTLSConfig) SetServerName(string)              {}
func (f *fakeTLSConfig) NextProtos() []string              { return nil }
func (f *fakeTLSConfig) SetNextProtos([]string)            {}
func (f *fakeTLSConfig) HandshakeTimeout() time.Duration   { return time.Second }
func (f *fakeTLSConfig) SetHandshakeTimeout(time.Duration) {}
func (f *fakeTLSConfig) STDConfig() (*stdtls.Config, error) {
	return nil, errors.New("unsupported")
}
func (f *fakeTLSConfig) Client(conn net.Conn) (aTLS.Conn, error) {
	return &fakeTLSConn{conn}, nil
}
func (f *fakeTLSConfig) Clone() aTLS.Config { return f }
func (f *fakeTLSConfig) ClientHandshake(_ context.Context, conn net.Conn) (aTLS.Conn, error) {
	f.attempts++
	if f.err != nil {
		return nil, f.err
	}
	return &fakeTLSConn{conn}, nil
}

func TestAdaptiveRealityDialerFallbackFromEOFAndRemembersCompact(t *testing.T) {
	tcp := &fakeTCPDialer{}
	pq := &fakeTLSConfig{err: io.EOF}
	compact := &fakeTLSConfig{}

	d := newAdaptiveRealityDialer(tcp, pq, compact, nil, nil)
	dest := M.ParseSocksaddrHostPort("1.2.3.4", 443)

	conn1, err := d.DialTLSContext(context.Background(), dest)
	if err != nil {
		t.Fatalf("first dial should succeed via compact fallback: %v", err)
	}
	_ = conn1.Close()
	if pq.attempts != 1 || compact.attempts != 1 {
		t.Fatalf("unexpected first dial attempts pq=%d compact=%d", pq.attempts, compact.attempts)
	}

	conn2, err := d.DialTLSContext(context.Background(), dest)
	if err != nil {
		t.Fatalf("second dial should succeed directly on compact: %v", err)
	}
	_ = conn2.Close()
	if pq.attempts != 1 || compact.attempts != 2 {
		t.Fatalf("expected remembered compact mode without retrying PQ (pq=%d compact=%d)", pq.attempts, compact.attempts)
	}
}

func TestAdaptiveRealityDialerModernServerUsesPQDirectly(t *testing.T) {
	tcp := &fakeTCPDialer{}
	pq := &fakeTLSConfig{}
	compact := &fakeTLSConfig{}

	d := newAdaptiveRealityDialer(tcp, pq, compact, nil, nil)
	conn, err := d.DialTLSContext(context.Background(), M.ParseSocksaddrHostPort("1.2.3.4", 443))
	if err != nil {
		t.Fatalf("expected PQ dial to succeed: %v", err)
	}
	_ = conn.Close()
	if pq.attempts != 1 || compact.attempts != 0 {
		t.Fatalf("expected PQ only (pq=%d compact=%d)", pq.attempts, compact.attempts)
	}
}

func TestAdaptiveRealityDialerExplicitCompactFallsBackToPQOnVerificationFailed(t *testing.T) {
	tcp := &fakeTCPDialer{}
	pq := &fakeTLSConfig{}
	compact := &fakeTLSConfig{err: errCompactRealityVerificationFailed}
	flagFalse := false

	d := newAdaptiveRealityDialer(tcp, pq, compact, &flagFalse, nil)
	dest := M.ParseSocksaddrHostPort("1.2.3.4", 443)

	conn1, err := d.DialTLSContext(context.Background(), dest)
	if err != nil {
		t.Fatalf("expected fallback to PQ when explicit compact fails verification: %v", err)
	}
	_ = conn1.Close()
	if compact.attempts != 1 || pq.attempts != 1 {
		t.Fatalf("expected 1 compact + 1 PQ attempt, got compact=%d pq=%d", compact.attempts, pq.attempts)
	}

	conn2, err := d.DialTLSContext(context.Background(), dest)
	if err != nil {
		t.Fatalf("expected remembered PQ mode on second dial: %v", err)
	}
	_ = conn2.Close()
	if compact.attempts != 1 || pq.attempts != 2 {
		t.Fatalf("expected compact skipped after PQ remembered (compact=%d pq=%d)", compact.attempts, pq.attempts)
	}
}

func TestAdaptiveRealityDialerDoesNotRetryOnTCPDialErrorOrCancel(t *testing.T) {
	tcp := &fakeTCPDialer{dialErr: errors.New("connection refused")}
	pq := &fakeTLSConfig{}
	compact := &fakeTLSConfig{}

	d := newAdaptiveRealityDialer(tcp, pq, compact, nil, nil)
	_, err := d.DialTLSContext(context.Background(), M.ParseSocksaddrHostPort("1.2.3.4", 443))
	if err == nil {
		t.Fatalf("expected TCP dial error")
	}
	if tcp.conns != 1 || pq.attempts != 0 || compact.attempts != 0 {
		t.Fatalf("expected no TLS retry on TCP dial error: conns=%d pq=%d compact=%d", tcp.conns, pq.attempts, compact.attempts)
	}

	tcp2 := &fakeTCPDialer{}
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	pq2 := &fakeTLSConfig{err: context.Canceled}
	compact2 := &fakeTLSConfig{}
	d2 := newAdaptiveRealityDialer(tcp2, pq2, compact2, nil, nil)
	_, err2 := d2.DialTLSContext(ctx, M.ParseSocksaddrHostPort("1.2.3.4", 443))
	if !errors.Is(err2, context.Canceled) {
		t.Fatalf("expected context.Canceled, got %v", err2)
	}
	if compact2.attempts != 0 {
		t.Fatalf("expected no retry on canceled context, got compact=%d", compact2.attempts)
	}
}

func TestVLESSOutboundOptionsUnmarshalRealityPQFlag(t *testing.T) {
	var optFalse, optTrue, optOmitted VLESSOutboundOptions
	if err := json.Unmarshal([]byte(`{"uuid":"u","reality_support_x25519mlkem768":false}`), &optFalse); err != nil {
		t.Fatal(err)
	}
	if optFalse.RealitySupportX25519MLKEM768 == nil || *optFalse.RealitySupportX25519MLKEM768 {
		t.Fatalf("expected false, got %v", optFalse.RealitySupportX25519MLKEM768)
	}

	if err := json.Unmarshal([]byte(`{"uuid":"u","reality_support_x25519mlkem768":true}`), &optTrue); err != nil {
		t.Fatal(err)
	}
	if optTrue.RealitySupportX25519MLKEM768 == nil || !*optTrue.RealitySupportX25519MLKEM768 {
		t.Fatalf("expected true, got %v", optTrue.RealitySupportX25519MLKEM768)
	}

	if err := json.Unmarshal([]byte(`{"uuid":"u"}`), &optOmitted); err != nil {
		t.Fatal(err)
	}
	if optOmitted.RealitySupportX25519MLKEM768 != nil {
		t.Fatalf("expected nil when omitted, got %v", optOmitted.RealitySupportX25519MLKEM768)
	}
}
