package libcore

import (
	"bytes"
	"context"
	"crypto/tls"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"strconv"
	"strings"
	"time"

	D "github.com/miekg/dns"
	"github.com/sagernet/quic-go"
	"github.com/sagernet/sing-box/adapter"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
)

const (
	dnsQueryModeFollow = "follow"
	dnsQueryModeSystem = "system"
	dnsQueryModeCustom = "custom"

	dnsQueryErrorStopped = "stopped"
	dnsQueryErrorInvalid = "invalid"
	dnsQueryErrorServer  = "server"
)

type DnsQueryParams struct {
	Domain        string   `json:"domain"`
	Type          string   `json:"type"`
	Mode          string   `json:"mode"`
	Server        string   `json:"server"`
	SystemServers []string `json:"system-servers,omitempty"`
	Direct        *bool    `json:"direct,omitempty"`
}

type DnsQueryRecord struct {
	Name string `json:"name"`
	Type string `json:"type"`
	TTL  uint32 `json:"ttl"`
	Data string `json:"data"`
}

type DnsQueryResult struct {
	Domain   string           `json:"domain"`
	Type     string           `json:"type"`
	Mode     string           `json:"mode"`
	Server   string           `json:"server"`
	Direct   bool             `json:"direct"`
	Rcode    string           `json:"rcode"`
	Answers  []DnsQueryRecord `json:"answers"`
	Elapsed  float64          `json:"elapsed"`
	Route    string           `json:"route"`
	Outbound string           `json:"outbound"`
	Error    string           `json:"error"`
}

type dnsServerSpec struct {
	scheme  string // udp, tcp, tls, https, quic
	host    string
	port    uint16
	rawURL  string
	display string
}

func parseDnsServerSpec(raw string) (dnsServerSpec, error) {
	text := strings.TrimSpace(raw)
	if text == "" {
		return dnsServerSpec{}, errors.New("empty dns server")
	}

	if !strings.Contains(text, "://") {
		if ip, err := netip.ParseAddr(strings.Trim(text, "[]")); err == nil {
			ip = ip.Unmap()
			return dnsServerSpec{
				scheme:  "udp",
				host:    ip.String(),
				port:    53,
				display: net.JoinHostPort(ip.String(), "53"),
			}, nil
		}
		if ap, err := netip.ParseAddrPort(text); err == nil {
			ip := ap.Addr().Unmap()
			return dnsServerSpec{
				scheme:  "udp",
				host:    ip.String(),
				port:    ap.Port(),
				display: ap.String(),
			}, nil
		}
		host, portStr, err := net.SplitHostPort(text)
		if err == nil && host != "" {
			port, pErr := strconv.Atoi(portStr)
			if pErr != nil || port <= 0 || port > 65535 {
				return dnsServerSpec{}, errors.New("invalid dns port")
			}
			return dnsServerSpec{
				scheme:  "udp",
				host:    host,
				port:    uint16(port),
				display: net.JoinHostPort(host, portStr),
			}, nil
		}
		if _, _, ok := toolboxParseTarget(text); ok {
			return dnsServerSpec{
				scheme:  "udp",
				host:    text,
				port:    53,
				display: net.JoinHostPort(text, "53"),
			}, nil
		}
		return dnsServerSpec{}, errors.New("invalid dns server")
	}

	u, err := url.Parse(text)
	if err != nil || u.Hostname() == "" {
		return dnsServerSpec{}, errors.New("invalid dns server url")
	}
	scheme := strings.ToLower(u.Scheme)
	host := u.Hostname()
	var defaultPort uint16
	switch scheme {
	case "udp", "tcp":
		defaultPort = 53
	case "tls", "quic":
		defaultPort = 853
	case "https":
		defaultPort = 443
	default:
		return dnsServerSpec{}, fmt.Errorf("unsupported dns scheme: %s", scheme)
	}
	port := defaultPort
	if u.Port() != "" {
		parsed, pErr := strconv.Atoi(u.Port())
		if pErr != nil || parsed <= 0 || parsed > 65535 {
			return dnsServerSpec{}, errors.New("invalid dns port")
		}
		port = uint16(parsed)
	}
	if scheme == "https" && (u.Path == "" || u.Path == "/") {
		u.Path = "/dns-query"
	}
	return dnsServerSpec{
		scheme:  scheme,
		host:    host,
		port:    port,
		rawURL:  u.String(),
		display: text,
	}, nil
}

func dnsQueryType(value string) uint16 {
	if kind, ok := D.StringToType[strings.ToUpper(strings.TrimSpace(value))]; ok {
		return kind
	}
	return D.TypeA
}

func dnsRecordData(rr D.RR) string {
	switch record := rr.(type) {
	case *D.A:
		return record.A.String()
	case *D.AAAA:
		return record.AAAA.String()
	case *D.CNAME:
		return record.Target
	case *D.NS:
		return record.Ns
	case *D.PTR:
		return record.Ptr
	case *D.MX:
		return record.Mx + " (" + strconv.Itoa(int(record.Preference)) + ")"
	case *D.TXT:
		return strings.Join(record.Txt, " ")
	}
	header := rr.Header().String()
	return strings.TrimSpace(strings.TrimPrefix(rr.String(), header))
}

func (s dnsServerSpec) resolveIP(ctx context.Context, box *BoxInstance, direct bool) (netip.Addr, error) {
	if ip, err := netip.ParseAddr(s.host); err == nil {
		return ip.Unmap(), nil
	}
	if !direct && box != nil && box.Box != nil && box.dnsRouter != nil {
		addrs, err := box.dnsRouter.Lookup(ctx, s.host, adapter.DNSQueryOptions{})
		if err == nil && len(addrs) > 0 {
			for _, a := range addrs {
				if a.IsValid() && !isFakeIPAddr(a) {
					return a.Unmap(), nil
				}
			}
		}
	}
	addr, code := toolboxResolveDirectIP(ctx, s.host, true)
	if code != "" {
		return netip.Addr{}, fmt.Errorf("resolve dns server %s: %s", s.host, code)
	}
	return addr, nil
}

func (s dnsServerSpec) dialTCP(ctx context.Context, box *BoxInstance, direct bool) (net.Conn, error) {
	ip, err := s.resolveIP(ctx, box, direct)
	if err != nil {
		return nil, err
	}
	addrPort := netip.AddrPortFrom(ip, s.port)
	if !direct && box != nil && box.Box != nil {
		outbound := box.Outbound().Default()
		if outbound == nil {
			return nil, errors.New("no default outbound")
		}
		return outbound.DialContext(ctx, N.NetworkTCP, M.SocksaddrFromNetIP(addrPort))
	}
	return newProtectedDirectDialer(6 * time.Second).DialContext(ctx, "tcp", addrPort.String())
}

func (s dnsServerSpec) exchangeCustom(ctx context.Context, msg *D.Msg, box *BoxInstance, direct bool) (*D.Msg, error) {
	deadline, hasDeadline := ctx.Deadline()
	if !hasDeadline {
		deadline = time.Now().Add(8 * time.Second)
	}

	switch s.scheme {
	case "udp":
		ip, err := s.resolveIP(ctx, box, direct)
		if err != nil {
			return nil, err
		}
		addrPort := netip.AddrPortFrom(ip, s.port)
		var conn net.Conn
		if !direct && box != nil && box.Box != nil {
			outbound := box.Outbound().Default()
			if outbound == nil {
				return nil, errors.New("no default outbound")
			}
			conn, err = outbound.DialContext(ctx, N.NetworkUDP, M.SocksaddrFromNetIP(addrPort))
		} else {
			conn, err = newProtectedDirectDialer(6 * time.Second).DialContext(ctx, "udp", addrPort.String())
		}
		if err != nil {
			return nil, err
		}
		defer conn.Close()
		return exchangeWireConn(conn, msg, deadline, true)

	case "tcp":
		conn, err := s.dialTCP(ctx, box, direct)
		if err != nil {
			return nil, err
		}
		defer conn.Close()
		return exchangeWireConn(conn, msg, deadline, false)

	case "tls":
		rawConn, err := s.dialTCP(ctx, box, direct)
		if err != nil {
			return nil, err
		}
		tlsConn := tls.Client(rawConn, &tls.Config{
			ServerName: s.host,
			NextProtos: []string{"dot"},
		})
		_ = tlsConn.SetDeadline(deadline)
		if err := tlsConn.HandshakeContext(ctx); err != nil {
			_ = tlsConn.Close()
			return nil, err
		}
		defer tlsConn.Close()
		return exchangeWireConn(tlsConn, msg, deadline, false)

	case "https":
		packed, err := msg.Pack()
		if err != nil {
			return nil, err
		}
		transport := &http.Transport{
			DisableKeepAlives: true,
			TLSClientConfig:   &tls.Config{ServerName: s.host},
			ForceAttemptHTTP2: true,
			DialContext: func(dCtx context.Context, network, addr string) (net.Conn, error) {
				if !strings.HasPrefix(network, "tcp") {
					return nil, fmt.Errorf("unsupported network %s", network)
				}
				return s.dialTCP(dCtx, box, direct)
			},
		}
		defer transport.CloseIdleConnections()
		client := &http.Client{Transport: transport, Timeout: 8 * time.Second}
		req, err := http.NewRequestWithContext(ctx, http.MethodPost, s.rawURL, bytes.NewReader(packed))
		if err != nil {
			return nil, err
		}
		req.Header.Set("Content-Type", "application/dns-message")
		req.Header.Set("Accept", "application/dns-message")
		resp, err := client.Do(req)
		if err != nil {
			return nil, err
		}
		defer resp.Body.Close()
		if resp.StatusCode < 200 || resp.StatusCode >= 300 {
			return nil, fmt.Errorf("doh http status %d", resp.StatusCode)
		}
		body, err := io.ReadAll(io.LimitReader(resp.Body, 65536))
		if err != nil {
			return nil, err
		}
		reply := new(D.Msg)
		if err := reply.Unpack(body); err != nil {
			return nil, err
		}
		return reply, nil

	case "quic":
		ip, err := s.resolveIP(ctx, box, direct)
		if err != nil {
			return nil, err
		}
		addrPort := netip.AddrPortFrom(ip, s.port)
		udpAddr := net.UDPAddrFromAddrPort(addrPort)
		var pc net.PacketConn
		if !direct && box != nil && box.Box != nil {
			outbound := box.Outbound().Default()
			if outbound == nil {
				return nil, errors.New("no default outbound")
			}
			pc, err = outbound.ListenPacket(ctx, M.SocksaddrFromNetIP(addrPort))
		} else {
			pc, err = toolboxNewProtectedListenConfig().ListenPacket(ctx, "udp", ":0")
		}
		if err != nil {
			return nil, err
		}
		defer pc.Close()
		tr := &quic.Transport{Conn: pc}
		defer tr.Close()
		tlsConf := &tls.Config{
			ServerName: s.host,
			NextProtos: []string{"doq"},
		}
		qConn, err := tr.Dial(ctx, udpAddr, tlsConf, &quic.Config{InitialPacketSize: 1200})
		if err != nil {
			return nil, err
		}
		defer qConn.CloseWithError(0, "")
		stream, err := qConn.OpenStreamSync(ctx)
		if err != nil {
			return nil, err
		}
		_ = stream.SetDeadline(deadline)
		doqMsg := msg.Copy()
		doqMsg.Id = 0
		packed, err := doqMsg.Pack()
		if err != nil {
			_ = stream.Close()
			return nil, err
		}
		frame := make([]byte, 2+len(packed))
		binary.BigEndian.PutUint16(frame[:2], uint16(len(packed)))
		copy(frame[2:], packed)
		if _, err := stream.Write(frame); err != nil {
			_ = stream.Close()
			return nil, err
		}
		_ = stream.Close()
		var lenBuf [2]byte
		if _, err := io.ReadFull(stream, lenBuf[:]); err != nil {
			return nil, err
		}
		respLen := binary.BigEndian.Uint16(lenBuf[:])
		if respLen == 0 {
			return nil, errors.New("empty doq response")
		}
		respBuf := make([]byte, respLen)
		if _, err := io.ReadFull(stream, respBuf); err != nil {
			return nil, err
		}
		reply := new(D.Msg)
		if err := reply.Unpack(respBuf); err != nil {
			return nil, err
		}
		return reply, nil

	default:
		return nil, fmt.Errorf("unsupported dns scheme: %s", s.scheme)
	}
}

func exchangeWireConn(rawConn net.Conn, msg *D.Msg, deadline time.Time, udp bool) (*D.Msg, error) {
	dc := &D.Conn{Conn: rawConn}
	if udp {
		dc.UDPSize = D.DefaultMsgSize
	}
	_ = dc.SetDeadline(deadline)
	if err := dc.WriteMsg(msg); err != nil {
		return nil, err
	}
	return dc.ReadMsg()
}

func exchangeSystemDns(ctx context.Context, domain string, kind uint16) (*D.Msg, error) {
	return exchangeSystemDnsWithServers(ctx, domain, kind, nil)
}

func exchangeSystemDnsWithServers(ctx context.Context, domain string, kind uint16, systemServers []string) (*D.Msg, error) {
	msg := &D.Msg{}
	msg.SetQuestion(D.Fqdn(domain), kind)
	msg.RecursionDesired = true

	var lastErr error
	for _, rawSrv := range systemServers {
		srv := strings.TrimSpace(rawSrv)
		if srv == "" {
			continue
		}
		if addr, err := netip.ParseAddr(strings.Trim(srv, "[]")); err == nil && addr.IsValid() {
			srv = net.JoinHostPort(addr.Unmap().String(), "53")
		}
		spec, parseErr := parseDnsServerSpec(srv)
		if parseErr != nil {
			continue
		}
		subCtx, cancel := context.WithTimeout(ctx, 2500*time.Millisecond)
		reply, err := spec.exchangeCustom(subCtx, msg, nil, true)
		cancel()
		if err == nil && reply != nil {
			return reply, nil
		}
		if err != nil {
			lastErr = err
		}
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
	}

	if gLocalDNSTransport != nil && (kind == D.TypeA || kind == D.TypeAAAA) {
		if reply, err := gLocalDNSTransport.Exchange(ctx, msg); err == nil && reply != nil {
			return reply, nil
		} else if err != nil {
			lastErr = err
		}
	}

	// Fallback for non-A/AAAA or when Android raw/local transport is unavailable.
	for _, fallbackSrv := range []string{"114.114.114.114:53", "8.8.8.8:53"} {
		spec, parseErr := parseDnsServerSpec(fallbackSrv)
		if parseErr != nil {
			continue
		}
		subCtx, cancel := context.WithTimeout(ctx, 2500*time.Millisecond)
		reply, err := spec.exchangeCustom(subCtx, msg, nil, true)
		cancel()
		if err == nil && reply != nil {
			return reply, nil
		}
		if err != nil {
			lastErr = err
		}
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
	}

	resolver := net.DefaultResolver
	reply := &D.Msg{}
	reply.SetReply(msg)
	ttl := uint32(60)
	fqdn := D.Fqdn(domain)
	switch kind {
	case D.TypeA, D.TypeAAAA:
		network := "ip4"
		if kind == D.TypeAAAA {
			network = "ip6"
		}
		ips, err := resolver.LookupNetIP(ctx, network, domain)
		if err != nil {
			if lastErr != nil {
				return nil, lastErr
			}
			return nil, err
		}
		for _, ip := range ips {
			if kind == D.TypeA && ip.Is4() {
				reply.Answer = append(reply.Answer, &D.A{
					Hdr: D.RR_Header{Name: fqdn, Rrtype: D.TypeA, Class: D.ClassINET, Ttl: ttl},
					A:   ip.AsSlice(),
				})
			} else if kind == D.TypeAAAA && ip.Is6() {
				reply.Answer = append(reply.Answer, &D.AAAA{
					Hdr:  D.RR_Header{Name: fqdn, Rrtype: D.TypeAAAA, Class: D.ClassINET, Ttl: ttl},
					AAAA: ip.AsSlice(),
				})
			}
		}
		return reply, nil
	case D.TypeCNAME:
		cname, err := resolver.LookupCNAME(ctx, domain)
		if err != nil {
			return nil, err
		}
		reply.Answer = append(reply.Answer, &D.CNAME{
			Hdr:    D.RR_Header{Name: fqdn, Rrtype: D.TypeCNAME, Class: D.ClassINET, Ttl: ttl},
			Target: D.Fqdn(cname),
		})
		return reply, nil
	case D.TypeMX:
		mxs, err := resolver.LookupMX(ctx, domain)
		if err != nil {
			return nil, err
		}
		for _, mx := range mxs {
			reply.Answer = append(reply.Answer, &D.MX{
				Hdr:        D.RR_Header{Name: fqdn, Rrtype: D.TypeMX, Class: D.ClassINET, Ttl: ttl},
				Preference: mx.Pref,
				Mx:         D.Fqdn(mx.Host),
			})
		}
		return reply, nil
	case D.TypeTXT:
		txts, err := resolver.LookupTXT(ctx, domain)
		if err != nil {
			return nil, err
		}
		for _, txt := range txts {
			reply.Answer = append(reply.Answer, &D.TXT{
				Hdr: D.RR_Header{Name: fqdn, Rrtype: D.TypeTXT, Class: D.ClassINET, Ttl: ttl},
				Txt: []string{txt},
			})
		}
		return reply, nil
	case D.TypeNS:
		nss, err := resolver.LookupNS(ctx, domain)
		if err != nil {
			return nil, err
		}
		for _, ns := range nss {
			reply.Answer = append(reply.Answer, &D.NS{
				Hdr: D.RR_Header{Name: fqdn, Rrtype: D.TypeNS, Class: D.ClassINET, Ttl: ttl},
				Ns:  D.Fqdn(ns.Host),
			})
		}
		return reply, nil
	default:
		if lastErr != nil {
			return nil, lastErr
		}
		return nil, errors.New("system dns lookup failed")
	}
}

func runDnsQuery(ctx context.Context, params DnsQueryParams, box *BoxInstance) DnsQueryResult {
	kind := dnsQueryType(params.Type)
	direct := true
	if params.Direct != nil {
		direct = *params.Direct
	}
	mode := strings.ToLower(strings.TrimSpace(params.Mode))
	switch mode {
	case dnsQueryModeSystem, dnsQueryModeCustom:
	default:
		mode = dnsQueryModeFollow
	}

	result := DnsQueryResult{
		Domain:  strings.TrimSuffix(strings.ToLower(strings.TrimSpace(params.Domain)), "."),
		Type:    D.TypeToString[kind],
		Mode:    mode,
		Direct:  direct,
		Answers: []DnsQueryRecord{},
	}

	host, _, ok := toolboxParseTarget(params.Domain)
	if !ok || host == "" {
		result.Error = dnsQueryErrorInvalid
		return result
	}
	result.Domain = host

	msg := &D.Msg{}
	msg.SetQuestion(D.Fqdn(host), kind)
	msg.RecursionDesired = true

	queryCtx, cancel := context.WithTimeout(ctx, 8*time.Second)
	defer cancel()

	var (
		reply *D.Msg
		err   error
	)

	start := time.Now()
	switch mode {
	case dnsQueryModeCustom:
		spec, parseErr := parseDnsServerSpec(params.Server)
		if parseErr != nil {
			result.Error = dnsQueryErrorServer
			return result
		}
		result.Server = spec.display
		useDirect := direct || box == nil || box.Box == nil
		result.Direct = useDirect
		if useDirect {
			result.Route = "direct"
			result.Outbound = "DIRECT"
		} else {
			result.Route = "proxy"
			if ob := box.Outbound().Default(); ob != nil {
				result.Outbound = ob.Tag()
			}
		}
		reply, err = spec.exchangeCustom(queryCtx, msg, box, useDirect)

	case dnsQueryModeSystem:
		result.Server = "system"
		result.Direct = true
		result.Route = "system"
		reply, err = exchangeSystemDnsWithServers(queryCtx, host, kind, params.SystemServers)

	default:
		result.Mode = dnsQueryModeFollow
		if box == nil || box.Box == nil || box.dnsRouter == nil {
			result.Error = dnsQueryErrorStopped
			return result
		}
		result.Direct = false
		result.Server = "sing-box"
		if ob := box.Outbound().Default(); ob != nil {
			result.Outbound = ob.Tag()
		}
		reply, err = box.dnsRouter.Exchange(queryCtx, msg, adapter.DNSQueryOptions{})
	}
	result.Elapsed = float64(time.Since(start).Microseconds()) / 1000

	if err != nil {
		result.Error = err.Error()
		return result
	}
	if reply == nil {
		result.Error = "empty response"
		return result
	}

	if rcodeText, ok := D.RcodeToString[reply.Rcode]; ok {
		result.Rcode = rcodeText
	} else {
		result.Rcode = strconv.Itoa(reply.Rcode)
	}

	fakeDetected := false
	for _, rr := range reply.Answer {
		header := rr.Header()
		typeName := D.TypeToString[header.Rrtype]
		if typeName == "" {
			typeName = "TYPE" + strconv.Itoa(int(header.Rrtype))
		}
		data := strings.TrimSuffix(dnsRecordData(rr), ".")
		if aRec, ok := rr.(*D.A); ok {
			if ip, ipOk := netip.AddrFromSlice(aRec.A); ipOk && isFakeIPAddr(ip) {
				fakeDetected = true
			}
		} else if aaaaRec, ok := rr.(*D.AAAA); ok {
			if ip, ipOk := netip.AddrFromSlice(aaaaRec.AAAA); ipOk && isFakeIPAddr(ip) {
				fakeDetected = true
			}
		}
		result.Answers = append(result.Answers, DnsQueryRecord{
			Name: strings.TrimSuffix(header.Name, "."),
			Type: typeName,
			TTL:  header.Ttl,
			Data: data,
		})
	}
	if mode == dnsQueryModeFollow {
		if fakeDetected {
			result.Route = "fake-ip"
		} else if result.Route == "" {
			result.Route = "normal"
		}
	}
	return result
}

// QueryDns executes a system or protected-direct custom DNS query in the main process.
func QueryDns(paramsJson string) string {
	params := DnsQueryParams{}
	_ = json.Unmarshal([]byte(paramsJson), &params)
	res := runDnsQuery(context.Background(), params, mainInstance)
	data, _ := json.Marshal(res)
	return string(data)
}

// QueryDnsJSON executes a DNS query inside the active :bg sing-box instance.
func (b *BoxInstance) QueryDnsJSON(paramsJson string) string {
	params := DnsQueryParams{}
	_ = json.Unmarshal([]byte(paramsJson), &params)
	res := runDnsQuery(context.Background(), params, b)
	data, _ := json.Marshal(res)
	return string(data)
}
