package urltest

import (
	"context"
	"crypto/tls"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptrace"
	"net/url"
	"strings"
	"sync/atomic"
	"time"

	"github.com/sagernet/sing-box/adapter"
	E "github.com/sagernet/sing/common/exceptions"
	M "github.com/sagernet/sing/common/metadata"
	"golang.org/x/net/http2"
)

const (
	DefaultFallbackURL = "https://www.gstatic.com/generate_204"
	DefaultCFURL       = "https://cp.cloudflare.com/generate_204"
	BrowserUserAgent   = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
)

func GetFallbackLink(primaryLink string) string {
	if strings.Contains(primaryLink, "cloudflare.com") {
		return DefaultFallbackURL
	}
	return DefaultCFURL
}

// ProbeOutbound 对齐真实节点测速基准（两阶段 Keep-Alive 预热探测）：
// 阶段一（预热）：通过 detour 建立代理连接并完成目标端 TLS 握手，消除冷启动握手带来的虚高延迟；
// 阶段二（测量）：复用连接池中的保活连接发送探测，测得纯 1-RTT 真实往返时延（~100-250ms）；
// 若阶段二未能复用长连接，补发一次短探测确保测得纯 1-RTT 时延；
// 若主探测地址不可达，自动以备用地址重试，杜绝 CDN 兼容性造成的误报超时。
func ProbeOutbound(ctx context.Context, detour adapter.Outbound, link string, timeout time.Duration) (uint16, error) {
	if detour == nil {
		return 0, E.New("nil detour")
	}
	if link == "" {
		link = DefaultCFURL
	}
	if timeout <= 0 {
		timeout = 5000 * time.Millisecond
	}

	primaryTimeout := timeout
	fallbackTimeout := 3000 * time.Millisecond
	if timeout > 3500*time.Millisecond {
		primaryTimeout = timeout - 1500*time.Millisecond
	}

	delay, err := probeSingleURL(ctx, detour, link, primaryTimeout)
	if err == nil && delay > 0 {
		return delay, nil
	}

	// 备选地址重试（若上下文已取消则跳过，避免无效拨号）
	if ctx.Err() != nil {
		if err != nil {
			return 0, err
		}
		return 0, ctx.Err()
	}
	fbLink := GetFallbackLink(link)
	fbDelay, fbErr := probeSingleURL(ctx, detour, fbLink, fallbackTimeout)
	if fbErr == nil && fbDelay > 0 {
		return fbDelay, nil
	}

	if err != nil {
		return 0, err
	}
	return 0, fbErr
}

func doSingleProbeRequest(parentCtx context.Context, client *http.Client, link string, timeout time.Duration) (uint16, bool, error) {
	ctx, cancel := context.WithTimeout(parentCtx, timeout)
	defer cancel()

	var connReused atomic.Bool
	trace := &httptrace.ClientTrace{
		GotConn: func(info httptrace.GotConnInfo) {
			if info.Reused {
				connReused.Store(true)
			}
		},
	}
	req, err := http.NewRequestWithContext(httptrace.WithClientTrace(ctx, trace), http.MethodGet, link, nil)
	if err != nil {
		return 0, false, err
	}
	req.Header.Set("User-Agent", BrowserUserAgent)

	start := time.Now()
	resp, err := client.Do(req)
	if err == nil {
		_, _ = io.CopyN(io.Discard, resp.Body, 8192)
		_ = resp.Body.Close()
		if resp.StatusCode >= 500 {
			err = fmt.Errorf("HTTP error %d", resp.StatusCode)
		}
	}
	if err != nil {
		return 0, connReused.Load(), err
	}
	lat := uint16(time.Since(start).Milliseconds())
	if lat == 0 {
		lat = 1
	}
	return lat, connReused.Load(), nil
}

var probeTLSSessionCache = tls.NewLRUClientSessionCache(64)

func probeSingleURL(parentCtx context.Context, detour adapter.Outbound, link string, timeout time.Duration) (uint16, error) {
	linkURL, err := url.Parse(link)
	if err != nil {
		return 0, E.Cause(err, "parse test link")
	}
	hostname := linkURL.Hostname()

	transport := &http.Transport{
		DialContext: func(dialCtx context.Context, network, addr string) (net.Conn, error) {
			return detour.DialContext(dialCtx, network, M.ParseSocksaddr(addr))
		},
		TLSClientConfig: &tls.Config{
			ServerName:         hostname,
			NextProtos:         []string{"h2", "http/1.1"},
			ClientSessionCache: probeTLSSessionCache,
		},
		ForceAttemptHTTP2: true,
		DisableKeepAlives: false,
		MaxIdleConns:      3,
		IdleConnTimeout:   10 * time.Second,
	}
	_ = http2.ConfigureTransport(transport)
	defer transport.CloseIdleConnections()

	client := &http.Client{
		Transport: transport,
		CheckRedirect: func(req *http.Request, via []*http.Request) error {
			return http.ErrUseLastResponse
		},
	}

	// 阶段一：以标准浏览器 UA 发起 GET 预热连接
	pass1, _, err := doSingleProbeRequest(parentCtx, client, link, timeout)
	if err != nil {
		return 0, err
	}

	// 阶段二：使用独立超时复用保活长连接，避免阶段一冷握手耗尽预算而回退至虚高耗时
	pass2Timeout := min(timeout, 2500*time.Millisecond)
	lat2, reused2, err2 := doSingleProbeRequest(parentCtx, client, link, pass2Timeout)
	if err2 == nil && lat2 > 0 {
		if reused2 {
			return lat2, nil
		}
		// 阶段二未能复用长连接（如首条连接被关闭/重建），补测一次纯 1-RTT
		lat3, reused3, err3 := doSingleProbeRequest(parentCtx, client, link, pass2Timeout)
		if err3 == nil && lat3 > 0 {
			if reused3 || lat3 < lat2 {
				return lat3, nil
			}
		}
		return lat2, nil
	}

	// 远端不支持 Keep-Alive 时，回退至阶段一耗时
	return pass1, nil
}
