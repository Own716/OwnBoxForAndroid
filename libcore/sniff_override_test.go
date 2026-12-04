package libcore

import (
	"context"
	"errors"
	"net"
	"net/netip"
	"testing"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/adapter/outbound"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
)

type chainCaptureOutbound struct {
	outbound.Adapter
	detour      adapter.Outbound
	detourDest  M.Socksaddr
	seenTCPDest M.Socksaddr
	seenUDPDest M.Socksaddr
}

func newChainCaptureOutbound(tag string, detour adapter.Outbound, detourDest M.Socksaddr) *chainCaptureOutbound {
	return &chainCaptureOutbound{
		Adapter:    outbound.NewAdapter("mock", tag, []string{N.NetworkTCP, N.NetworkUDP}, nil),
		detour:     detour,
		detourDest: detourDest,
	}
}

func (m *chainCaptureOutbound) DialContext(ctx context.Context, network string, destination M.Socksaddr) (net.Conn, error) {
	m.seenTCPDest = destination
	if m.detour != nil {
		return m.detour.DialContext(ctx, N.NetworkTCP, m.detourDest)
	}
	c1, c2 := net.Pipe()
	_ = c2.Close()
	return c1, nil
}

func (m *chainCaptureOutbound) ListenPacket(ctx context.Context, destination M.Socksaddr) (net.PacketConn, error) {
	m.seenUDPDest = destination
	if m.detour != nil {
		pConn, err := m.detour.ListenPacket(ctx, m.detourDest)
		if err != nil {
			return nil, err
		}
		return pConn, nil
	}
	return nil, errors.New("udp packet test stop")
}

func TestChainProxySniffOverridePreservesDetourHopDestination(t *testing.T) {
	landingServer := M.Socksaddr{Addr: netip.MustParseAddr("203.0.113.10"), Port: 1080}

	frontRaw := newChainCaptureOutbound("front", nil, M.Socksaddr{})
	frontWrapped := &sniffOverrideOutbound{Outbound: frontRaw}

	landingRaw := newChainCaptureOutbound("landing", frontWrapped, landingServer)
	landingWrapped := &sniffOverrideOutbound{Outbound: landingRaw}

	poisonedWebIP := M.Socksaddr{Addr: netip.MustParseAddr("104.244.42.193"), Port: 443}
	ctx := adapter.WithContext(context.Background(), &adapter.InboundContext{
		Protocol:    "tls",
		Domain:      "www.google.com",
		Destination: poisonedWebIP,
	})

	conn, err := landingWrapped.DialContext(ctx, N.NetworkTCP, poisonedWebIP)
	if err != nil {
		t.Fatalf("unexpected TCP chain dial error: %v", err)
	}
	_ = conn.Close()

	if landingRaw.seenTCPDest.Fqdn != "www.google.com" || landingRaw.seenTCPDest.Port != 443 {
		t.Fatalf("expected landing hop to receive rewritten domain www.google.com:443, got %+v", landingRaw.seenTCPDest)
	}
	if frontRaw.seenTCPDest != landingServer {
		t.Fatalf("expected front hop to preserve landing proxy server %+v, got %+v", landingServer, frontRaw.seenTCPDest)
	}

	// Verify QUIC UDP chain packet forwarding also keeps landingServer intact on front hop.
	quicCtx := adapter.WithContext(context.Background(), &adapter.InboundContext{
		Protocol:    "quic",
		Domain:      "www.youtube.com",
		Destination: poisonedWebIP,
	})
	_, err = landingWrapped.ListenPacket(quicCtx, poisonedWebIP)
	if err == nil {
		t.Fatalf("expected mock terminal UDP stop error")
	}
	if landingRaw.seenUDPDest.Fqdn != "www.youtube.com" || landingRaw.seenUDPDest.Port != 443 {
		t.Fatalf("expected landing UDP hop to receive rewritten domain www.youtube.com:443, got %+v", landingRaw.seenUDPDest)
	}
	if frontRaw.seenUDPDest != landingServer {
		t.Fatalf("expected front UDP hop to preserve landing proxy server %+v, got %+v", landingServer, frontRaw.seenUDPDest)
	}
}
