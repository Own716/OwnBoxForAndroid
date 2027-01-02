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
	ctx            context.Context
	cancel         context.CancelFunc
	listener       net.Listener
	config         config
	auth           *auth.Authenticator
	tunnel         func() (*netstack.Net, error)
	deviceMu       sync.Mutex
	streams        sync.WaitGroup
	closeOnce      sync.Once
	beginHandshake sync.Once
	active         *device.Device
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
		bridge.deviceMu.Lock()
		defer bridge.deviceMu.Unlock()
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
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
		// Synchronize with lazy initialization before releasing the UDP bind.
		b.deviceMu.Lock()
		active := b.active
		b.deviceMu.Unlock()
		if active == nil {
			b.streams.Wait()
			return
		}
		// DNS writes may outlive cancellation. Down stops the peers and releases
		// their sockets now. Keep the TUN reader alive until the last writer exits
		// so WriteNotify cannot send on a closed channel during a reload.
		_ = active.Down()
		go func() {
			b.streams.Wait()
			active.Close()
		}()
	})
	return nil
}

// PollHandshake starts a single keepalive and lets the AWG engine handle its
// own retransmit timers. Only fixed status codes cross the Android boundary.
func (b *Bridge) PollHandshake() string {
	if b.ctx.Err() != nil {
		return "closed"
	}
	if _, err := b.tunnel(); err != nil {
		return "init_failed"
	}
	key, err := decodeKey(b.config.PublicKey)
	if err != nil {
		return "invalid_peer"
	}
	peer := b.active.LookupPeer(device.NoisePublicKey(key))
	if peer == nil {
		return "missing_peer"
	}
	b.beginHandshake.Do(peer.SendKeepalive)
	state, err := b.active.IpcGet()
	if err != nil {
		return "read_failed"
	}
	// IpcGet also contains private keys. Never log or return its raw output.
	return handshakeStatus(state)
}

func handshakeStatus(state string) string {
	sent, received := false, false
	for line := range strings.SplitSeq(state, "\n") {
		field, value, _ := strings.Cut(line, "=")
		switch field {
		case "last_handshake_time_sec", "tx_bytes", "rx_bytes":
			n, err := strconv.ParseUint(value, 10, 64)
			if err != nil || n == 0 {
				continue
			}
			switch field {
			case "last_handshake_time_sec":
				return "confirmed"
			case "tx_bytes":
				sent = true
			case "rx_bytes":
				received = true
			}
		}
	}
	if received {
		return "pending_rx"
	}
	if sent {
		return "pending_tx"
	}
	return "pending"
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
	defer context.AfterFunc(ctx, func() { upstream.Close() })()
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
		defer context.AfterFunc(ctx, func() { upstream.Close() })()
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
