package shadowsocksr

import (
	"bytes"
	"context"
	"net"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/adapter/outbound"
	"github.com/sagernet/sing-box/common/dialer"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing/common/bufio"
	E "github.com/sagernet/sing/common/exceptions"
	"github.com/sagernet/sing/common/logger"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"

	"libcore/protocol/shadowsocksr/core"
	"libcore/protocol/shadowsocksr/obfs"
	"libcore/protocol/shadowsocksr/pool"
	"libcore/protocol/shadowsocksr/protocol"
	"libcore/protocol/shadowsocksr/shadowstream"
)

const TypeShadowsocksR = "shadowsocksr"

type ShadowsocksROutboundOptions struct {
	option.DialerOptions
	option.ServerOptions
	Method        string             `json:"method,omitempty"`
	Password      string             `json:"password,omitempty"`
	Obfs          string             `json:"obfs,omitempty"`
	ObfsParam     string             `json:"obfs_param,omitempty"`
	Protocol      string             `json:"protocol,omitempty"`
	ProtocolParam string             `json:"protocol_param,omitempty"`
	Network       option.NetworkList `json:"network,omitempty"`
}

func RegisterOutbound(registry *outbound.Registry) {
	outbound.Register[ShadowsocksROutboundOptions](registry, TypeShadowsocksR, NewOutbound)
}

var _ adapter.Outbound = (*Outbound)(nil)

type Outbound struct {
	outbound.Adapter
	logger     logger.ContextLogger
	dialer     N.Dialer
	serverAddr M.Socksaddr
	cipher     core.Cipher
	obfs       obfs.Obfs
	protocol   protocol.Protocol
}

func NewOutbound(ctx context.Context, router adapter.Router, logger log.ContextLogger, tag string, options ShadowsocksROutboundOptions) (adapter.Outbound, error) {
	outboundDialer, err := dialer.NewWithOptions(dialer.Options{
		Context:        ctx,
		Options:        options.DialerOptions,
		RemoteIsDomain: options.ServerIsDomain(),
	})
	if err != nil {
		return nil, err
	}

	cipherName := options.Method
	if cipherName == "" || cipherName == "none" {
		cipherName = "dummy"
	}
	cipher, err := core.PickCipher(cipherName, nil, options.Password)
	if err != nil {
		return nil, err
	}

	var (
		ivSize int
		key    []byte
	)
	if cipherName == "dummy" {
		ivSize = 0
		key = core.Kdf(options.Password, 16)
	} else {
		streamCipher, ok := cipher.(*core.StreamCipher)
		if !ok {
			return nil, E.New(cipherName, " is not none or a supported stream cipher in ssr")
		}
		ivSize = streamCipher.IVSize()
		key = streamCipher.Key
	}

	ssrObfs, obfsOverhead, err := obfs.PickObfs(options.Obfs, &obfs.Base{
		Host:   options.Server,
		Port:   int(options.ServerPort),
		Key:    key,
		IVSize: ivSize,
		Param:  options.ObfsParam,
	})
	if err != nil {
		return nil, E.Cause(err, "initialize obfs")
	}

	ssrProtocol, err := protocol.PickProtocol(options.Protocol, &protocol.Base{
		Key:      key,
		Overhead: obfsOverhead,
		Param:    options.ProtocolParam,
	})
	if err != nil {
		return nil, E.Cause(err, "initialize protocol")
	}

	return &Outbound{
		Adapter:    outbound.NewAdapterWithDialerOptions(TypeShadowsocksR, tag, options.Network.Build(), options.DialerOptions),
		logger:     logger,
		dialer:     outboundDialer,
		serverAddr: options.ServerOptions.Build(),
		cipher:     cipher,
		obfs:       ssrObfs,
		protocol:   ssrProtocol,
	}, nil
}

func (h *Outbound) DialContext(ctx context.Context, network string, destination M.Socksaddr) (net.Conn, error) {
	ctx, metadata := adapter.ExtendContext(ctx)
	metadata.Outbound = h.Tag()
	metadata.Destination = destination
	switch N.NetworkName(network) {
	case N.NetworkTCP:
		h.logger.InfoContext(ctx, "outbound connection to ", destination)
		conn, err := h.dialer.DialContext(ctx, N.NetworkTCP, h.serverAddr)
		if err != nil {
			return nil, err
		}
		conn = h.cipher.StreamConn(h.obfs.StreamConn(conn))
		var writeIV []byte
		if sc, ok := conn.(*shadowstream.Conn); ok {
			writeIV, err = sc.ObtainWriteIV()
			if err != nil {
				conn.Close()
				return nil, err
			}
		}
		conn = h.protocol.StreamConn(conn, writeIV)
		if err = M.SocksaddrSerializer.WriteAddrPort(conn, destination); err != nil {
			conn.Close()
			return nil, E.Cause(err, "write request")
		}
		return conn, nil
	case N.NetworkUDP:
		conn, err := h.ListenPacket(ctx, destination)
		if err != nil {
			return nil, err
		}
		return bufio.NewBindPacketConn(conn, destination), nil
	default:
		return nil, E.Extend(N.ErrUnknownNetwork, network)
	}
}

func (h *Outbound) ListenPacket(ctx context.Context, destination M.Socksaddr) (net.PacketConn, error) {
	ctx, metadata := adapter.ExtendContext(ctx)
	metadata.Outbound = h.Tag()
	metadata.Destination = destination
	h.logger.InfoContext(ctx, "outbound packet connection to ", destination)
	outConn, err := h.dialer.DialContext(ctx, N.NetworkUDP, h.serverAddr)
	if err != nil {
		return nil, err
	}
	packetConn := h.cipher.PacketConn(bufio.NewUnbindPacketConn(outConn))
	packetConn = h.protocol.PacketConn(packetConn)
	return &ssrPacketConn{
		PacketConn: packetConn,
		rAddr:      outConn.RemoteAddr(),
	}, nil
}

type ssrPacketConn struct {
	net.PacketConn
	rAddr net.Addr
}

func (spc *ssrPacketConn) WriteTo(b []byte, addr net.Addr) (int, error) {
	destination := M.SocksaddrFromNet(addr)
	buf := pool.GetBuffer()
	defer pool.PutBuffer(buf)
	if err := M.SocksaddrSerializer.WriteAddrPort(buf, destination); err != nil {
		return 0, err
	}
	buf.Write(b)
	if _, err := spc.PacketConn.WriteTo(buf.Bytes(), spc.rAddr); err != nil {
		return 0, err
	}
	return len(b), nil
}

func (spc *ssrPacketConn) ReadFrom(b []byte) (int, net.Addr, error) {
	n, _, err := spc.PacketConn.ReadFrom(b)
	if err != nil {
		return 0, nil, err
	}
	r := bytes.NewReader(b[:n])
	src, err := M.SocksaddrSerializer.ReadAddrPort(r)
	if err != nil {
		return 0, nil, err
	}
	payloadLen := r.Len()
	headerLen := n - payloadLen
	copy(b, b[headerLen:n])
	if udpAddr := src.UDPAddr(); udpAddr != nil {
		return payloadLen, udpAddr, nil
	}
	return payloadLen, src, nil
}
