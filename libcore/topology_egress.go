package libcore

import (
	"context"
	"crypto/tls"
	"io"
	"net"
	"net/http"
	"net/netip"
	"strings"
	"time"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/constant"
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
	req, err := http.NewRequest(http.MethodGet, endpoint, nil)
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

// ProbeTopologyExitIP explicitly dials the named live outbound. It never falls
// back to the route table, default outbound, process proxy, or a direct socket.
func (b *BoxInstance) ProbeTopologyExitIP(tag string) string {
	if b == nil || b.Box == nil || tag == "" {
		return ""
	}
	mgr := b.Outbound()
	if mgr == nil {
		return ""
	}
	outbound, ok := mgr.Outbound(tag)
	if !ok || outbound == nil || outbound.Tag() != tag ||
		outbound.Type() == constant.TypeDirect || outbound.Type() == constant.TypeBlock ||
		outbound.Type() == constant.TypeDNS {
		return ""
	}
	// Do not attribute an adaptive group's on-demand probe to any particular
	// member based on a before/after preference snapshot.
	if _, isGroup := outbound.(adapter.OutboundGroup); isGroup {
		return ""
	}
	if _, choosesMember := outbound.(interface{ Now() string }); choosesMember {
		return ""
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
	return readTopologyProbe(&http.Client{
		Transport: t,
		Timeout:   7 * time.Second,
		CheckRedirect: func(*http.Request, []*http.Request) error {
			return http.ErrUseLastResponse
		},
	}, topologyProbeURL)
}
