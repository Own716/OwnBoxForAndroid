package libcore

import (
	"context"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"encoding/hex"
	"encoding/json"
	"errors"
	"net"
	"net/netip"
	"strings"
	"sync/atomic"
	"time"

	"github.com/sagernet/quic-go"
	"github.com/sagernet/sing-quic/hysteria2"
)

// CertificateProbe is single-use and independent of the running proxy.
// Its handshake has no HTTP/3 requests, proxy auth, session cache or 0-RTT.
type CertificateProbe struct {
	ctx    context.Context
	cancel context.CancelFunc
	used   atomic.Bool
}

func NewCertificateProbe() *CertificateProbe {
	ctx, cancel := context.WithTimeout(context.Background(), 12*time.Second)
	return &CertificateProbe{ctx: ctx, cancel: cancel}
}

func (p *CertificateProbe) Cancel() { p.cancel() }

type hy2Observation struct {
	SHA256   string
	Verified bool
	Expires  int64
	ValidNow bool
	Port     int
}

// Inspect only the certificate from the requested QUIC peer. Inspection is
// opt-in and never installs trust. The separate Verify call reports whether
// system roots, time and the requested server name actually validate the chain.
func (p *CertificateProbe) Fetch(host string, port int32, sni, alpn, salamander string, disablePMTU bool) (string, error) {
	if !p.used.CompareAndSwap(false, true) {
		return "", errors.New("already used")
	}
	defer p.cancel()
	if err := p.ctx.Err(); err != nil {
		return "", err
	}
	host = strings.TrimSpace(host)
	if strings.HasPrefix(host, "[") && strings.HasSuffix(host, "]") {
		host = host[1 : len(host)-1]
	}
	if port < 1 || port > 65535 || host == "" || strings.ContainsAny(host, "/@?# \t\r\n") {
		return "", errors.New("invalid endpoint")
	}
	if sni == "" {
		sni = host
	}
	protos := strings.FieldsFunc(alpn, func(c rune) bool { return c == ',' || c == '\n' || c == '\r' })
	if len(protos) == 0 {
		protos = []string{"h3"}
	}
	for i := range protos {
		protos[i] = strings.TrimSpace(protos[i])
		if len(protos[i]) == 0 || len(protos[i]) > 255 {
			return "", errors.New("invalid ALPN")
		}
	}
	var ips []netip.Addr
	if addr, err := netip.ParseAddr(host); err == nil {
		ips = []netip.Addr{addr.Unmap()}
	} else {
		lookup, cancel := context.WithTimeout(p.ctx, 5*time.Second)
		ips, _ = resolveProtectedDirectAddrs(lookup, host, newProtectedDirectDialer(4*time.Second))
		cancel()
	}
	if len(ips) == 0 {
		return "", errors.New("dns")
	}
	// Bound retries to a single address per family for this one node.
	var seen4, seen6 bool
	for _, ip := range ips {
		if !ip.IsValid() || ip.IsUnspecified() || ip.IsMulticast() || isFakeIPAddr(ip) {
			continue
		}
		if ip.Is4() {
			if seen4 {
				continue
			}
			seen4 = true
		} else {
			if seen6 {
				continue
			}
			seen6 = true
		}
		attempt, cancel := context.WithTimeout(p.ctx, 5*time.Second)
		addr := net.UDPAddrFromAddrPort(netip.AddrPortFrom(ip, uint16(port)))
		out, err := observeHy2(attempt, addr, sni, protos, salamander, disablePMTU)
		cancel()
		if p.ctx.Err() != nil {
			return "", p.ctx.Err()
		}
		if err == nil {
			result, err := json.Marshal(out)
			return string(result), err
		}
	}
	return "", errors.New("quic handshake failed")
}

func observeHy2(ctx context.Context, addr *net.UDPAddr, name string, protos []string, salamander string, disablePMTU bool) (hy2Observation, error) {
	var out hy2Observation
	family := "udp4"
	if addr.IP.To4() == nil {
		family = "udp6"
	}
	pc, err := toolboxNewProtectedListenConfig().ListenPacket(ctx, family, ":0")
	if err != nil {
		return out, err
	}
	defer pc.Close()
	tr := &quic.Transport{Conn: pc}
	if salamander != "" {
		tr.PacketCodec = hysteria2.NewSalamanderCodec([]byte(salamander))
	}
	defer tr.Close()
	// A self-signed certificate may be inspected. No application data is sent
	// and no part of this TLS configuration is shared with a real connection.
	tc := &tls.Config{
		ServerName:         name,
		NextProtos:         protos,
		MinVersion:         tls.VersionTLS13,
		InsecureSkipVerify: true, // inspection only; verify explicitly below
	}
	conn, err := tr.Dial(ctx, addr, tc, &quic.Config{
		InitialPacketSize:       1200,
		DisablePathMTUDiscovery: disablePMTU,
		HandshakeIdleTimeout:    4 * time.Second,
	})
	if err != nil {
		return out, err
	}
	defer conn.CloseWithError(0, "")
	state := conn.ConnectionState().TLS
	if !state.HandshakeComplete || len(state.PeerCertificates) == 0 {
		return out, errors.New("no certificate")
	}
	leaf := state.PeerCertificates[0]
	intermediates := x509.NewCertPool()
	for _, cert := range state.PeerCertificates[1:] {
		intermediates.AddCert(cert)
	}
	now := time.Now()
	_, err = leaf.Verify(x509.VerifyOptions{DNSName: name, Intermediates: intermediates, CurrentTime: now})
	sum := sha256.Sum256(leaf.Raw)
	return hy2Observation{
		SHA256:   hex.EncodeToString(sum[:]),
		Verified: err == nil,
		Expires:  leaf.NotAfter.Unix(),
		ValidNow: !now.Before(leaf.NotBefore) && !now.After(leaf.NotAfter),
		Port:     addr.Port,
	}, nil
}
