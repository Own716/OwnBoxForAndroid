package libcore

import (
	"context"
	"crypto/tls"
	"encoding/json"
	"io"
	"net"
	"net/http"
	"net/http/httptrace"
	"net/netip"
	"strings"
	"time"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing/common"
	M "github.com/sagernet/sing/common/metadata"
)

const topologyProbeHost = "www.cloudflare.com:443"
const topologyProbeURL = "https://" + topologyProbeHost + "/cdn-cgi/trace"

var topologyNonPublic = []netip.Prefix{
	netip.MustParsePrefix("100.64.0.0/10"),
	netip.MustParsePrefix("192.0.2.0/24"),
	netip.MustParsePrefix("198.18.0.0/15"),
	netip.MustParsePrefix("198.51.100.0/24"),
	netip.MustParsePrefix("203.0.113.0/24"),
	netip.MustParsePrefix("2001:db8::/32"),
}

func parseTopologyProbeIP(body string) string {
	var result string
	for _, line := range strings.Split(body, "\n") {
		value, found := strings.CutPrefix(strings.TrimSpace(line), "ip=")
		if !found {
			continue
		}
		if result != "" {
			return ""
		}
		ip, err := netip.ParseAddr(value)
		if err != nil || ip.Zone() != "" {
			return ""
		}
		ip = ip.Unmap()
		if !ip.IsGlobalUnicast() || ip.IsPrivate() {
			return ""
		}
		for _, prefix := range topologyNonPublic {
			if prefix.Contains(ip) {
				return ""
			}
		}
		result = ip.String()
	}
	return result
}

func readTopologyProbe(client *http.Client, endpoint string) string {
	return readTopologyProbeContext(context.Background(), client, endpoint)
}

func readTopologyProbeContext(ctx context.Context, client *http.Client, endpoint string) string {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, endpoint, nil)
	if err != nil {
		return ""
	}
	req.Header.Set("Cache-Control", "no-cache")
	resp, err := client.Do(req)
	if err != nil {
		return ""
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return ""
	}
	const limit = 8192
	body, err := io.ReadAll(io.LimitReader(resp.Body, limit+1))
	if err != nil || len(body) > limit {
		return ""
	}
	return parseTopologyProbeIP(string(body))
}

type topologyProbeResult struct {
	IP        string `json:"ip"`
	EntryIP   string `json:"entry-ip,omitempty"`
	EntryPort int    `json:"entry-port,omitempty"`
}

func topologyPhysicalPeer(conn net.Conn) netip.AddrPort {
	for depth := 0; conn != nil && depth < 24; depth++ {
		switch c := conn.(type) {
		case *net.TCPConn:
			addr, ok := c.RemoteAddr().(*net.TCPAddr)
			if !ok {
				return netip.AddrPort{}
			}
			peer := addr.AddrPort()
			ip := peer.Addr().Unmap()
			// A local forwarder can hide the next socket.
			if !ip.IsGlobalUnicast() || ip.IsPrivate() || isFakeIPAddr(ip) {
				return netip.AddrPort{}
			}
			return netip.AddrPortFrom(ip, peer.Port())
		case interface{ NetConn() net.Conn }:
			conn = c.NetConn()
		case common.WithUpstream:
			conn, _ = c.Upstream().(net.Conn)
		default:
			return netip.AddrPort{}
		}
	}
	return netip.AddrPort{}
}

func ProbeTopologyDeviceIP(requestID string) string {
	ctx, done := beginToolboxRequest(requestID, 7*time.Second)
	defer done()
	client := newProtectedHTTPClient(7 * time.Second)
	defer client.CloseIdleConnections()
	client.CheckRedirect = func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }
	return readTopologyProbeContext(ctx, client, topologyProbeURL)
}

func ResolveTopologyEntryCandidates(requestID, host string) string {
	ctx, done := beginToolboxRequest(requestID, 4*time.Second)
	defer done()
	ips, err := resolveProtectedDirectAddrs(ctx, host, newProtectedDirectDialer(4*time.Second))
	if err != nil {
		return "[]"
	}
	if len(ips) > 8 {
		ips = ips[:8]
	}
	result, _ := json.Marshal(ips)
	return string(result)
}

// ProbeTopologyExitIP explicitly dials the named live outbound. It never falls
// back to the route table, default outbound, process proxy, or a direct socket.
func (b *BoxInstance) ProbeTopologyExitIP(tag string) string {
	return b.probeTopologyExit(context.Background(), tag).IP
}

func (b *BoxInstance) ProbeTopologyExitJSON(tag, requestID string) string {
	ctx, done := beginToolboxRequest(requestID, 7*time.Second)
	defer done()
	result, _ := json.Marshal(b.probeTopologyExit(ctx, tag))
	return string(result)
}

func (b *BoxInstance) probeTopologyExit(ctx context.Context, tag string) topologyProbeResult {
	if b == nil || b.Box == nil || tag == "" {
		return topologyProbeResult{}
	}
	mgr := b.Outbound()
	if mgr == nil {
		return topologyProbeResult{}
	}
	outbound, ok := mgr.Outbound(tag)
	if !ok || outbound == nil || outbound.Tag() != tag ||
		outbound.Type() == constant.TypeDirect || outbound.Type() == constant.TypeBlock ||
		outbound.Type() == constant.TypeDNS {
		return topologyProbeResult{}
	}
	// Do not attribute an adaptive group's on-demand probe to any particular
	// member based on a before/after preference snapshot.
	if _, isGroup := outbound.(adapter.OutboundGroup); isGroup {
		return topologyProbeResult{}
	}
	if _, choosesMember := outbound.(interface{ Now() string }); choosesMember {
		return topologyProbeResult{}
	}
	t := &http.Transport{
		TLSClientConfig:   &tls.Config{MinVersion: tls.VersionTLS12},
		DisableKeepAlives: true,
		DialContext: func(ctx context.Context, network, address string) (net.Conn, error) {
			if network != "tcp" || address != topologyProbeHost {
				return nil, &net.AddrError{Err: "unexpected topology probe destination", Addr: address}
			}
			return outbound.DialContext(ctx, "tcp", M.ParseSocksaddr(address))
		},
	}
	defer t.CloseIdleConnections()
	var peer netip.AddrPort
	trace := &httptrace.ClientTrace{GotConn: func(info httptrace.GotConnInfo) {
		peer = topologyPhysicalPeer(info.Conn)
	}}
	ip := readTopologyProbeContext(httptrace.WithClientTrace(ctx, trace), &http.Client{
		Transport: t,
		Timeout:   7 * time.Second,
		CheckRedirect: func(*http.Request, []*http.Request) error {
			return http.ErrUseLastResponse
		},
	}, topologyProbeURL)
	result := topologyProbeResult{IP: ip}
	if ip != "" && peer.IsValid() {
		result.EntryIP = peer.Addr().String()
		result.EntryPort = int(peer.Port())
	}
	return result
}
