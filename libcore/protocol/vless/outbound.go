package vless

import (
	"context"
	"encoding/json"
	"net"
	"sync/atomic"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/adapter/outbound"
	"github.com/sagernet/sing-box/common/dialer"
	"github.com/sagernet/sing-box/common/mux"
	"github.com/sagernet/sing-box/common/tls"
	C "github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing-box/transport/v2ray"
	"github.com/sagernet/sing-vmess/packetaddr"
	"github.com/sagernet/sing-vmess/vless"
	"github.com/sagernet/sing/common"
	"github.com/sagernet/sing/common/bufio"
	E "github.com/sagernet/sing/common/exceptions"
	"github.com/sagernet/sing/common/logger"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
	aTLS "github.com/sagernet/sing/common/tls"

	"libcore/protocol/vless/xhttp"
)

type V2RayTransportOptions struct {
	Type string `json:"type"`
	option.V2RayTransportOptions
	XHTTPOptions xhttp.V2RayXHTTPOptions `json:"-"`
}

func (o *V2RayTransportOptions) UnmarshalJSON(bytes []byte) error {
	var raw struct {
		Type string `json:"type"`
	}
	if err := json.Unmarshal(bytes, &raw); err != nil {
		return err
	}
	o.Type = raw.Type
	if raw.Type == xhttp.V2RayTransportTypeXHTTP {
		return json.Unmarshal(bytes, &o.XHTTPOptions)
	}
	return json.Unmarshal(bytes, &o.V2RayTransportOptions)
}

func (o V2RayTransportOptions) MarshalJSON() ([]byte, error) {
	if o.Type == xhttp.V2RayTransportTypeXHTTP {
		data, err := json.Marshal(o.XHTTPOptions)
		if err != nil {
			return nil, err
		}
		var m map[string]any
		if err := json.Unmarshal(data, &m); err != nil {
			return nil, err
		}
		m["type"] = xhttp.V2RayTransportTypeXHTTP
		return json.Marshal(m)
	}
	return json.Marshal(o.V2RayTransportOptions)
}

type VLESSOutboundOptions struct {
	option.DialerOptions
	option.ServerOptions
	UUID           string                     `json:"uuid"`
	Flow           string                     `json:"flow,omitempty"`
	Network        option.NetworkList         `json:"network,omitempty"`
	TLS                          *option.OutboundTLSOptions       `json:"tls,omitempty"`
	Multiplex                    *option.OutboundMultiplexOptions `json:"multiplex,omitempty"`
	Transport                    *V2RayTransportOptions           `json:"transport,omitempty"`
	PacketEncoding               *string                          `json:"packet_encoding,omitempty"`
	RealitySupportX25519MLKEM768 *bool                            `json:"reality_support_x25519mlkem768,omitempty"`
}

func RegisterOutbound(registry *outbound.Registry) {
	outbound.Register[VLESSOutboundOptions](registry, C.TypeVLESS, NewOutbound)
}

var (
	_ adapter.IPOnlyOutbound          = (*Outbound)(nil)
	_ adapter.OutboundWithMultiplex   = (*Outbound)(nil)
	_ adapter.InterfaceUpdateListener = (*Outbound)(nil)
	_ adapter.IdleConnectionKeeper    = (*Outbound)(nil)
)

type Outbound struct {
	outbound.Adapter
	logger               logger.ContextLogger
	dialer               N.Dialer
	client               *vless.Client
	serverAddr           M.Socksaddr
	multiplexDialer      *mux.Client
	tlsConfig            tls.Config
	tlsDialer            tls.Dialer
	transport            adapter.V2RayClientTransport
	altTransport         adapter.V2RayClientTransport
	preferAltTransport   atomic.Bool
	altSwitchesToCompact bool
	packetAddr           bool
	xudp                 bool
}

func NewOutbound(ctx context.Context, router adapter.Router, logger log.ContextLogger, tag string, options VLESSOutboundOptions) (adapter.Outbound, error) {
	outboundDialer, err := dialer.New(ctx, options.DialerOptions, options.ServerIsDomain())
	if err != nil {
		return nil, err
	}
	outbound := &Outbound{
		Adapter:    outbound.NewAdapterWithDialerOptions(C.TypeVLESS, tag, options.Network.Build(), options.DialerOptions),
		logger:     logger,
		dialer:     outboundDialer,
		serverAddr: options.ServerOptions.Build(),
	}
	var primaryTransportTLS aTLS.Config
	var altTransportTLS aTLS.Config
	if options.TLS != nil {
		outbound.tlsConfig, err = tls.NewClientWithOptions(tls.ClientOptions{
			Context:       ctx,
			Logger:        logger,
			ServerAddress: options.Server,
			Options:       common.PtrValueOrDefault(options.TLS),
			KTLSCompatible: (options.Transport == nil || options.Transport.Type == "") &&
				!common.PtrValueOrDefault(options.Multiplex).Enabled &&
				options.Flow == "",
		})
		if err != nil {
			return nil, err
		}
		primaryTransportTLS = outbound.tlsConfig
		if options.TLS.Enabled && options.TLS.Reality != nil && options.TLS.Reality.Enabled {
			fp := ""
			if options.TLS.UTLS != nil {
				fp = options.TLS.UTLS.Fingerprint
			}
			pqHasMLKEM := fingerprintSupportsMLKEM(fp)
			compactTLSConfig, compactErr := newCompactRealityConfig(ctx, options.Server, common.PtrValueOrDefault(options.TLS))
			if compactErr != nil {
				logger.Warn("create compact REALITY fallback config: ", compactErr)
			}
			modernPQConfig, modernErr := newModernPQRealityConfig(ctx, options.Server, common.PtrValueOrDefault(options.TLS))
			if modernErr != nil {
				logger.Warn("create modern PQ REALITY fallback config: ", modernErr)
			}
			if compactTLSConfig != nil || modernPQConfig != nil {
				outbound.tlsDialer = newAdaptiveRealityDialer(
					outboundDialer,
					outbound.tlsConfig,
					compactTLSConfig,
					modernPQConfig,
					pqHasMLKEM,
					options.RealitySupportX25519MLKEM768,
					logger,
				)
				if options.RealitySupportX25519MLKEM768 != nil && !*options.RealitySupportX25519MLKEM768 && compactTLSConfig != nil {
					primaryTransportTLS = compactTLSConfig
					altTransportTLS = outbound.tlsConfig
					outbound.altSwitchesToCompact = false
				} else if options.RealitySupportX25519MLKEM768 == nil && !pqHasMLKEM && modernPQConfig != nil {
					altTransportTLS = modernPQConfig
					outbound.altSwitchesToCompact = false
				} else if compactTLSConfig != nil {
					altTransportTLS = compactTLSConfig
					outbound.altSwitchesToCompact = true
				}
			} else {
				outbound.tlsDialer = tls.NewDialer(outboundDialer, outbound.tlsConfig)
			}
		} else {
			outbound.tlsDialer = tls.NewDialer(outboundDialer, outbound.tlsConfig)
		}
	}
	if options.Transport != nil {
		createTransport := func(tlsCfg aTLS.Config) (adapter.V2RayClientTransport, error) {
			if options.Transport.Type == xhttp.V2RayTransportTypeXHTTP {
				t, tErr := xhttp.NewClient(ctx, outbound.dialer, outbound.serverAddr, options.Transport.XHTTPOptions, tlsCfg)
				if tErr != nil {
					return nil, E.Cause(tErr, "create client transport: xhttp")
				}
				return t, nil
			}
			t, tErr := v2ray.NewClientTransport(ctx, outbound.dialer, outbound.serverAddr, options.Transport.V2RayTransportOptions, tlsCfg)
			if tErr != nil {
				return nil, E.Cause(tErr, "create client transport: ", options.Transport.Type)
			}
			return t, nil
		}
		outbound.transport, err = createTransport(primaryTransportTLS)
		if err != nil {
			return nil, err
		}
		if altTransportTLS != nil {
			altT, altErr := createTransport(altTransportTLS)
			if altErr != nil {
				logger.Warn("create alternate REALITY transport: ", altErr)
			} else {
				outbound.altTransport = altT
			}
		}
	}
	if options.PacketEncoding == nil {
		outbound.xudp = true
	} else {
		switch *options.PacketEncoding {
		case "":
		case "packetaddr":
			outbound.packetAddr = true
		case "xudp":
			outbound.xudp = true
		default:
			return nil, E.New("unknown packet encoding: ", *options.PacketEncoding)
		}
	}
	outbound.client, err = vless.NewClient(options.UUID, options.Flow, logger)
	if err != nil {
		return nil, err
	}
	outbound.multiplexDialer, err = mux.NewClientWithOptions((*vlessDialer)(outbound), logger, common.PtrValueOrDefault(options.Multiplex))
	if err != nil {
		return nil, err
	}
	return outbound, nil
}

// PacketAddr needs a resolved IP even for a route-only DNS lookup. XUDP,
// multiplexed streams and TCP can keep forwarding the original domain.
func (h *Outbound) IPOnly(metadata *adapter.InboundContext) bool {
	return metadata.Network == N.NetworkUDP && h.multiplexDialer == nil && h.packetAddr
}

func (h *Outbound) DialContext(ctx context.Context, network string, destination M.Socksaddr) (net.Conn, error) {
	if h.multiplexDialer == nil {
		switch N.NetworkName(network) {
		case N.NetworkTCP:
			h.logger.InfoContext(ctx, "outbound connection to ", destination)
		case N.NetworkUDP:
			h.logger.InfoContext(ctx, "outbound packet connection to ", destination)
		}
		return (*vlessDialer)(h).DialContext(ctx, network, destination)
	} else {
		switch N.NetworkName(network) {
		case N.NetworkTCP:
			h.logger.InfoContext(ctx, "outbound multiplex connection to ", destination)
		case N.NetworkUDP:
			h.logger.InfoContext(ctx, "outbound multiplex packet connection to ", destination)
		}
		return h.multiplexDialer.DialContext(ctx, network, destination)
	}
}

func (h *Outbound) ListenPacket(ctx context.Context, destination M.Socksaddr) (net.PacketConn, error) {
	if h.multiplexDialer == nil {
		h.logger.InfoContext(ctx, "outbound packet connection to ", destination)
		return (*vlessDialer)(h).ListenPacket(ctx, destination)
	} else {
		h.logger.InfoContext(ctx, "outbound multiplex packet connection to ", destination)
		return h.multiplexDialer.ListenPacket(ctx, destination)
	}
}

func (h *Outbound) MultiplexEnabled() bool {
	if h.multiplexDialer != nil {
		return true
	}
	multiplexTransport, isMultiplexTransport := h.transport.(adapter.V2RayMultiplexClientTransport)
	return isMultiplexTransport && multiplexTransport.MultiplexEnabled()
}

func (h *Outbound) InterfaceUpdated(ctx context.Context) {
	if h.transport != nil {
		if resetter, ok := h.transport.(interface{ Reset() }); ok {
			resetter.Reset()
		} else {
			h.transport.Close()
		}
	}
	if h.altTransport != nil {
		if resetter, ok := h.altTransport.(interface{ Reset() }); ok {
			resetter.Reset()
		} else {
			h.altTransport.Close()
		}
	}
	if h.multiplexDialer != nil {
		h.multiplexDialer.Reset()
	}
}

func (h *Outbound) SetKeepIdleConnections(keep bool) {
	if transportKeeper, ok := h.transport.(adapter.IdleConnectionKeeper); ok {
		transportKeeper.SetKeepIdleConnections(keep)
	}
	if altKeeper, ok := h.altTransport.(adapter.IdleConnectionKeeper); ok {
		altKeeper.SetKeepIdleConnections(keep)
	}
	if h.multiplexDialer != nil {
		h.multiplexDialer.SetKeepIdleConnections(keep)
	}
}

func (h *Outbound) CloseIdleConnections() {
	if transportKeeper, ok := h.transport.(adapter.IdleConnectionKeeper); ok {
		transportKeeper.CloseIdleConnections()
	}
	if altKeeper, ok := h.altTransport.(adapter.IdleConnectionKeeper); ok {
		altKeeper.CloseIdleConnections()
	}
	if h.multiplexDialer != nil {
		h.multiplexDialer.CloseIdleConnections()
	}
}

func (h *Outbound) Start(stage adapter.StartStage, scope *adapter.Scope) error {
	if stage != adapter.StartStateInitialize {
		return nil
	}
	if h.transport != nil {
		scope.Add(h.transport.Close)
	}
	if h.altTransport != nil {
		scope.Add(h.altTransport.Close)
	}
	if h.multiplexDialer != nil {
		scope.Add(h.multiplexDialer.Close)
	}
	return nil
}

type vlessDialer Outbound

func (h *vlessDialer) dialTransport(ctx context.Context) (net.Conn, error) {
	if h.altTransport == nil {
		return h.transport.DialContext(ctx)
	}
	useAlt := h.preferAltTransport.Load()
	primary := h.transport
	secondary := h.altTransport
	if useAlt {
		primary = h.altTransport
		secondary = h.transport
	}
	hsCtx, cancel := realityAttemptContext(ctx, true)
	conn, err := primary.DialContext(hsCtx)
	cancel()
	if err == nil {
		return conn, nil
	}
	if ctx.Err() != nil || !shouldFallbackRealityError(err) {
		return nil, err
	}
	conn2, err2 := secondary.DialContext(ctx)
	if err2 == nil {
		h.preferAltTransport.Store(!useAlt)
		return conn2, nil
	}
	return nil, err
}

func (h *vlessDialer) DialContext(ctx context.Context, network string, destination M.Socksaddr) (net.Conn, error) {
	ctx, metadata := adapter.ExtendContext(ctx)
	metadata.Outbound = h.Tag()
	metadata.Destination = destination
	var conn net.Conn
	var err error
	if h.transport != nil {
		conn, err = h.dialTransport(ctx)
	} else if h.tlsDialer != nil {
		conn, err = h.tlsDialer.DialTLSContext(ctx, h.serverAddr)
	} else {
		conn, err = h.dialer.DialContext(ctx, N.NetworkTCP, h.serverAddr)
	}
	if err != nil {
		return nil, err
	}
	switch N.NetworkName(network) {
	case N.NetworkTCP:
		h.logger.InfoContext(ctx, "outbound connection to ", destination)
		return h.client.DialEarlyConn(conn, destination)
	case N.NetworkUDP:
		h.logger.InfoContext(ctx, "outbound packet connection to ", destination)
		if h.xudp {
			return h.client.DialEarlyXUDPPacketConn(conn, destination)
		} else if h.packetAddr {
			if destination.IsDomain() {
				return nil, E.New("packetaddr: domain destination is not supported")
			}
			packetConn, err := h.client.DialEarlyPacketConn(conn, M.Socksaddr{Fqdn: packetaddr.SeqPacketMagicAddress})
			if err != nil {
				return nil, err
			}
			return bufio.NewBindPacketConn(packetaddr.NewConn(packetConn, destination), destination), nil
		} else {
			return h.client.DialEarlyPacketConn(conn, destination)
		}
	default:
		return nil, E.Extend(N.ErrUnknownNetwork, network)
	}
}

func (h *vlessDialer) ListenPacket(ctx context.Context, destination M.Socksaddr) (net.PacketConn, error) {
	h.logger.InfoContext(ctx, "outbound packet connection to ", destination)
	ctx, metadata := adapter.ExtendContext(ctx)
	metadata.Outbound = h.Tag()
	metadata.Destination = destination
	var conn net.Conn
	var err error
	if h.transport != nil {
		conn, err = h.dialTransport(ctx)
	} else if h.tlsDialer != nil {
		conn, err = h.tlsDialer.DialTLSContext(ctx, h.serverAddr)
	} else {
		conn, err = h.dialer.DialContext(ctx, N.NetworkTCP, h.serverAddr)
	}
	if err != nil {
		common.Close(conn)
		return nil, err
	}
	if h.xudp {
		return h.client.DialEarlyXUDPPacketConn(conn, destination)
	} else if h.packetAddr {
		if destination.IsDomain() {
			return nil, E.New("packetaddr: domain destination is not supported")
		}
		conn, err := h.client.DialEarlyPacketConn(conn, M.Socksaddr{Fqdn: packetaddr.SeqPacketMagicAddress})
		if err != nil {
			return nil, err
		}
		return packetaddr.NewConn(conn, destination), nil
	} else {
		return h.client.DialEarlyPacketConn(conn, destination)
	}
}
