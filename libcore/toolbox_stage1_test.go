package libcore

import (
	"context"
	"encoding/binary"
	"encoding/json"
	"net"
	"net/netip"
	"strings"
	"testing"
	"time"

	D "github.com/miekg/dns"
	"golang.org/x/net/icmp"
	"golang.org/x/net/ipv4"
	"golang.org/x/net/ipv6"
)

func TestToolboxParseTarget(t *testing.T) {
	cases := []struct {
		raw    string
		wantH  string
		wantIP string
		wantOK bool
	}{
		{"1.1.1.1", "1.1.1.1", "1.1.1.1", true},
		{"  https://Example.COM:8443/path?a=1 ", "example.com", "", true},
		{"[::ffff:8.8.8.8]:443", "8.8.8.8", "8.8.8.8", true},
		{"[2001:4860:4860::8888]:53", "2001:4860:4860::8888", "2001:4860:4860::8888", true},
		{"dns.google.", "dns.google", "", true},
		{"https://例子。测试:8443/path", "xn--fsqu00a.xn--0zwm56d", "", true},
		{"例子.测试.", "xn--fsqu00a.xn--0zwm56d", "", true},
		{"例子..测试", "", "", false},
		{"local_service", "local_service", "", true},
		{"bad host/name", "bad host", "", false},
		{"   ", "", "", false},
	}

	for _, tc := range cases {
		host, ip, ok := toolboxParseTarget(tc.raw)
		if ok != tc.wantOK {
			t.Fatalf("toolboxParseTarget(%q) ok=%v, want %v (host=%q ip=%v)", tc.raw, ok, tc.wantOK, host, ip)
		}
		if !tc.wantOK {
			continue
		}
		if host != tc.wantH {
			t.Fatalf("toolboxParseTarget(%q) host=%q, want %q", tc.raw, host, tc.wantH)
		}
		gotIP := ""
		if ip.IsValid() {
			gotIP = ip.String()
		}
		if gotIP != tc.wantIP {
			t.Fatalf("toolboxParseTarget(%q) ip=%q, want %q", tc.raw, gotIP, tc.wantIP)
		}
	}
}

func TestNormalizeLocalPingAndTracerouteParams(t *testing.T) {
	p1 := normalizeLocalPingParams(LocalPingParams{Protocol: "unknown", Port: 99999, Count: 0, Interval: 10, Size: 99999})
	if p1.Protocol != localPingICMP || p1.Port != 0 || p1.Count != 10 || p1.Interval != localPingMinInterval || p1.Size != localPingMaxSize {
		t.Fatalf("unexpected normalized icmp params: %+v", p1)
	}

	p2 := normalizeLocalPingParams(LocalPingParams{Protocol: "tcp", Count: 50000, Interval: 20000, Size: 64})
	if p2.Protocol != localPingTCP || p2.Port != 443 || p2.Count != localPingMaxCount || p2.Interval != localPingMaxInterval || p2.Size != 0 {
		t.Fatalf("unexpected normalized tcp params: %+v", p2)
	}

	p3 := normalizeLocalPingParams(LocalPingParams{Protocol: "udp"})
	if p3.Protocol != localPingUDP || p3.Port != 53 || p3.Size != len(localPingDNSQuery(0)) {
		t.Fatalf("unexpected normalized udp params: %+v", p3)
	}

	tr := normalizeTracerouteParams(TracerouteParams{MaxHops: 100, Count: 2000, Interval: 50})
	if tr.MaxHops != tracerouteMaxHops || tr.Count != tracerouteMaxCount || tr.Interval != tracerouteMinInterval {
		t.Fatalf("unexpected normalized traceroute params: %+v", tr)
	}
}

func TestTraceParseAndHopStats(t *testing.T) {
	innerEcho, err := (&icmp.Message{
		Type: ipv4.ICMPTypeEcho,
		Body: &icmp.Echo{ID: 0x1234, Seq: 7, Data: []byte("test")},
	}).Marshal(nil)
	if err != nil {
		t.Fatal(err)
	}
	ipv4Hdr := make([]byte, 20)
	ipv4Hdr[0] = 0x45
	ipv4Hdr[9] = 1
	timeEx, err := (&icmp.Message{
		Type: ipv4.ICMPTypeTimeExceeded,
		Body: &icmp.TimeExceeded{Data: append(ipv4Hdr, innerEcho...)},
	}).Marshal(nil)
	if err != nil {
		t.Fatal(err)
	}
	ev, ok := traceParse(timeEx, false)
	if !ok || ev.status != traceStatusHop || ev.id != 0x1234 || ev.seq != 7 {
		t.Fatalf("traceParse v4 TimeExceeded failed: ok=%v ev=%+v", ok, ev)
	}

	innerEcho6, err := (&icmp.Message{
		Type: ipv6.ICMPTypeEchoRequest,
		Body: &icmp.Echo{ID: 0xabcd, Seq: 9, Data: []byte("test6")},
	}).Marshal(nil)
	if err != nil {
		t.Fatal(err)
	}
	ipv6Hdr := make([]byte, 40)
	ipv6Hdr[0] = 0x60
	ipv6Hdr[6] = 58
	unreach6, err := (&icmp.Message{
		Type: ipv6.ICMPTypeDestinationUnreachable,
		Body: &icmp.DstUnreach{Data: append(ipv6Hdr, innerEcho6...)},
	}).Marshal(nil)
	if err != nil {
		t.Fatal(err)
	}
	ev6, ok := traceParse(unreach6, true)
	if !ok || ev6.status != traceStatusUnreachable || ev6.id != 0xabcd || ev6.seq != 9 {
		t.Fatalf("traceParse v6 DstUnreach failed: ok=%v ev=%+v", ok, ev6)
	}

	var hop TracerouteHop
	hop.TTL = 2
	hop.add(traceReply{status: traceStatusHop, from: netip.MustParseAddr("10.0.0.1"), rtt: 10})
	hop.add(traceReply{status: traceStatusHop, from: netip.MustParseAddr("10.0.0.1"), rtt: 20})
	hop.add(traceReply{status: traceStatusLost})
	if hop.Sent != 3 || hop.Received != 2 || len(hop.Addrs) != 1 || hop.Best != 10 || hop.Worst != 20 || hop.Avg != 15 {
		t.Fatalf("unexpected hop stats: %+v", hop)
	}
}

func TestStunPacketBuildParseAndClassifyNat(t *testing.T) {
	req, id := newStunRequestFlags(stunChangeIP | stunChangePort)
	if len(req) != 28 || req[27] != (stunChangeIP|stunChangePort) {
		t.Fatalf("unexpected STUN request packet len=%d flags=%x", len(req), req[27])
	}

	// Build Binding Success Response with XOR-MAPPED-ADDRESS (198.51.100.2:54321) and OTHER-ADDRESS (203.0.113.9:3479)
	resp := make([]byte, 20+12+12+12)
	resp[0] = 0x01
	resp[1] = 0x01
	binary.BigEndian.PutUint16(resp[2:4], 36)
	copy(resp[4:8], []byte{0x21, 0x12, 0xA4, 0x42})
	copy(resp[8:20], id[:])

	// XOR-MAPPED-ADDRESS
	binary.BigEndian.PutUint16(resp[20:22], stunAttrXorMapped)
	binary.BigEndian.PutUint16(resp[22:24], 8)
	resp[25] = 0x01
	binary.BigEndian.PutUint16(resp[26:28], 54321^0x2112)
	resp[28] = 198 ^ 0x21
	resp[29] = 51 ^ 0x12
	resp[30] = 100 ^ 0xA4
	resp[31] = 2 ^ 0x42

	// OTHER-ADDRESS
	binary.BigEndian.PutUint16(resp[32:34], stunAttrOther)
	binary.BigEndian.PutUint16(resp[34:36], 8)
	resp[37] = 0x01
	binary.BigEndian.PutUint16(resp[38:40], 3479)
	copy(resp[40:44], []byte{203, 0, 113, 9})

	// SOFTWARE ("mock")
	binary.BigEndian.PutUint16(resp[44:46], stunAttrSoftware)
	binary.BigEndian.PutUint16(resp[46:48], 4)
	copy(resp[48:52], []byte("mock"))

	parsedID, ok := parseStunResponse(resp)
	if !ok || parsedID != id {
		t.Fatalf("parseStunResponse failed: ok=%v", ok)
	}
	parsed, ok := parseStunReply(resp, id)
	if !ok {
		t.Fatalf("parseStunReply failed")
	}
	if parsed.mapped.String() != "198.51.100.2:54321" {
		t.Fatalf("mapped=%s, want 198.51.100.2:54321", parsed.mapped.String())
	}
	if parsed.other.String() != "203.0.113.9:3479" {
		t.Fatalf("other=%s, want 203.0.113.9:3479", parsed.other.String())
	}
	if parsed.software != "mock" {
		t.Fatalf("software=%q, want mock", parsed.software)
	}

	if got := classifyNat(true, natMappingIndependent, natMappingIndependent); got != natTypeOpen {
		t.Fatalf("classifyNat(public)=%s", got)
	}
	if got := classifyNat(false, natMappingIndependent, natMappingIndependent); got != natTypeFullCone {
		t.Fatalf("classifyNat(full-cone)=%s", got)
	}
	if got := classifyNat(false, natMappingIndependent, natMappingAddress); got != natTypeRestricted {
		t.Fatalf("classifyNat(restricted)=%s", got)
	}
	if got := classifyNat(false, natMappingIndependent, natMappingAddressPort); got != natTypePortRestricted {
		t.Fatalf("classifyNat(port-restricted)=%s", got)
	}
	if got := classifyNat(false, natMappingAddressPort, natMappingAddressPort); got != natTypeSymmetric {
		t.Fatalf("classifyNat(symmetric)=%s", got)
	}
}

func TestParseDnsServerSpecAndRecordData(t *testing.T) {
	tests := []struct {
		raw        string
		wantScheme string
		wantHost   string
		wantPort   uint16
		wantErr    bool
	}{
		{"8.8.8.8", "udp", "8.8.8.8", 53, false},
		{"1.1.1.1:5353", "udp", "1.1.1.1", 5353, false},
		{"tcp://9.9.9.9", "tcp", "9.9.9.9", 53, false},
		{"tls://dns.google", "tls", "dns.google", 853, false},
		{"https://dns.google/dns-query", "https", "dns.google", 443, false},
		{"quic://dns.adguard-dns.com", "quic", "dns.adguard-dns.com", 853, false},
		{"ftp://bad", "", "", 0, true},
		{"", "", "", 0, true},
	}
	for _, tc := range tests {
		spec, err := parseDnsServerSpec(tc.raw)
		if (err != nil) != tc.wantErr {
			t.Fatalf("parseDnsServerSpec(%q) err=%v wantErr=%v", tc.raw, err, tc.wantErr)
		}
		if tc.wantErr {
			continue
		}
		if spec.scheme != tc.wantScheme || spec.host != tc.wantHost || spec.port != tc.wantPort {
			t.Fatalf("parseDnsServerSpec(%q) got %+v", tc.raw, spec)
		}
	}

	mx := &D.MX{Preference: 10, Mx: "mail.example.com."}
	if got := dnsRecordData(mx); got != "mail.example.com. (10)" {
		t.Fatalf("dnsRecordData(MX)=%q", got)
	}
	txt := &D.TXT{Txt: []string{"v=spf1", "-all"}}
	if got := dnsRecordData(txt); got != "v=spf1 -all" {
		t.Fatalf("dnsRecordData(TXT)=%q", got)
	}

	// Verify follow mode cleanly reports stopped when no BoxInstance is active.
	resJson := QueryDns(`{"domain":"example.com","type":"A","mode":"follow"}`)
	var res DnsQueryResult
	if err := json.Unmarshal([]byte(resJson), &res); err != nil {
		t.Fatal(err)
	}
	if res.Error != dnsQueryErrorStopped {
		t.Fatalf("follow mode error=%q, want %q", res.Error, dnsQueryErrorStopped)
	}
}

func TestNatTesterAgainstLoopbackMockStunServer(t *testing.T) {
	pc1, err := net.ListenPacket("udp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer pc1.Close()
	pc2, err := net.ListenPacket("udp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer pc2.Close()

	addr1 := pc1.LocalAddr().(*net.UDPAddr).AddrPort()
	addr2 := pc2.LocalAddr().(*net.UDPAddr).AddrPort()

	buildStunResp := func(txID [12]byte, client *net.UDPAddr) []byte {
		out := make([]byte, 20+12+12)
		out[0], out[1] = 0x01, 0x01
		binary.BigEndian.PutUint16(out[2:4], 24)
		copy(out[4:8], []byte{0x21, 0x12, 0xA4, 0x42})
		copy(out[8:20], txID[:])

		// Simulate public NAT IP 203.0.113.50 with client port
		binary.BigEndian.PutUint16(out[20:22], stunAttrXorMapped)
		binary.BigEndian.PutUint16(out[22:24], 8)
		out[25] = 0x01
		binary.BigEndian.PutUint16(out[26:28], uint16(client.Port)^0x2112)
		out[28] = 203 ^ 0x21
		out[29] = 0 ^ 0x12
		out[30] = 113 ^ 0xA4
		out[31] = 50 ^ 0x42

		// OTHER-ADDRESS -> addr2
		binary.BigEndian.PutUint16(out[32:34], stunAttrOther)
		binary.BigEndian.PutUint16(out[34:36], 8)
		out[37] = 0x01
		binary.BigEndian.PutUint16(out[38:40], addr2.Port())
		a4 := addr2.Addr().As4()
		copy(out[40:44], a4[:])
		return out
	}

	stop := make(chan struct{})
	defer close(stop)
	go func() {
		buf := make([]byte, 512)
		for {
			_ = pc1.SetReadDeadline(time.Now().Add(100 * time.Millisecond))
			n, from, err := pc1.ReadFrom(buf)
			if err != nil {
				select {
				case <-stop:
					return
				default:
					continue
				}
			}
			if n < 20 {
				continue
			}
			var txID [12]byte
			copy(txID[:], buf[8:20])
			var changeFlags byte
			if n >= 28 && binary.BigEndian.Uint16(buf[20:22]) == stunAttrChangeRequest {
				changeFlags = buf[27]
			}
			udpFrom := from.(*net.UDPAddr)
			resp := buildStunResp(txID, udpFrom)
			if changeFlags != 0 {
				// Reply from secondary port to emulate Full Cone
				_, _ = pc2.WriteTo(resp, udpFrom)
			} else {
				_, _ = pc1.WriteTo(resp, udpFrom)
			}
		}
	}()

	tester := newNatTester(NatTestParams{Server: addr1.String()}, true, nil)
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	tester.run(ctx)
	state := tester.snapshot()

	if state.Error != "" {
		t.Fatalf("unexpected natTester error: %s", state.Error)
	}
	if state.Phase != stunPhaseDone || !state.Supported {
		t.Fatalf("unexpected natTester phase=%s supported=%v", state.Phase, state.Supported)
	}
	if state.NatType != natTypeFullCone {
		t.Fatalf("got NatType=%s (mapping=%s filtering=%s), want %s", state.NatType, state.Mapping, state.Filtering, natTypeFullCone)
	}
	if !strings.HasPrefix(state.ExternalIP, "203.0.113.50") || state.Latency < 0 || state.PacketLoss != 0 {
		t.Fatalf("unexpected external/quality stats: %+v", state)
	}

	if len(stunFallbackServers) == 0 || stunFallbackServers[0] != "stun.voipgate.com:3478" {
		t.Fatalf("expected RFC 5780 default STUN server first, got %v", stunFallbackServers)
	}
}

func TestTracerouteContinuousParamNormalization(t *testing.T) {
	p := normalizeTracerouteParams(TracerouteParams{
		Target:     "1.1.1.1",
		MaxHops:    0,
		Count:      0,
		Interval:   100,
		Continuous: true,
	})
	if p.MaxHops != 30 || p.Interval != tracerouteMinInterval || !p.Continuous {
		t.Fatalf("unexpected continuous traceroute normalized params: %+v", p)
	}
}

func TestExchangeSystemDnsWithExplicitServersHTTPSType(t *testing.T) {
	pc, err := net.ListenPacket("udp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer pc.Close()

	done := make(chan struct{})
	defer close(done)
	go func() {
		buf := make([]byte, 2048)
		for {
			_ = pc.SetReadDeadline(time.Now().Add(100 * time.Millisecond))
			n, from, rErr := pc.ReadFrom(buf)
			if rErr != nil {
				select {
				case <-done:
					return
				default:
					continue
				}
			}
			var req D.Msg
			if uErr := req.Unpack(buf[:n]); uErr != nil {
				continue
			}
			resp := &D.Msg{}
			resp.SetReply(&req)
			resp.Rcode = D.RcodeSuccess
			if raw, pErr := resp.Pack(); pErr == nil {
				_, _ = pc.WriteTo(raw, from)
			}
		}
	}()

	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	reply, err := exchangeSystemDnsWithServers(ctx, "google.com", D.TypeHTTPS, []string{pc.LocalAddr().String()})
	if err != nil {
		t.Fatalf("exchangeSystemDnsWithServers failed: %v", err)
	}
	if reply == nil || reply.Rcode != D.RcodeSuccess {
		t.Fatalf("unexpected reply: %+v", reply)
	}
}
