package libcore

import (
	"context"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/adapter/certificate"
	"github.com/sagernet/sing-box/adapter/endpoint"
	C "github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/adapter/inbound"
	"github.com/sagernet/sing-box/adapter/outbound"
	"github.com/sagernet/sing-box/adapter/service"
	"github.com/sagernet/sing-box/dns"
	"github.com/sagernet/sing-box/dns/transport"
	"github.com/sagernet/sing-box/dns/transport/fakeip"
	"github.com/sagernet/sing-box/dns/transport/hosts"
	"github.com/sagernet/sing-box/dns/transport/local"
	"github.com/sagernet/sing-box/dns/transport/quic"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing-box/protocol/anytls"
	"github.com/sagernet/sing-box/protocol/block"
	"github.com/sagernet/sing-box/protocol/direct"
	protocolDns "github.com/sagernet/sing-box/protocol/dns"
	"github.com/sagernet/sing-box/protocol/group"
	"github.com/sagernet/sing-box/protocol/http"
	"github.com/sagernet/sing-box/protocol/hysteria"
	"github.com/sagernet/sing-box/protocol/hysteria2"
	"github.com/sagernet/sing-box/protocol/masque"
	"github.com/sagernet/sing-box/protocol/mixed"
	"github.com/sagernet/sing-box/protocol/redirect"
	"github.com/sagernet/sing-box/protocol/shadowsocks"
	"github.com/sagernet/sing-box/protocol/shadowtls"
	"github.com/sagernet/sing-box/protocol/snell"
	"github.com/sagernet/sing-box/protocol/socks"
	"github.com/sagernet/sing-box/protocol/ssh"
	"github.com/sagernet/sing-box/protocol/tor"
	"github.com/sagernet/sing-box/protocol/trojan"
	"github.com/sagernet/sing-box/protocol/tuic"
	"github.com/sagernet/sing-box/protocol/tun"
	"github.com/sagernet/sing-box/protocol/vless"
	"github.com/sagernet/sing-box/protocol/vmess"
	"github.com/sagernet/sing-box/protocol/wireguard"

	"libcore/protocol/autoselect"
	customDirect "libcore/protocol/direct"
	"libcore/protocol/juicity"
	"libcore/protocol/loadbalance"
	"libcore/protocol/mieru"
	"libcore/protocol/shadowsocksr"
	customUrltest "libcore/protocol/urltest"
	customVless "libcore/protocol/vless"

	_ "github.com/sagernet/sing-box/experimental/clashapi"
	_ "github.com/sagernet/sing-box/transport/v2rayquic"

	E "github.com/sagernet/sing/common/exceptions"
)

func nekoboxAndroidInboundRegistry() *inbound.Registry {
	registry := inbound.NewRegistry()

	tun.RegisterInbound(registry)
	redirect.RegisterRedirect(registry)
	redirect.RegisterTProxy(registry)
	direct.RegisterInbound(registry)

	socks.RegisterInbound(registry)
	http.RegisterInbound(registry)
	mixed.RegisterInbound(registry)

	return registry
}

func nekoboxAndroidOutboundRegistry() *outbound.Registry {
	registry := outbound.NewRegistry()

	direct.RegisterOutbound(registry)
	// 覆盖 sing-box 的 direct outbound：在 ENABLE/PREFER 模式下遇无公网 IPv6 或假 IPv6 不可达时，
	// 自动以已嗅探域名透明回退至 IPv4，防止 TUN 假握手破坏 Happy Eyeballs 导致 ERR_CONNECTION_RESET。
	customDirect.RegisterOutbound(registry)

	block.RegisterOutbound(registry)
	protocolDns.RegisterOutbound(registry)

	group.RegisterSelector(registry)
	group.RegisterURLTest(registry)
	// 覆盖 sing-box 的 urltest outbound：防止单次连接失败误删优质节点测速记录，
	// 支持容差 tolerance >= 0，限制 InterfaceUpdated 强刷频率，不断开已建立的长连接
	customUrltest.RegisterURLTest(registry)
	loadbalance.RegisterLoadBalance(registry)
	autoselect.RegisterAutoSelect(registry)

	socks.RegisterOutbound(registry)
	http.RegisterOutbound(registry)
	shadowsocks.RegisterOutbound(registry)
	shadowsocksr.RegisterOutbound(registry)
	snell.RegisterOutbound(registry)
	vmess.RegisterOutbound(registry)
	trojan.RegisterOutbound(registry)
	tor.RegisterOutbound(registry)
	ssh.RegisterOutbound(registry)
	shadowtls.RegisterOutbound(registry)
	vless.RegisterOutbound(registry)
	// 覆盖 sing-box 的 vless outbound：支持 XHTTP (SplitHTTP) 客户端传输驱动
	customVless.RegisterOutbound(registry)
	anytls.RegisterOutbound(registry)

	hysteria.RegisterOutbound(registry)
	tuic.RegisterOutbound(registry)
	hysteria2.RegisterOutbound(registry)
	juicity.RegisterOutbound(registry)
	mieru.RegisterOutbound(registry)

	// 官方 sing-box 1.11 起废弃、1.13.0 移除 wireguard outbound（仅保留 endpoint，
	// 见下方 nekoboxAndroidEndpointRegistry）；镜像官方 include/registry.go 的 stub，
	// 让旧式 wireguard outbound 配置得到明确报错而非 "unknown outbound type"。
	outbound.Register[option.StubOptions](registry, C.TypeWireGuard, func(ctx context.Context, router adapter.Router, logger log.ContextLogger, tag string, options option.StubOptions) (adapter.Outbound, error) {
		return nil, E.New("WireGuard outbound is deprecated in sing-box 1.11.0 and removed in sing-box 1.13.0, use WireGuard endpoint instead")
	})

	return registry
}

func nekoboxAndroidEndpointRegistry() *endpoint.Registry {
	registry := endpoint.NewRegistry()

	wireguard.RegisterEndpoint(registry)
	endpoint.Register[option.MASQUEClientEndpointOptions](registry, C.TypeMASQUEClient, masque.NewClientEndpoint)

	return registry
}

func nekoboxAndroidDNSTransportRegistry(localTransport LocalDNSTransport) *dns.TransportRegistry {
	registry := dns.NewTransportRegistry()

	registerDirectGuardedTransport[option.RemoteDNSServerOptions](registry, C.DNSTypeTCP, transport.NewTCP)
	registerDirectGuardedTransport[option.RemoteDNSServerOptions](registry, C.DNSTypeUDP, transport.NewUDP)
	registerDirectGuardedTransport[option.RemoteTLSDNSServerOptions](registry, C.DNSTypeTLS, transport.NewTLS)
	registerDirectGuardedTransport[option.RemoteHTTPSDNSServerOptions](registry, C.DNSTypeHTTPS, transport.NewHTTPS)
	hosts.RegisterTransport(registry)
	// local.RegisterTransport(registry)
	fakeip.RegisterTransport(registry)

	registerDirectGuardedTransport[option.RemoteTLSDNSServerOptions](registry, C.DNSTypeQUIC, quic.NewQUIC)
	registerDirectGuardedTransport[option.RemoteHTTPSDNSServerOptions](registry, C.DNSTypeHTTP3, quic.NewHTTP3)

	if localTransport == nil {
		registerDirectGuardedTransport[option.LocalDNSServerOptions](registry, C.DNSTypeLocal, local.NewTransport)
	} else {
		registerDirectGuardedTransport[option.LocalDNSServerOptions](registry, C.DNSTypeLocal, func(ctx context.Context, logger log.ContextLogger, tag string, options option.LocalDNSServerOptions) (adapter.DNSTransport, error) {
			return newPlatformTransport(localTransport, tag, options), nil
		})
	}

	return registry
}

func nekoboxAndroidServiceRegistry() *service.Registry {
	registry := service.NewRegistry()

	return registry
}

func nekoboxAndroidCertificateProviderRegistry() *certificate.Registry {
	return certificate.NewRegistry()
}

