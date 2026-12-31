//go:build with_utls

package vless

import (
	"bytes"
	"context"
	"crypto/aes"
	"crypto/cipher"
	"crypto/ecdh"
	"crypto/ed25519"
	"crypto/hmac"
	"crypto/sha256"
	"crypto/sha512"
	stdtls "crypto/tls"
	"crypto/x509"
	"encoding/base64"
	"encoding/binary"
	"encoding/hex"
	"errors"
	"io"
	mRand "math/rand"
	"net"
	"net/http"
	"os"
	"slices"
	"strings"
	"sync/atomic"
	"time"

	utls "github.com/metacubex/utls"
	"github.com/sagernet/sing-box/adapter"
	sbTLS "github.com/sagernet/sing-box/common/tls"
	C "github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing/common"
	E "github.com/sagernet/sing/common/exceptions"
	"github.com/sagernet/sing/common/logger"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
	"github.com/sagernet/sing/common/ntp"
	aTLS "github.com/sagernet/sing/common/tls"
	"golang.org/x/crypto/hkdf"
	"golang.org/x/net/http2"
)

var (
	errCompactRealityVerificationFailed = E.New("reality verification failed")
	compactRandomFingerprint          utls.ClientHelloID
	compactRandomizedFingerprint      utls.ClientHelloID
)

func init() {
	modernFingerprints := []utls.ClientHelloID{
		utls.HelloChrome_Auto,
		utls.HelloFirefox_Auto,
		utls.HelloSafari_Auto,
	}
	compactRandomFingerprint = modernFingerprints[mRand.Intn(len(modernFingerprints))]

	weights := utls.DefaultWeights
	weights.TLSVersMax_Set_VersionTLS13 = 1
	weights.FirstKeyShare_Set_CurveP256 = 0
	weights.CurveIDs_Append_X25519 = 1
	weights.KeyShare_Append_RandomGroups = 1
	compactRandomizedFingerprint = utls.HelloRandomized
	compactRandomizedFingerprint.Seed, _ = utls.NewPRNGSeed()
	compactRandomizedFingerprint.Weights = &weights
}

func canonicalUTLSFingerprint(name string) string {
	fp := strings.ToLower(strings.TrimSpace(name))
	switch fp {
	case "chrome120", "chrome133", "chrome_auto":
		return "chrome"
	case "firefox120", "firefox148", "firefox_auto":
		return "firefox"
	case "safari16", "safari_auto":
		return "safari"
	case "edge_auto":
		return "edge"
	case "ios_auto":
		return "ios"
	case "android_auto":
		return "android"
	default:
		return fp
	}
}

func fingerprintSupportsMLKEM(name string) bool {
	switch canonicalUTLSFingerprint(name) {
	case "", "chrome", "firefox", "safari", "random",
		"chrome_psk", "chrome_psk_shuffle", "chrome_padding_psk_shuffle", "chrome_pq", "chrome_pq_psk":
		return true
	default:
		return false
	}
}

func resolveCompactUTLSClientHelloID(name string) (utls.ClientHelloID, error) {
	switch canonicalUTLSFingerprint(name) {
	case "chrome_psk", "chrome_psk_shuffle", "chrome_padding_psk_shuffle", "chrome_pq", "chrome_pq_psk":
		fallthrough
	case "chrome", "":
		return utls.HelloChrome_Auto, nil
	case "firefox":
		return utls.HelloFirefox_Auto, nil
	case "edge":
		return utls.HelloEdge_Auto, nil
	case "safari":
		return utls.HelloSafari_Auto, nil
	case "360":
		return utls.Hello360_Auto, nil
	case "qq":
		return utls.HelloQQ_Auto, nil
	case "ios":
		return utls.HelloIOS_Auto, nil
	case "android":
		return utls.HelloAndroid_11_OkHttp, nil
	case "random":
		return compactRandomFingerprint, nil
	case "randomized":
		return compactRandomizedFingerprint, nil
	default:
		return utls.ClientHelloID{}, E.New("unknown uTLS fingerprint: ", name)
	}
}

var _ aTLS.ConfigCompat = (*compactRealityConfig)(nil)

type compactRealityConfig struct {
	ctx              context.Context
	serverName       string
	disableSNI       bool
	rootCAs          *x509.CertPool
	timeFunc         func() time.Time
	nextProtos       []string
	handshakeTimeout time.Duration
	clientHelloID    utls.ClientHelloID
	publicKey        []byte
	shortID          [8]byte
	stripMLKEM       bool
	clientVer        [3]byte
}

func newCompactRealityConfig(ctx context.Context, serverAddress string, options option.OutboundTLSOptions) (aTLS.Config, error) {
	if options.UTLS == nil || !options.UTLS.Enabled {
		return nil, E.New("uTLS is required by reality client")
	}
	clientHelloID, err := resolveCompactUTLSClientHelloID(options.UTLS.Fingerprint)
	if err != nil {
		return nil, err
	}
	return newCustomRealityConfig(ctx, serverAddress, options, clientHelloID, true, [3]byte{1, 8, 2})
}

func newModernPQRealityConfig(ctx context.Context, serverAddress string, options option.OutboundTLSOptions) (aTLS.Config, error) {
	if options.UTLS == nil || !options.UTLS.Enabled {
		return nil, E.New("uTLS is required by reality client")
	}
	clientHelloID := utls.HelloChrome_Auto
	if fingerprintSupportsMLKEM(options.UTLS.Fingerprint) {
		resolved, err := resolveCompactUTLSClientHelloID(options.UTLS.Fingerprint)
		if err != nil {
			return nil, err
		}
		clientHelloID = resolved
	}
	return newCustomRealityConfig(ctx, serverAddress, options, clientHelloID, false, [3]byte{26, 10, 0})
}

func newCustomRealityConfig(
	ctx context.Context,
	serverAddress string,
	options option.OutboundTLSOptions,
	clientHelloID utls.ClientHelloID,
	stripMLKEM bool,
	clientVer [3]byte,
) (aTLS.Config, error) {
	if options.UTLS == nil || !options.UTLS.Enabled {
		return nil, E.New("uTLS is required by reality client")
	}
	if options.Reality == nil || !options.Reality.Enabled {
		return nil, E.New("reality is not enabled")
	}
	if options.DisableSNI {
		return nil, E.New("disable_sni is unsupported in reality")
	}
	if options.Spoof != "" || options.SpoofMethod != "" {
		return nil, E.New("spoof is unsupported in reality")
	}

	serverName := options.ServerName
	if serverName == "" {
		serverName = serverAddress
	}
	if serverName == "" && !options.Insecure {
		return nil, E.New("missing server_name or insecure=true")
	}

	publicKey, err := base64.RawURLEncoding.DecodeString(options.Reality.PublicKey)
	if err != nil {
		return nil, E.Cause(err, "decode public_key")
	}
	if len(publicKey) != 32 {
		return nil, E.New("invalid public_key")
	}

	var shortID [8]byte
	decodedLen, err := hex.Decode(shortID[:], []byte(options.Reality.ShortID))
	if err != nil {
		return nil, E.Cause(err, "decode short_id")
	}
	if decodedLen > 8 {
		return nil, E.New("invalid short_id")
	}

	var handshakeTimeout time.Duration
	if options.HandshakeTimeout > 0 {
		handshakeTimeout = options.HandshakeTimeout.Build()
	} else {
		handshakeTimeout = C.TCPTimeout
	}

	rootCAs := adapter.RootPoolFromContext(ctx)
	var certPEM []byte
	if len(options.Certificate) > 0 {
		certPEM = []byte(strings.Join(options.Certificate, "\n"))
	}
	if len(certPEM) > 0 {
		pool := x509.NewCertPool()
		if !pool.AppendCertsFromPEM(certPEM) {
			return nil, E.New("failed to parse certificate")
		}
		rootCAs = pool
	}

	var nextProtos []string
	if len(options.ALPN) > 0 {
		nextProtos = slices.Clone(options.ALPN)
	}

	return &compactRealityConfig{
		ctx:              ctx,
		serverName:       serverName,
		disableSNI:       options.DisableSNI,
		rootCAs:          rootCAs,
		timeFunc:         ntp.TimeFuncFromContext(ctx),
		nextProtos:       nextProtos,
		handshakeTimeout: handshakeTimeout,
		clientHelloID:    clientHelloID,
		publicKey:        publicKey,
		shortID:          shortID,
		stripMLKEM:       stripMLKEM,
		clientVer:        clientVer,
	}, nil
}

func (e *compactRealityConfig) ServerName() string {
	return e.serverName
}

func (e *compactRealityConfig) SetServerName(serverName string) {
	e.serverName = serverName
}

func (e *compactRealityConfig) NextProtos() []string {
	return e.nextProtos
}

func (e *compactRealityConfig) SetNextProtos(nextProto []string) {
	if len(nextProto) == 1 && nextProto[0] == http2.NextProtoTLS {
		nextProto = append(nextProto, "http/1.1")
	}
	e.nextProtos = slices.Clone(nextProto)
}

func (e *compactRealityConfig) HandshakeTimeout() time.Duration {
	return e.handshakeTimeout
}

func (e *compactRealityConfig) SetHandshakeTimeout(timeout time.Duration) {
	e.handshakeTimeout = timeout
}

func (e *compactRealityConfig) STDConfig() (*stdtls.Config, error) {
	return nil, E.New("unsupported usage for reality")
}

func (e *compactRealityConfig) Client(conn net.Conn) (aTLS.Conn, error) {
	return aTLS.ClientHandshake(e.ctx, conn, e)
}

func (e *compactRealityConfig) Clone() aTLS.Config {
	return &compactRealityConfig{
		ctx:              e.ctx,
		serverName:       e.serverName,
		disableSNI:       e.disableSNI,
		rootCAs:          e.rootCAs,
		timeFunc:         e.timeFunc,
		nextProtos:       slices.Clone(e.nextProtos),
		handshakeTimeout: e.handshakeTimeout,
		clientHelloID:    e.clientHelloID,
		publicKey:        slices.Clone(e.publicKey),
		shortID:          e.shortID,
		stripMLKEM:       e.stripMLKEM,
		clientVer:        e.clientVer,
	}
}

func (e *compactRealityConfig) buildCompactRealityUConn(conn net.Conn, nowTime time.Time) (*utls.UConn, *compactRealityVerifier, error) {
	verifier := &compactRealityVerifier{
		serverName:  e.serverName,
		rootCAs:     e.rootCAs,
		currentTime: nowTime,
	}
	uConfig := &utls.Config{
		ServerName:             e.serverName,
		NextProtos:             slices.Clone(e.nextProtos),
		RootCAs:                e.rootCAs,
		Time:                   e.timeFunc,
		InsecureSkipVerify:     true,
		SessionTicketsDisabled: true,
		VerifyPeerCertificate:  verifier.VerifyPeerCertificate,
	}

	uConn := utls.UClient(conn, uConfig, e.clientHelloID)
	err := uConn.BuildHandshakeState()
	if err != nil {
		return nil, nil, err
	}

	if e.stripMLKEM {
		for _, extension := range uConn.Extensions {
			if ce, ok := extension.(*utls.SupportedCurvesExtension); ok {
				ce.Curves = common.Filter(ce.Curves, func(curveID utls.CurveID) bool {
					return curveID != utls.X25519MLKEM768
				})
			}
			if ks, ok := extension.(*utls.KeyShareExtension); ok {
				ks.KeyShares = common.Filter(ks.KeyShares, func(share utls.KeyShare) bool {
					return share.Group != utls.X25519MLKEM768
				})
			}
		}
		err = uConn.BuildHandshakeState()
		if err != nil {
			return nil, nil, err
		}
	}

	hello := uConn.HandshakeState.Hello
	hello.SessionId = make([]byte, 32)
	copy(hello.Raw[39:], hello.SessionId)

	clientVer := e.clientVer
	if clientVer == [3]byte{} {
		clientVer = [3]byte{1, 8, 2}
	}
	hello.SessionId[0] = clientVer[0]
	hello.SessionId[1] = clientVer[1]
	hello.SessionId[2] = clientVer[2]
	binary.BigEndian.PutUint32(hello.SessionId[4:], uint32(nowTime.Unix()))
	copy(hello.SessionId[8:], e.shortID[:])

	publicKey, err := ecdh.X25519().NewPublicKey(e.publicKey)
	if err != nil {
		return nil, nil, err
	}
	keyShareKeys := uConn.HandshakeState.State13.KeyShareKeys
	if keyShareKeys == nil {
		return nil, nil, E.New("nil KeyShareKeys")
	}
	ecdheKey := keyShareKeys.Ecdhe
	if ecdheKey == nil {
		ecdheKey = keyShareKeys.MlkemEcdhe
	}
	if ecdheKey == nil {
		return nil, nil, E.New("nil ecdheKey")
	}
	authKey, err := ecdheKey.ECDH(publicKey)
	if err != nil {
		return nil, nil, err
	}
	if authKey == nil {
		return nil, nil, E.New("nil auth_key")
	}
	verifier.authKey = authKey
	_, err = hkdf.New(sha256.New, authKey, hello.Random[:20], []byte("REALITY")).Read(authKey)
	if err != nil {
		return nil, nil, err
	}
	aesBlock, _ := aes.NewCipher(authKey)
	aesGcmCipher, _ := cipher.NewGCM(aesBlock)
	aesGcmCipher.Seal(hello.SessionId[:0], hello.Random[20:], hello.SessionId[:16], hello.Raw)
	copy(hello.Raw[39:], hello.SessionId)

	return uConn, verifier, nil
}

func (e *compactRealityConfig) ClientHandshake(ctx context.Context, conn net.Conn) (aTLS.Conn, error) {
	nowTime := time.Now()
	if e.timeFunc != nil {
		nowTime = e.timeFunc()
	}
	uConn, verifier, err := e.buildCompactRealityUConn(conn, nowTime)
	if err != nil {
		return nil, err
	}
	err = uConn.HandshakeContext(ctx)
	if err != nil {
		return nil, err
	}
	if !verifier.verified {
		go compactRealityFallback(e.ctx, e.HandshakeTimeout(), uConn, e.serverName, e.clientHelloID)
		return nil, errCompactRealityVerificationFailed
	}
	return &compactRealityConnWrapper{uConn}, nil
}

func compactRealityFallback(ctx context.Context, timeout time.Duration, uConn net.Conn, serverName string, fingerprint utls.ClientHelloID) {
	if ctx == nil {
		ctx = context.Background()
	}
	if timeout > 0 {
		var cancel context.CancelFunc
		ctx, cancel = context.WithTimeout(ctx, timeout)
		defer cancel()
	}
	defer uConn.Close()
	stop := context.AfterFunc(ctx, func() {
		uConn.Close()
	})
	defer stop()
	transport := &http2.Transport{
		DialTLSContext: func(ctx context.Context, network, addr string, config *stdtls.Config) (net.Conn, error) {
			return uConn, nil
		},
	}
	serverAddress := M.ParseSocksaddrHostPort(serverName, 0)
	host := serverAddress.AddrString()
	if serverAddress.IsIPv6() {
		host = "[" + host + "]"
	}
	request, err := http.NewRequestWithContext(ctx, "GET", "https://"+host, nil)
	if err != nil {
		return
	}
	request.Header.Set("User-Agent", fingerprint.Client)
	request.AddCookie(&http.Cookie{Name: "padding", Value: strings.Repeat("0", mRand.Intn(32)+30)})
	response, err := transport.RoundTrip(request)
	if err != nil {
		return
	}
	_, _ = io.Copy(io.Discard, response.Body)
	response.Body.Close()
}

type compactRealityVerifier struct {
	serverName  string
	rootCAs     *x509.CertPool
	currentTime time.Time
	authKey     []byte
	verified    bool
}

func (c *compactRealityVerifier) VerifyPeerCertificate(rawCerts [][]byte, _ [][]*x509.Certificate) error {
	if len(rawCerts) == 0 {
		return E.New("empty peer certificates")
	}
	certs := make([]*x509.Certificate, 0, len(rawCerts))
	for _, raw := range rawCerts {
		cert, err := x509.ParseCertificate(raw)
		if err != nil {
			return err
		}
		certs = append(certs, cert)
	}
	if pub, ok := certs[0].PublicKey.(ed25519.PublicKey); ok {
		h := hmac.New(sha512.New, c.authKey)
		h.Write(pub)
		if bytes.Equal(h.Sum(nil), certs[0].Signature) {
			c.verified = true
			return nil
		}
	}
	opts := x509.VerifyOptions{
		Roots:         c.rootCAs,
		CurrentTime:   c.currentTime,
		DNSName:       c.serverName,
		Intermediates: x509.NewCertPool(),
	}
	for _, cert := range certs[1:] {
		opts.Intermediates.AddCert(cert)
	}
	if _, err := certs[0].Verify(opts); err != nil {
		return err
	}
	return nil
}

type compactRealityConnWrapper struct {
	*utls.UConn
}

func (c *compactRealityConnWrapper) ConnectionState() stdtls.ConnectionState {
	state := c.Conn.ConnectionState()
	//nolint:staticcheck
	return stdtls.ConnectionState{
		Version:                     state.Version,
		HandshakeComplete:           state.HandshakeComplete,
		DidResume:                   state.DidResume,
		CipherSuite:                 state.CipherSuite,
		NegotiatedProtocol:          state.NegotiatedProtocol,
		NegotiatedProtocolIsMutual:  state.NegotiatedProtocolIsMutual,
		ServerName:                  state.ServerName,
		PeerCertificates:            state.PeerCertificates,
		VerifiedChains:              state.VerifiedChains,
		SignedCertificateTimestamps: state.SignedCertificateTimestamps,
		OCSPResponse:                state.OCSPResponse,
		TLSUnique:                   state.TLSUnique,
	}
}

func (c *compactRealityConnWrapper) Upstream() any {
	return c.UConn
}

func (c *compactRealityConnWrapper) CloseWrite() error {
	return c.Close()
}

func (c *compactRealityConnWrapper) ReaderReplaceable() bool {
	return true
}

func (c *compactRealityConnWrapper) WriterReplaceable() bool {
	return false
}

const (
	realityModeAutoPQ         int32 = 0
	realityModePreferCompact  int32 = 1
	realityModePreferPQ       int32 = 2
	realityModePreferModernPQ int32 = 3
)

const modernPQFallbackLabel = "modern PQ (Chrome X25519MLKEM768 + ClientVer 26.10.0)"

type adaptiveRealityDialer struct {
	dialer         N.Dialer
	pqConfig       aTLS.Config
	compactConfig  aTLS.Config
	modernPQConfig aTLS.Config
	pqHasMLKEM     bool
	logger         logger.ContextLogger
	mode           atomic.Int32
}

var _ sbTLS.Dialer = (*adaptiveRealityDialer)(nil)

func newAdaptiveRealityDialer(
	dialer N.Dialer,
	pqConfig aTLS.Config,
	compactConfig aTLS.Config,
	modernPQConfig aTLS.Config,
	pqHasMLKEM bool,
	supportPQ *bool,
	logger logger.ContextLogger,
) *adaptiveRealityDialer {
	d := &adaptiveRealityDialer{
		dialer:         dialer,
		pqConfig:       pqConfig,
		compactConfig:  compactConfig,
		modernPQConfig: modernPQConfig,
		pqHasMLKEM:     pqHasMLKEM,
		logger:         logger,
	}
	if supportPQ != nil && !*supportPQ {
		d.mode.Store(realityModePreferCompact)
	} else if supportPQ != nil && *supportPQ {
		d.mode.Store(realityModePreferPQ)
	} else {
		d.mode.Store(realityModeAutoPQ)
	}
	return d
}

func realityAttemptContext(parent context.Context, hasFallback bool) (context.Context, context.CancelFunc) {
	if !hasFallback {
		return parent, func() {}
	}
	if parent == nil {
		parent = context.Background()
	}
	if deadline, ok := parent.Deadline(); ok {
		rem := time.Until(deadline)
		if rem < 1000*time.Millisecond {
			return parent, func() {}
		}
		budget := rem * 55 / 100
		if budget < 800*time.Millisecond {
			budget = 800 * time.Millisecond
		}
		if budget > 4*time.Second {
			budget = 4 * time.Second
		}
		return context.WithTimeout(parent, budget)
	}
	return context.WithTimeout(parent, 4*time.Second)
}

func shouldFallbackRealityError(err error) bool {
	if err == nil {
		return false
	}
	// Callers check parent ctx.Err() == nil separately so a sub-budget handshake
	// deadline exceeded can fall back while a parent timeout/cancel stops.
	if errors.Is(err, context.Canceled) {
		return false
	}
	return true
}

func isRealityVerificationError(err error) bool {
	if err == nil {
		return false
	}
	if errors.Is(err, errCompactRealityVerificationFailed) {
		return true
	}
	return strings.Contains(err.Error(), "reality verification failed")
}

func (d *adaptiveRealityDialer) dialOnce(ctx context.Context, destination M.Socksaddr, cfg aTLS.Config, splitBudget bool) (aTLS.Conn, bool, error) {
	conn, err := d.dialer.DialContext(ctx, N.NetworkTCP, destination)
	if err != nil {
		return nil, false, err
	}
	hsCtx, cancel := realityAttemptContext(ctx, splitBudget)
	tlsConn, err := aTLS.ClientHandshake(hsCtx, conn, cfg)
	cancel()
	if err != nil {
		if !isRealityVerificationError(err) {
			_ = conn.Close()
		}
		return nil, true, err
	}
	return tlsConn, true, nil
}

func (d *adaptiveRealityDialer) tryFallback(
	ctx context.Context,
	destination M.Socksaddr,
	cfg aTLS.Config,
	mode int32,
	label string,
	initialErr error,
	splitBudget bool,
) (aTLS.Conn, bool, error) {
	tlsConn, tcpConnected, err := d.dialOnce(ctx, destination, cfg, splitBudget)
	if err == nil {
		d.mode.Store(mode)
		if d.logger != nil {
			d.logger.InfoContext(ctx, "REALITY handshake switched to ", label, " after initial handshake error: ", initialErr)
		}
		return tlsConn, true, nil
	}
	return nil, tcpConnected, err
}

func (d *adaptiveRealityDialer) DialTLSContext(ctx context.Context, destination M.Socksaddr) (aTLS.Conn, error) {
	mode := d.mode.Load()
	if mode == realityModePreferCompact && d.compactConfig != nil {
		hasFallback := d.pqConfig != nil || d.modernPQConfig != nil
		tlsConn, tcpConnected, err := d.dialOnce(ctx, destination, d.compactConfig, hasFallback)
		if err == nil {
			return tlsConn, nil
		}
		if !tcpConnected || ctx.Err() != nil || !shouldFallbackRealityError(err) {
			return nil, err
		}
		if isRealityVerificationError(err) && !d.pqHasMLKEM && d.modernPQConfig != nil {
			if conn2, _, _ := d.tryFallback(ctx, destination, d.modernPQConfig, realityModePreferModernPQ, modernPQFallbackLabel, err, false); conn2 != nil {
				return conn2, nil
			}
			return nil, err
		}
		if d.pqConfig != nil {
			splitPQ := isRealityVerificationError(err) && d.modernPQConfig != nil
			conn2, tcp2, err2 := d.tryFallback(ctx, destination, d.pqConfig, realityModePreferPQ, "standard (with X25519MLKEM768)", err, splitPQ)
			if conn2 != nil {
				return conn2, nil
			}
			if tcp2 && ctx.Err() == nil && isRealityVerificationError(err2) && d.modernPQConfig != nil {
				if conn3, _, _ := d.tryFallback(ctx, destination, d.modernPQConfig, realityModePreferModernPQ, modernPQFallbackLabel, err2, false); conn3 != nil {
					return conn3, nil
				}
			}
			return nil, err
		}
		if isRealityVerificationError(err) && d.modernPQConfig != nil {
			if conn2, _, _ := d.tryFallback(ctx, destination, d.modernPQConfig, realityModePreferModernPQ, modernPQFallbackLabel, err, false); conn2 != nil {
				return conn2, nil
			}
		}
		return nil, err
	}

	if mode == realityModePreferModernPQ && d.modernPQConfig != nil {
		tlsConn, tcpConnected, err := d.dialOnce(ctx, destination, d.modernPQConfig, d.compactConfig != nil)
		if err == nil {
			return tlsConn, nil
		}
		if !tcpConnected || ctx.Err() != nil || d.compactConfig == nil || !shouldFallbackRealityError(err) {
			return nil, err
		}
		if conn2, _, _ := d.tryFallback(ctx, destination, d.compactConfig, realityModePreferCompact, "compact (without X25519MLKEM768)", err, false); conn2 != nil {
			return conn2, nil
		}
		return nil, err
	}

	// Default: realityModeAutoPQ / realityModePreferPQ
	hasFallback := d.modernPQConfig != nil || (d.pqHasMLKEM && d.compactConfig != nil)
	tlsConn, tcpConnected, err := d.dialOnce(ctx, destination, d.pqConfig, hasFallback)
	if err == nil {
		return tlsConn, nil
	}
	if !tcpConnected || ctx.Err() != nil || !shouldFallbackRealityError(err) {
		return nil, err
	}
	if isRealityVerificationError(err) {
		if !d.pqHasMLKEM && d.modernPQConfig != nil {
			if conn2, _, _ := d.tryFallback(ctx, destination, d.modernPQConfig, realityModePreferModernPQ, modernPQFallbackLabel, err, false); conn2 != nil {
				return conn2, nil
			}
			return nil, err
		}
		if d.compactConfig != nil {
			conn2, tcp2, err2 := d.tryFallback(ctx, destination, d.compactConfig, realityModePreferCompact, "compact (without X25519MLKEM768)", err, d.modernPQConfig != nil)
			if conn2 != nil {
				return conn2, nil
			}
			if tcp2 && ctx.Err() == nil && isRealityVerificationError(err2) && d.modernPQConfig != nil {
				if conn3, _, _ := d.tryFallback(ctx, destination, d.modernPQConfig, realityModePreferModernPQ, modernPQFallbackLabel, err2, false); conn3 != nil {
					return conn3, nil
				}
			}
			return nil, err
		}
		if d.modernPQConfig != nil {
			if conn2, _, _ := d.tryFallback(ctx, destination, d.modernPQConfig, realityModePreferModernPQ, modernPQFallbackLabel, err, false); conn2 != nil {
				return conn2, nil
			}
		}
		return nil, err
	}
	// Non-verification error (e.g., PQ ClientHello timeout/EOF/reset): fall back to compact only.
	if d.pqHasMLKEM && d.compactConfig != nil {
		if conn2, _, _ := d.tryFallback(ctx, destination, d.compactConfig, realityModePreferCompact, "compact (without X25519MLKEM768)", err, false); conn2 != nil {
			return conn2, nil
		}
	}
	return nil, err
}

func (d *adaptiveRealityDialer) DialContext(ctx context.Context, network string, destination M.Socksaddr) (net.Conn, error) {
	if N.NetworkName(network) != N.NetworkTCP {
		return nil, os.ErrInvalid
	}
	return d.DialTLSContext(ctx, destination)
}

func (d *adaptiveRealityDialer) ListenPacket(ctx context.Context, destination M.Socksaddr) (net.PacketConn, error) {
	return nil, os.ErrInvalid
}

func (d *adaptiveRealityDialer) Upstream() any {
	return d.dialer
}
