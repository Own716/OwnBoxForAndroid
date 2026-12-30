package libcore

import (
	"bytes"
	"context"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"libcore/device"
	"libcore/ech"
	"log"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"os"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	"github.com/sagernet/quic-go"
	"github.com/sagernet/quic-go/http3"
	"github.com/sagernet/sing/common/metadata"
	"github.com/sagernet/sing/protocol/socks"
	"github.com/sagernet/sing/protocol/socks/socks5"
	"golang.org/x/sys/unix"
)

var errFailConnectSocks5 = errors.New("fail connect socks5")

var (
	fakeIPv4Prefix = netip.MustParsePrefix("198.18.0.0/15")
	fakeIPv6Prefix = netip.MustParsePrefix("fc00::/18")
)

type HTTPClient interface {
	RestrictedTLS()
	ModernTLS()
	PinnedTLS12()
	PinnedSHA256(sumHex string)
	TrySocks5(port int32, username string, password string)
	// TryBoxOutbound 经 mainInstance 默认 outbound 拨号（纯 TUN / 禁用 mixed 时用）。
	TryBoxOutbound()
	RequireProxy()
	ForceDirect()
	TryH3Direct()
	KeepAlive()
	NewRequest() HTTPRequest
	Close()
}

type HTTPRequest interface {
	SetURL(link string) error
	SetMethod(method string)
	SetHeader(key string, value string)
	SetContent(content []byte)
	SetContentString(content string)
	SetUserAgent(userAgent string)
	AllowInsecure()
	Execute() (HTTPResponse, error)
}

type HTTPResponse interface {
	GetHeader(string) *StringBox
	GetContent() ([]byte, error)
	GetContentString() (*StringBox, error)
	WriteTo(path string) error
}

var (
	_ HTTPClient   = (*httpClient)(nil)
	_ HTTPRequest  = (*httpRequest)(nil)
	_ HTTPResponse = (*httpResponse)(nil)
)

type httpClient struct {
	tls           tls.Config
	h1h2Transport http.Transport
	h1h2Client    http.Client
	trySocks5     bool
	boxProxy      bool
	proxyRequired bool
	tryH3Direct   bool
	forceDirect   bool
}

func NewHttpClient() HTTPClient {
	client := new(httpClient)
	client.h1h2Client.Transport = &client.h1h2Transport
	client.h1h2Client.CheckRedirect = checkHTTPRedirect
	client.h1h2Transport.TLSClientConfig = &client.tls
	client.h1h2Transport.DisableKeepAlives = true
	return client
}

func (c *httpClient) ModernTLS() {
	c.tls.MinVersion = tls.VersionTLS12
	// c.tls.CipherSuites = nekoutils.Map(tls.CipherSuites(), func(it *tls.CipherSuite) uint16 { return it.ID })
}

func (c *httpClient) RestrictedTLS() {
	c.tls.MinVersion = tls.VersionTLS13
	// c.tls.CipherSuites = nekoutils.Map(nekoutils.Filter(tls.CipherSuites(), func(it *tls.CipherSuite) bool {
	// 	return nekoutils.Contains(it.SupportedVersions, uint16(tls.VersionTLS13))
	// }), func(it *tls.CipherSuite) uint16 {
	// 	return it.ID
	// })
}

func (c *httpClient) PinnedTLS12() {
	c.tls.MinVersion = tls.VersionTLS12
	c.tls.MaxVersion = tls.VersionTLS12
}

func (c *httpClient) PinnedSHA256(sumHex string) {
	c.tls.VerifyPeerCertificate = func(rawCerts [][]byte, verifiedChains [][]*x509.Certificate) error {
		for _, rawCert := range rawCerts {
			certSum := sha256.Sum256(rawCert)
			if sumHex == hex.EncodeToString(certSum[:]) {
				return nil
			}
		}
		return errors.New("pinned sha256 sum mismatch")
	}
}

// Do not forward HWID, auth or subscription headers across origins, even to
// a subdomain. Redirects must not downgrade TLS or introduce credentials.
func checkHTTPRedirect(next *http.Request, via []*http.Request) error {
	if len(via) == 0 {
		return nil
	}
	prev := via[len(via)-1].URL
	if len(via) >= 10 || next.URL.User != nil || (prev.Scheme == "https" && next.URL.Scheme != "https") {
		return errors.New("unsafe HTTP redirect")
	}
	for _, prior := range via {
		if !strings.EqualFold(prior.URL.Host, next.URL.Host) || prior.URL.Scheme != next.URL.Scheme {
			if next.Method != http.MethodGet && next.Method != http.MethodHead {
				return errors.New("cross-origin upload redirect")
			}
			next.Header = make(http.Header)
			break
		}
	}
	return nil
}

func (c *httpClient) RequireProxy() {
	c.proxyRequired = true
	c.h1h2Client.Timeout = 30 * time.Second
}

func (c *httpClient) TrySocks5(port int32, username string, password string) {
	dialer := &net.Dialer{Timeout: 10 * time.Second}
	c.h1h2Transport.DialContext = func(ctx context.Context, network, addr string) (net.Conn, error) {
		conn, err := dialer.DialContext(ctx, "tcp", "127.0.0.1:"+strconv.Itoa(int(port)))
		if err == nil {
			_ = conn.SetDeadline(time.Now().Add(10 * time.Second))
			_, err = socks.ClientHandshake5(conn, socks5.CommandConnect, metadata.ParseSocksaddr(addr), username, password)
			if err == nil {
				_ = conn.SetDeadline(time.Time{})
				return conn, nil
			}
			conn.Close()
			if c.proxyRequired {
				return nil, errors.New("proxy handshake rejected")
			}
		}
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
		if c.proxyRequired || c.tryH3Direct {
			return nil, errFailConnectSocks5
		}
		return dialer.DialContext(ctx, network, addr)
	}
	c.trySocks5 = true
}

// TryBoxOutbound 经当前 main box 默认 outbound 拨号（严格失败闭合，绝不静默回退物理直连）。
// 用于 disableMixedInbound（纯 TUN）场景：VPN 应用自身流量默认不进 tun，
// 不能再走 127.0.0.1:mixedPort（入站已不存在），必须显式经节点出站；
// 主进程跨进程通过 App 私有 Unix Domain Socket（0600 + 同 UID 校验）转发至 :bg 默认出站。
func (c *httpClient) TryBoxOutbound() {
	c.boxProxy = true
	c.h1h2Transport.DialContext = func(ctx context.Context, network, addr string) (net.Conn, error) {
		dest := metadata.ParseSocksaddr(addr)
		if b := mainInstance; b != nil && b.Box != nil {
			outbound := b.Outbound().Default()
			if outbound == nil {
				return nil, errors.New("no default outbound")
			}
			return outbound.DialContext(ctx, network, dest)
		}
		sockPath := GetBoxProxySocketPath()
		if sockPath == "" {
			if c.proxyRequired || c.tryH3Direct {
				return nil, errFailConnectSocks5
			}
			return nil, errors.New("box not running")
		}
		unixDialer := &net.Dialer{Timeout: 5 * time.Second}
		conn, err := unixDialer.DialContext(ctx, "unix", sockPath)
		if err != nil {
			if ctx.Err() != nil {
				return nil, ctx.Err()
			}
			if c.proxyRequired || c.tryH3Direct {
				return nil, errFailConnectSocks5
			}
			if isBgProcess {
				return nil, errors.New("box not running")
			}
			directDialer := &net.Dialer{Timeout: 10 * time.Second}
			return directDialer.DialContext(ctx, network, addr)
		}
		_ = conn.SetDeadline(time.Now().Add(15 * time.Second))
		_, err = socks.ClientHandshake5(conn, socks5.CommandConnect, dest, "", "")
		if err != nil {
			_ = conn.Close()
			// Never return errFailConnectSocks5 here so RawUpdater auto mode won't fall back to direct
			// when the :bg proxy socket is alive but the outbound dial itself failed.
			return nil, fmt.Errorf("box proxy dial failed: %w", err)
		}
		_ = conn.SetDeadline(time.Time{})
		return conn, nil
	}
}

func protectSocketFd(fd int) error {
	if intfBox == nil {
		return errors.New("VPN protection platform unavailable")
	}
	if isBgProcess {
		return intfBox.AutoDetectInterfaceControl(int32(fd))
	}
	path := GetProtectSocketPath()
	for attempt := 0; ; attempt++ {
		err := sendFdToProtect(fd, path)
		if err == nil {
			return nil
		}
		// An explicit rejection or a missing acknowledgement is final. Only
		// retry when no descriptor could have reached a starting listener.
		if errors.Is(err, unix.ENOENT) || errors.Is(err, unix.ECONNREFUSED) {
			if intfBox.MaySkipProtect() {
				return nil
			}
			if attempt < 2 {
				time.Sleep(25 * time.Millisecond)
				continue
			}
		}
		return fmt.Errorf("protect fd via protect_path: %w", err)
	}
}

func newProtectedDirectDialer(timeout time.Duration) *net.Dialer {
	return &net.Dialer{
		Timeout: timeout,
		Control: func(network, address string, c syscall.RawConn) error {
			var protectErr error
			if err := c.Control(func(fd uintptr) {
				protectErr = protectSocketFd(int(fd))
			}); err != nil {
				return err
			}
			return protectErr
		},
	}
}

func isFakeIPAddr(addr netip.Addr) bool {
	if !addr.IsValid() {
		return false
	}
	addr = addr.Unmap()
	return fakeIPv4Prefix.Contains(addr) || fakeIPv6Prefix.Contains(addr)
}

func resolveProtectedDirectAddrs(ctx context.Context, host string, dialer *net.Dialer) ([]netip.Addr, error) {
	filterReal := func(addrs []netip.Addr) []netip.Addr {
		out := make([]netip.Addr, 0, len(addrs))
		for _, a := range addrs {
			if a.IsValid() && !isFakeIPAddr(a) {
				out = append(out, a.Unmap())
			}
		}
		return out
	}

	if gLocalDNSTransport != nil && gLocalDNSTransport.iif != nil {
		lookupCtx, cancel := context.WithTimeout(ctx, 4*time.Second)
		done := make(chan struct{})
		response := &ExchangeContext{
			context: lookupCtx,
			done: sync.OnceFunc(func() {
				close(done)
			}),
		}
		err := gLocalDNSTransport.iif.Lookup(response, "ip", host)
		if err == nil {
			select {
			case <-done:
				if response.error == nil {
					if valid := filterReal(response.addresses); len(valid) > 0 {
						cancel()
						return valid, nil
					}
				}
			case <-lookupCtx.Done():
			}
		}
		cancel()
	}

	var lastErr error
	for _, dnsServer := range []string{"223.5.5.5:53", "1.1.1.1:53"} {
		serverAddr := dnsServer
		resolver := &net.Resolver{
			PreferGo: true,
			Dial: func(dCtx context.Context, network, _ string) (net.Conn, error) {
				return dialer.DialContext(dCtx, network, serverAddr)
			},
		}
		lookupCtx, cancel := context.WithTimeout(ctx, 3*time.Second)
		addrs, err := resolver.LookupNetIP(lookupCtx, "ip", host)
		cancel()
		if err != nil {
			lastErr = err
			continue
		}
		if valid := filterReal(addrs); len(valid) > 0 {
			return valid, nil
		}
	}
	if lastErr != nil {
		return nil, lastErr
	}
	return nil, fmt.Errorf("direct DNS lookup returned no usable address for %s", host)
}

func isLoopbackDialHost(host string) bool {
	h := strings.TrimSuffix(strings.ToLower(strings.TrimSpace(host)), ".")
	if h == "localhost" {
		return true
	}
	ip, err := netip.ParseAddr(h)
	return err == nil && ip.Unmap().IsLoopback()
}

func dialLoopbackDirect(ctx context.Context, network, host, port string) (net.Conn, error) {
	d := &net.Dialer{Timeout: 10 * time.Second}
	h := strings.TrimSuffix(strings.ToLower(strings.TrimSpace(host)), ".")
	if ip, err := netip.ParseAddr(h); err == nil {
		return d.DialContext(ctx, network, net.JoinHostPort(ip.Unmap().String(), port))
	}
	var lastErr error
	for _, literal := range []string{"127.0.0.1", "::1"} {
		conn, err := d.DialContext(ctx, network, net.JoinHostPort(literal, port))
		if err == nil {
			return conn, nil
		}
		lastErr = err
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
	}
	if lastErr != nil {
		return nil, lastErr
	}
	return nil, fmt.Errorf("loopback dial failed for %s:%s", host, port)
}

// ForceDirect 强制绑定并保护物理网卡直连拨号，且通过底层网络解析域名（彻底绕开 TUN 与 FakeIP）。
func (c *httpClient) ForceDirect() {
	c.forceDirect = true
	c.trySocks5 = false
	c.h1h2Client.Timeout = 15 * time.Second
	c.h1h2Transport.DialContext = func(ctx context.Context, network, addr string) (net.Conn, error) {
		host, port, err := net.SplitHostPort(addr)
		if err == nil && isLoopbackDialHost(host) {
			return dialLoopbackDirect(ctx, network, host, port)
		}
		dialer := newProtectedDirectDialer(10 * time.Second)
		if err != nil {
			return dialer.DialContext(ctx, network, addr)
		}
		if ip, parseErr := netip.ParseAddr(host); parseErr == nil {
			if isFakeIPAddr(ip) {
				return nil, fmt.Errorf("refusing direct dial to fakeip %s", ip)
			}
			return dialer.DialContext(ctx, network, addr)
		}
		addrs, resolveErr := resolveProtectedDirectAddrs(ctx, host, dialer)
		if resolveErr != nil {
			return nil, resolveErr
		}
		var lastErr error
		for _, ip := range addrs {
			conn, dialErr := dialer.DialContext(ctx, network, net.JoinHostPort(ip.String(), port))
			if dialErr == nil {
				return conn, nil
			}
			lastErr = dialErr
		}
		if lastErr != nil {
			return nil, lastErr
		}
		return nil, fmt.Errorf("direct dial failed for %s", addr)
	}
}

func (c *httpClient) TryH3Direct() {
	c.tryH3Direct = true
}

func (c *httpClient) KeepAlive() {
	c.h1h2Transport.ForceAttemptHTTP2 = true
	c.h1h2Transport.DisableKeepAlives = false
}

func (c *httpClient) NewRequest() HTTPRequest {
	req := &httpRequest{httpClient: c}
	req.request = http.Request{
		Method: "GET",
		Header: http.Header{},
	}
	return req
}

func (c *httpClient) Close() {
	c.h1h2Transport.CloseIdleConnections()
}

type httpRequest struct {
	*httpClient
	request http.Request
}

func (r *httpRequest) AllowInsecure() {
	r.tls.InsecureSkipVerify = true
}

func (r *httpRequest) SetURL(link string) (err error) {
	r.request.URL, err = url.Parse(link)
	if err != nil {
		return
	}
	if r.request.URL.User != nil {
		user := r.request.URL.User.Username()
		password, _ := r.request.URL.User.Password()
		r.request.SetBasicAuth(user, password)
	}
	return
}

func (r *httpRequest) SetMethod(method string) {
	r.request.Method = method
}

func (r *httpRequest) SetHeader(key string, value string) {
	r.request.Header.Set(key, value)
}

func (r *httpRequest) SetUserAgent(userAgent string) {
	r.request.Header.Set("User-Agent", userAgent)
}

func (r *httpRequest) SetContent(content []byte) {
	buffer := bytes.Buffer{}
	buffer.Write(content)
	r.request.Body = io.NopCloser(bytes.NewReader(buffer.Bytes()))
	r.request.ContentLength = int64(len(content))
}

func (r *httpRequest) SetContentString(content string) {
	r.SetContent([]byte(content))
}

func (r *httpRequest) Execute() (HTTPResponse, error) {
	defer device.DeferPanicToError("http execute", func(err error) { log.Println(err) })
	// full direct
	if r.proxyRequired && (r.forceDirect || (!r.trySocks5 && !r.boxProxy)) {
		return nil, errors.New("required proxy unavailable")
	}
	if !r.proxyRequired && r.tryH3Direct && !r.trySocks5 && !r.boxProxy {
		return r.doH3Direct()
	}
	response, err := r.h1h2Client.Do(&r.request)
	if err != nil {
		if !r.proxyRequired && r.tryH3Direct && errors.Is(err, errFailConnectSocks5) {
			return r.doH3Direct()
		}
		if errors.Is(err, errFailConnectSocks5) {
			return nil, errFailConnectSocks5
		}
		if errors.Is(err, context.Canceled) {
			return nil, context.Canceled
		}
		// url.Error contains the entire subscription URL including credentials.
		return nil, errors.New("HTTP request failed")
	}
	httpResp := &httpResponse{Response: response}
	if response.StatusCode >= 400 {
		return nil, errors.New(httpResp.errorString())
	}
	return httpResp, nil
}

type requestFunc func() (response *http.Response, err error)

func (r *httpRequest) doH3Direct() (HTTPResponse, error) {
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()

	successCh := make(chan *http.Response, 1)
	var finalErr error
	var failedCount atomic.Uint32
	var successCount atomic.Uint32
	var mu sync.Mutex

	funcs := []requestFunc{
		// Http(s) With Ech
		func() (response *http.Response, err error) {
			request := r.request.Clone(context.Background())
			echClient := &http.Client{
				CheckRedirect: checkHTTPRedirect,
				Transport: &http.Transport{
					DialTLSContext: func(ctx context.Context, network, addr string) (net.Conn, error) {
						var d net.Dialer
						c, err := d.DialContext(ctx, network, addr)
						if err != nil {
							return c, err
						}
						domain := addr
						if host, _, _ := net.SplitHostPort(addr); host != "" {
							domain = host
						}
						echTls := ech.NewECHClientConfig(domain, &r.tls, gLocalDNSTransport)
						return echTls.Client(ctx, c)
					},
					DisableKeepAlives: true,
				},
			}
			return echClient.Do(request)
		},
		// H3 HTTPS
		func() (response *http.Response, err error) {
			request := r.request.Clone(context.Background())
			h3Client := &http.Client{
				CheckRedirect: checkHTTPRedirect,
				Transport: &http3.Transport{
					TLSClientConfig: r.tls.Clone(),
					QUICConfig: &quic.Config{
						// 与 doH3Direct 整体 10s 超时保持一致，避免 QUIC 空闲超时(1s)过早触发
						// 导致 "no recent network activity" 误报订阅更新失败
						MaxIdleTimeout: 10 * time.Second,
					},
				},
			}
			return h3Client.Do(request)
		},
	}

	if r.request.URL.Scheme == "http" {
		funcs = funcs[:1]
	}

	for i, f := range funcs {
		go func(f requestFunc) {
			defer device.DeferPanicToError("http", func(err error) { log.Println(err) })
			defer func() {
				if successCount.Load() == 0 {
					if failedCount.Add(1) >= uint32(len(funcs)) {
						// 全部失败了
						cancel()
					}
				}
			}()

			var t string
			switch i {
			case 0:
				t = "http(s)"
			case 1:
				t = "h3"
			}

			// 执行HTTP请求
			rsp, err := f()
			if rsp == nil || err != nil {
				log.Println("h3 direct request", t, "failed")
				mu.Lock()
				finalErr = errors.Join(finalErr, fmt.Errorf("%s: %w", t, err))
				mu.Unlock()
				if rsp != nil && rsp.Body != nil {
					rsp.Body.Close()
				}
				return
			}

			// 处理 HTTP 状态码
			if rsp.StatusCode >= 400 {
				hr := &httpResponse{Response: rsp}
				err = fmt.Errorf("%s: %s", t, hr.errorString())
				mu.Lock()
				finalErr = errors.Join(finalErr, err)
				mu.Unlock()
				return
			}

			select {
			case successCh <- rsp:
				// 第一个成功的请求，不要关闭 body
				successCount.Add(1)
			default:
				rsp.Body.Close()
			}
		}(f)
	}

	select {
	case result := <-successCh:
		return &httpResponse{Response: result}, nil
	case <-ctx.Done():
		return nil, finalErr
	}
}

type httpResponse struct {
	*http.Response

	getContentOnce sync.Once
	content        []byte
	contentError   error
}

func (h *httpResponse) errorString() string {
	var hwidTags []string
	if strings.EqualFold(h.Header.Get("x-hwid-max-devices-reached"), "true") ||
		strings.EqualFold(h.Header.Get("x-hwid-limit"), "true") {
		hwidTags = append(hwidTags, "x-hwid-max-devices-reached")
	}
	if strings.EqualFold(h.Header.Get("x-hwid-not-supported"), "true") {
		hwidTags = append(hwidTags, "x-hwid-not-supported")
	}
	tagSuffix := ""
	if len(hwidTags) > 0 {
		tagSuffix = " [" + strings.Join(hwidTags, ",") + "]"
	}
	if h.Body != nil {
		h.Body.Close()
	}
	return fmt.Sprint("HTTP ", h.StatusCode, tagSuffix)
}

func (h *httpResponse) GetHeader(key string) *StringBox {
	return wrapString(h.Header.Get(key))
}

const (
	maxHTTPContentBytes = 32 * 1024 * 1024
	maxHTTPWriteBytes   = 256 * 1024 * 1024
)

func (h *httpResponse) GetContent() ([]byte, error) {
	h.getContentOnce.Do(func() {
		defer h.Body.Close()
		data, err := io.ReadAll(io.LimitReader(h.Body, maxHTTPContentBytes+1))
		if err != nil {
			h.contentError = err
			return
		}
		if len(data) > maxHTTPContentBytes {
			h.contentError = fmt.Errorf("HTTP response exceeds %d bytes", maxHTTPContentBytes)
			return
		}
		h.content = data
	})
	return h.content, h.contentError
}

func (h *httpResponse) GetContentString() (*StringBox, error) {
	content, err := h.getContentString()
	if err != nil {
		return nil, err
	}
	return wrapString(content), nil
}

func (h *httpResponse) getContentString() (string, error) {
	content, err := h.GetContent()
	if err != nil {
		return "", err
	}
	return string(content), nil
}

func (h *httpResponse) WriteTo(path string) error {
	defer h.Body.Close()
	file, err := os.Create(path)
	if err != nil {
		return err
	}
	success := false
	defer func() {
		_ = file.Close()
		if !success {
			_ = os.Remove(path)
		}
	}()
	written, err := io.Copy(file, io.LimitReader(h.Body, maxHTTPWriteBytes+1))
	if err != nil {
		return err
	}
	if written > maxHTTPWriteBytes {
		return fmt.Errorf("HTTP file download exceeds %d bytes", maxHTTPWriteBytes)
	}
	if err := file.Close(); err != nil {
		return err
	}
	success = true
	return nil
}
