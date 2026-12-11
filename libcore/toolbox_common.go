package libcore

import (
	"cmp"
	"context"
	"encoding/json"
	"net"
	"net/netip"
	"net/url"
	"slices"
	"strings"
	"syscall"
	"time"

	"golang.org/x/net/idna"
)

// ToolboxCallback streams real-time JSON state updates to Android UI.
type ToolboxCallback interface {
	OnUpdate(stateJson string)
}

func toolboxEmit(cb ToolboxCallback, v any) {
	if cb == nil {
		return
	}
	data, err := json.Marshal(v)
	if err != nil {
		return
	}
	cb.OnUpdate(string(data))
}

func toolboxProtectRawConn(c syscall.RawConn) error {
	var protectErr error
	if err := c.Control(func(fd uintptr) {
		protectErr = protectSocketFd(int(fd))
	}); err != nil {
		return err
	}
	return protectErr
}

func toolboxNewProtectedDialer(timeout time.Duration, started *time.Time) *net.Dialer {
	return &net.Dialer{
		Timeout: timeout,
		Control: func(network, address string, c syscall.RawConn) error {
			if err := toolboxProtectRawConn(c); err != nil {
				return err
			}
			if started != nil {
				*started = time.Now()
			}
			return nil
		},
	}
}

func toolboxNewProtectedListenConfig() *net.ListenConfig {
	return &net.ListenConfig{
		Control: func(network, address string, c syscall.RawConn) error {
			return toolboxProtectRawConn(c)
		},
	}
}

// toolboxParseTarget parses a user-entered host, IP literal, URL, or host:port into host/IP.
func toolboxParseTarget(raw string) (string, netip.Addr, bool) {
	text := strings.TrimSpace(raw)
	if text == "" {
		return "", netip.Addr{}, false
	}
	if strings.Contains(text, "://") {
		if parsed, err := url.Parse(text); err == nil && parsed.Host != "" {
			text = parsed.Host
		}
	} else if idx := strings.IndexAny(text, "/?#"); idx >= 0 {
		text = text[:idx]
	}
	text = strings.TrimSpace(text)
	if text == "" {
		return "", netip.Addr{}, false
	}

	if ip, err := netip.ParseAddr(text); err == nil {
		ip = ip.Unmap()
		return ip.String(), ip, true
	}
	if ap, err := netip.ParseAddrPort(text); err == nil {
		ip := ap.Addr().Unmap()
		return ip.String(), ip, true
	}

	if strings.HasPrefix(text, "[") {
		if host, _, err := net.SplitHostPort(text); err == nil {
			text = host
		} else {
			text = strings.Trim(text, "[]")
		}
	} else if strings.Count(text, ":") == 1 {
		if host, _, err := net.SplitHostPort(text); err == nil && host != "" {
			text = host
		}
	}

	// Keep existing ASCII host syntax (including local underscore names).
	// DNS and route matching both need the ASCII form for international names.
	if strings.IndexFunc(text, func(r rune) bool { return r > 127 }) >= 0 {
		ascii, err := idna.Lookup.ToASCII(text)
		if err != nil {
			return "", netip.Addr{}, false
		}
		text = ascii
	}
	text = strings.TrimSuffix(strings.TrimSpace(text), ".")
	if text == "" || len(text) > 253 {
		return "", netip.Addr{}, false
	}
	if ip, err := netip.ParseAddr(text); err == nil {
		ip = ip.Unmap()
		return ip.String(), ip, true
	}

	if !isValidToolboxHostname(text) {
		return "", netip.Addr{}, false
	}
	return strings.ToLower(text), netip.Addr{}, true
}

func isValidToolboxHostname(host string) bool {
	if host == "" || strings.HasPrefix(host, ".") || strings.HasSuffix(host, ".") {
		return false
	}
	labels := strings.Split(host, ".")
	for _, label := range labels {
		if len(label) == 0 || len(label) > 63 {
			return false
		}
		if label[0] == '-' || label[len(label)-1] == '-' {
			return false
		}
		for i := 0; i < len(label); i++ {
			c := label[i]
			isAlphaNum := (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
			if !isAlphaNum && c != '-' && c != '_' {
				return false
			}
		}
	}
	return true
}

// toolboxResolveDirectIP resolves a target using protected direct sockets bypassing VPN TUN/FakeIP.
func toolboxResolveDirectIP(ctx context.Context, target string, preferV4 bool) (netip.Addr, string) {
	host, ip, ok := toolboxParseTarget(target)
	if !ok {
		return netip.Addr{}, localPingErrorInvalid
	}
	if ip.IsValid() {
		return ip.Unmap(), ""
	}
	resolveCtx, cancel := context.WithTimeout(ctx, 5*time.Second)
	defer cancel()
	addrs, err := resolveProtectedDirectAddrs(resolveCtx, host, newProtectedDirectDialer(4*time.Second))
	if err != nil || len(addrs) == 0 {
		return netip.Addr{}, localPingErrorResolve
	}
	if preferV4 {
		for _, a := range addrs {
			if a.Is4() {
				return a.Unmap(), ""
			}
		}
	}
	return addrs[0].Unmap(), ""
}

func toolboxMedian(values []float64) float64 {
	if len(values) == 0 {
		return 0
	}
	sorted := slices.Clone(values)
	slices.SortFunc(sorted, cmp.Compare[float64])
	mid := len(sorted) / 2
	if len(sorted)%2 == 1 {
		return sorted[mid]
	}
	return (sorted[mid-1] + sorted[mid]) / 2
}
