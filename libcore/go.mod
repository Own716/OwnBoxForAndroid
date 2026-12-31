module libcore

go 1.26.11

require (
	filippo.io/age v1.3.1
	// 与 Throne 2e7182b9ea99947a409fee30f74df83752ab763c 的测速基线一致。
	github.com/Mahdi-zarei/speedtest-go v1.7.13-0.20260107171856-79c565dfd83a
	github.com/amnezia-vpn/amneziawg-go/v3 v3.1.20261116
	github.com/enfein/mieru/v3 v3.40.0
	// 与 sing-box 1.14 兼容版本
	github.com/exclavenetwork/sing-juicity v0.3.0
	github.com/gofrs/uuid/v5 v5.5.1
	github.com/metacubex/utls v1.9.0-alpha.1
	github.com/miekg/dns v1.1.72
	github.com/oschwald/maxminddb-golang v1.13.1
	github.com/sagernet/quic-go v0.66.0-sing-box-mod.1.0.20261130042949-65dfae751cb1
	github.com/sagernet/sing v0.9.7-0.20261221092956-36ef201ba833
	// 版本唯一来源是 ../nb4a.properties 的 SINGBOX_VERSION；此处仅为 Go
	// module graph 所需占位值，实际源码始终由下方 replace 指向 CI 检出的官方 tag。
	github.com/sagernet/sing-box v0.0.0
	github.com/sagernet/sing-quic v0.7.2-0.20261223024356-8f876198ea59
	github.com/sagernet/sing-tun v0.9.7-0.20261222125858-302c4921e72c
	github.com/sagernet/sing-vmess v0.2.9-0.20261223024356-cfd88b812f47
	github.com/ulikunitz/xz v0.5.15
	golang.org/x/crypto v0.60.0
	golang.org/x/mobile v0.0.0-20240520174638-fa72addaaa1b
	golang.org/x/net v0.64.0
	golang.org/x/sys v0.50.0
)

require (
	github.com/sagernet/bbolt v0.0.0-20261124060517-2ab7bd6d2bff
	google.golang.org/protobuf v1.36.12
)

require (
	filippo.io/hpke v0.4.0 // indirect
	github.com/ajg/form v1.5.1 // indirect
	github.com/andybalholm/brotli v1.2.7 // indirect
	github.com/caddyserver/certmagic v0.25.3-0.20260421143802-60d9d8b415d6 // indirect
	github.com/caddyserver/zerossl v0.1.5 // indirect
	github.com/cilium/ebpf v0.22.0 // indirect
	github.com/cretz/bine v0.2.0 // indirect
	github.com/database64128/netx-go v0.1.1 // indirect
	github.com/database64128/tfo-go/v2 v2.4.2 // indirect
	github.com/florianl/go-nfqueue/v2 v2.1.0 // indirect
	github.com/fsnotify/fsnotify v1.10.1 // indirect
	github.com/gaissmai/bart v0.29.0 // indirect
	github.com/go-chi/chi/v5 v5.5.0 // indirect
	github.com/go-chi/render v1.0.3 // indirect
	github.com/go-ole/go-ole v1.3.0 // indirect
	github.com/gobwas/httphead v0.1.0 // indirect
	github.com/gobwas/pool v0.2.1 // indirect
	github.com/godbus/dbus/v5 v5.2.2 // indirect
	github.com/google/btree v1.1.3 // indirect
	github.com/google/go-cmp v0.7.0 // indirect
	github.com/google/gopacket v1.1.19 // indirect
	github.com/hashicorp/yamux v0.1.2 // indirect
	github.com/huin/goupnp v1.3.0 // indirect
	github.com/jackpal/go-nat-pmp v1.0.2 // indirect
	github.com/jsimonetti/rtnetlink v1.4.2 // indirect
	github.com/klauspost/compress v1.20.2 // indirect
	github.com/klauspost/cpuid/v2 v2.3.0 // indirect
	github.com/koron/go-ssdp v0.0.4 // indirect
	github.com/libdns/acmedns v0.5.0 // indirect
	github.com/libdns/alidns v1.0.6 // indirect
	github.com/libdns/cloudflare v0.2.2 // indirect
	github.com/libdns/libdns v1.1.1 // indirect
	github.com/libp2p/go-nat v1.0.1-0.20250821073202-01afc089f138 // indirect
	github.com/libp2p/go-netroute v0.2.1 // indirect
	github.com/logrusorgru/aurora v2.0.3+incompatible // indirect
	github.com/mdlayher/netlink v1.11.2 // indirect
	github.com/mdlayher/socket v0.7.0 // indirect
	github.com/mholt/acmez/v3 v3.1.6 // indirect
	github.com/quic-go/qpack v0.6.0 // indirect
	github.com/sagernet/cors v1.2.1 // indirect
	github.com/sagernet/fswatch v0.1.3-0.20261206004412-0f3da2cc8c36 // indirect
	github.com/sagernet/gvisor v0.0.0-20260727.0-sing-box-mod.1 // indirect
	github.com/sagernet/netlink v0.0.0-20261125120807-b006b90aa077 // indirect
	github.com/sagernet/nftables v0.3.0-mod.4.0.20261114074246-0b310c3e010b // indirect
	github.com/sagernet/sing-anytls v0.0.0-20261130041010-3d7db6ab4eb1 // indirect
	github.com/sagernet/sing-mux v0.3.10-0.20261223024355-29cb9368ad34 // indirect
	github.com/sagernet/sing-shadowsocks v0.2.9-0.20261222105445-c2a6315dad87 // indirect
	github.com/sagernet/sing-shadowsocks2 v0.2.2-0.20261222105445-5a07ac6276e6 // indirect
	github.com/sagernet/sing-shadowtls v0.2.2-0.20261130041900-48a23e99c5db // indirect
	github.com/sagernet/sing-snell v0.0.0-20261222102955-6be4ed9421fb // indirect
	github.com/sagernet/sing-tailscale v0.0.0-20261224083223-aa4777dd2074 // indirect
	github.com/sagernet/sing-usbip v0.0.0-20261221003954-546702904739 // indirect
	github.com/sagernet/sing-wireguard v0.0.0-20261222081551-31c33b456d95 // indirect
	github.com/sagernet/smux v1.5.50-sing-box-mod.1 // indirect
	github.com/sagernet/ws v0.0.0-20231204124109-acfe8907c854 // indirect
	github.com/vishvananda/netns v0.0.5 // indirect
	github.com/zeebo/blake3 v0.2.4 // indirect
	go.uber.org/multierr v1.11.0 // indirect
	go.uber.org/zap v1.27.1 // indirect
	go.uber.org/zap/exp v0.3.0 // indirect
	go4.org/netipx v0.0.0-20260823151212-3075585bcbeb // indirect
	golang.org/x/exp v0.0.0-20261124000051-d6646c509b6d // indirect
	golang.org/x/mod v0.43.0 // indirect
	golang.org/x/sync v0.25.0 // indirect
	golang.org/x/text v0.44.0 // indirect
	golang.org/x/time v0.16.0 // indirect
	golang.org/x/tools v0.53.0 // indirect
	golang.zx2c4.com/wintun v0.0.0-20230126152724-0fa3db229ce2 // indirect
	golang.zx2c4.com/wireguard/windows v1.0.1 // indirect
	google.golang.org/genproto/googleapis/rpc v0.0.0-20260817212433-ac3dfec99bb1 // indirect
	google.golang.org/grpc v1.85.0 // indirect
	gvisor.dev/gvisor v0.0.0-20231202080848-1f7806d17489 // indirect
	lukechampine.com/blake3 v1.3.0 // indirect
)

// 官方内核：构建时由 buildScript/lib/core/get_source.sh 按 nb4a.properties 的
// SINGBOX_VERSION 克隆并校验 SagerNet/sing-box 到仓库同级目录（../../sing-box）。
replace github.com/sagernet/sing-box => ../../sing-box

// sing-juicity v0.3.0 尚未适配 sing-box v1.15.0-alpha.16 的 sing-quic Dial/Listen 新签名
replace github.com/exclavenetwork/sing-juicity => ./third_party/sing-juicity
