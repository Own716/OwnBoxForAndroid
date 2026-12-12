package amneziawg

import (
	"bufio"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/amnezia-vpn/amneziawg-go/v3/device"
	"github.com/amnezia-vpn/amneziawg-go/v3/tun/netstack"
	"github.com/sagernet/sing/common/auth"
	"github.com/sagernet/sing/common/buf"
	SB "github.com/sagernet/sing/common/bufio"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
	"github.com/sagernet/sing/common/uot"
	"github.com/sagernet/sing/protocol/socks"
)

const User = "ownbox"

type Bridge struct {
	ctx       context.Context
	cancel    context.CancelFunc
	listener  net.Listener
	config    config
	auth      *auth.Authenticator
	tunnel    func() (*netstack.Net, error)
	streams   sync.WaitGroup
	closeOnce sync.Once
	active    *device.Device
}

func Start(raw string, port int, password string, prepare bool) (*Bridge, error) {
	var options config
	if err := json.Unmarshal([]byte(raw), &options); err != nil {
		return nil, errors.New("AmneziaWG: invalid profile data")
	}
	if password == "" {
		return nil, errors.New("AmneziaWG: missing loopback authentication")
	}
	listener, err := net.Listen("tcp4", net.JoinHostPort("127.0.0.1", strconv.Itoa(port)))
	if err != nil {
		return nil, fmt.Errorf("AmneziaWG: %w", err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	bridge := &Bridge{
		ctx: ctx, cancel: cancel, config: options, listener: listener,
		auth: auth.NewAuthenticator([]auth.User{{Username: User, Password: password}}),
	}
	bridge.tunnel = sync.OnceValues(func() (*netstack.Net, error) {
		tunnel, stack, err := options.start()
		if err == nil {
			bridge.active = tunnel
		}
		return stack, err
	})
	if prepare {
		if _, err = bridge.tunnel(); err != nil {
			bridge.Close()
			return nil, err
		}
	}
	bridge.streams.Go(bridge.serve)
	return bridge, nil
}

func (b *Bridge) serve() {
	for {
		stream, err := b.listener.Accept()
		if err != nil {
			return
		}
		b.streams.Go(func() {
			defer stream.Close()
			stop := context.AfterFunc(b.ctx, func() { stream.Close() })
			defer stop()
			_ = stream.SetDeadline(time.Now().Add(15 * time.Second))
			_ = socks.HandleConnectionEx(b.ctx, stream, bufio.NewReader(stream), b.auth,
				b, nil, 30*time.Second, M.SocksaddrFromNet(stream.RemoteAddr()), nil)
		})
	}
}

func (b *Bridge) Close() error {
	b.closeOnce.Do(func() {
		b.cancel()
		_ = b.listener.Close()
		b.streams.Wait()
		if b.active != nil {
			b.active.Close()
		}
	})
	return nil
}

// AwaitHandshake confirms the peer before OwnBox reports a successful connection.
func (b *Bridge) AwaitHandshake(timeout time.Duration) error {
	_, err := b.tunnel()
	if err != nil {
		return err
	}
	key, err := decodeKey(b.config.PublicKey)
	if err != nil {
		return err
	}
	peer := b.active.LookupPeer(device.NoisePublicKey(key))
	if peer == nil {
		return errors.New("AmneziaWG: missing peer")
	}
	peer.SendKeepalive()
	ctx, cancel := context.WithTimeout(b.ctx, timeout)
	defer cancel()
	ticker := time.NewTicker(100 * time.Millisecond)
	defer ticker.Stop()
	const field = "last_handshake_time_sec="
	for {
		state, err := b.active.IpcGet()
		if err != nil {
			return err
		}
		for _, line := range strings.Split(state, "\n") {
			if value, found := strings.CutPrefix(line, field); found && value != "0" {
				return nil
			}
		}
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-ticker.C:
		}
	}
}

func (b *Bridge) NewConnectionEx(ctx context.Context, stream net.Conn, _, destination M.Socksaddr, _ N.CloseHandlerFunc) {
	stack, err := b.tunnel()
	if err != nil {
		_ = N.ReportHandshakeFailure(stream, err)
		return
	}
	if destination.Fqdn == uot.MagicAddress {
		if N.ReportHandshakeSuccess(stream) != nil {
			return
		}
		request, err := uot.ReadRequest(stream)
		if err != nil {
			return
		}
		_ = stream.SetDeadline(time.Time{})
		b.relayPackets(ctx, uot.NewConn(stream, *request), request.Destination)
		return
	}
	_ = stream.SetDeadline(time.Time{})
	dialCtx, cancel := context.WithTimeout(ctx, 15*time.Second)
	defer cancel()
	upstream, err := stack.DialContext(dialCtx, "tcp", destination.String())
	if err != nil {
		_ = N.ReportHandshakeFailure(stream, err)
		return
	}
	defer upstream.Close()
	if N.ReportConnHandshakeSuccess(stream, upstream) == nil {
		_ = SB.CopyConn(ctx, stream, upstream)
	}
}

func (b *Bridge) NewPacketConnectionEx(ctx context.Context, stream N.PacketConn, _, destination M.Socksaddr, _ N.CloseHandlerFunc) {
	b.relayPackets(ctx, stream, destination)
}

func (b *Bridge) relayPackets(ctx context.Context, stream N.PacketConn, destination M.Socksaddr) {
	defer stream.Close()
	stack, err := b.tunnel()
	if err != nil {
		return
	}
	addresses, err := b.config.addresses()
	if err != nil {
		return
	}
	resolveCtx, cancel := context.WithTimeout(ctx, 10*time.Second)
	destinationIP, err := resolveAddress(resolveCtx, stack, destination, netip.Addr{})
	cancel()
	if err != nil && destination.IsValid() {
		return
	}
	for _, local := range addresses {
		if destinationIP.IsValid() && local.Is4() != destinationIP.Is4() {
			continue
		}
		upstream, err := stack.ListenUDPAddrPort(netip.AddrPortFrom(local, 0))
		if err != nil {
			continue
		}
		defer upstream.Close()
		connection := &tunnelPacketConn{
			NetPacketConn: SB.NewPacketConn(upstream),
			ctx:           ctx, stack: stack, local: local,
		}
		_ = SB.CopyPacketConn(ctx, stream, connection)
		return
	}
}

type tunnelPacketConn struct {
	N.NetPacketConn
	ctx   context.Context
	stack *netstack.Net
	local netip.Addr
}

func (p *tunnelPacketConn) WritePacket(packet *buf.Buffer, destination M.Socksaddr) error {
	if destination.IsDomain() {
		ctx, cancel := context.WithTimeout(p.ctx, 10*time.Second)
		address, err := resolveAddress(ctx, p.stack, destination, p.local)
		cancel()
		if err != nil {
			packet.Release()
			return err
		}
		destination = M.SocksaddrFrom(address, destination.Port)
	}
	return p.NetPacketConn.WritePacket(packet, destination)
}

func resolveAddress(ctx context.Context, stack *netstack.Net, destination M.Socksaddr, local netip.Addr) (netip.Addr, error) {
	if !destination.IsDomain() {
		return destination.Addr.Unmap(), nil
	}
	addresses, err := stack.LookupContextHost(ctx, destination.Fqdn)
	if err != nil {
		return netip.Addr{}, err
	}
	for _, value := range addresses {
		address, err := netip.ParseAddr(value)
		if err == nil && (!local.IsValid() || local.Is4() == address.Is4()) {
			return address, nil
		}
	}
	return netip.Addr{}, errors.New("AmneziaWG: no matching destination address")
}
