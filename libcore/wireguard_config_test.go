package libcore

import (
	"context"
	"strings"
	"testing"

	"libcore/protocol/urltest"

	box "github.com/sagernet/sing-box"
	"github.com/sagernet/sing-box/experimental/deprecated"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing/service"
)

const wireGuardEndpointConfig = `{
  "log": { "disabled": true },
  "endpoints": [
    {
      "type": "wireguard",
      "tag": "wireguard-main",
      "address": ["10.0.0.2/32", "fd00::2/128"],
      "private_key": "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
      "peers": [
        {
          "address": "198.51.100.10",
          "port": 51820,
          "public_key": "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB="
        }
      ]
    }
  ],
  "outbounds": [
    { "type": "direct", "tag": "direct" }
  ],
  "route": { "final": "wireguard-main" }
}`

const wireGuardSelectorConfig = `{
  "log": { "disabled": true },
  "endpoints": [
    {
      "type": "wireguard",
      "tag": "wireguard-main",
      "address": ["10.0.0.2/32", "fd00::2/128"],
      "private_key": "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
      "peers": [
        {
          "address": "198.51.100.10",
          "port": 51820,
          "public_key": "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB="
        }
      ]
    }
  ],
  "outbounds": [
    {
      "type": "selector",
      "tag": "proxy",
      "default": "wireguard-main",
      "outbounds": ["wireguard-main", "next-hop"]
    },
    { "type": "socks", "tag": "next-hop", "server": "192.0.2.20", "server_port": 1080 },
    { "type": "direct", "tag": "direct" }
  ],
  "route": { "final": "proxy" }
}`

const wireGuardApplicationFacingChainConfig = `{
  "log": { "disabled": true },
  "endpoints": [
    {
      "type": "wireguard",
      "tag": "wireguard-main",
      "detour": "next-hop",
      "address": ["10.0.0.2/32", "fd00::2/128"],
      "private_key": "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
      "peers": [
        {
          "address": "198.51.100.10",
          "port": 51820,
          "public_key": "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB="
        }
      ]
    }
  ],
  "outbounds": [
    { "type": "socks", "tag": "next-hop", "server": "192.0.2.20", "server_port": 1080 },
    { "type": "direct", "tag": "direct" }
  ],
  "route": { "final": "wireguard-main" }
}`

const wireGuardEgressFacingChainConfig = `{
  "log": { "disabled": true },
  "endpoints": [
    {
      "type": "wireguard",
      "tag": "wireguard-main",
      "address": ["10.0.0.2/32", "fd00::2/128"],
      "private_key": "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
      "peers": [
        {
          "address": "198.51.100.10",
          "port": 51820,
          "public_key": "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB="
        }
      ]
    }
  ],
  "outbounds": [
    {
      "type": "socks",
      "tag": "next-hop",
      "server": "192.0.2.20",
      "server_port": 1080,
      "detour": "wireguard-main"
    },
    { "type": "direct", "tag": "direct" }
  ],
  "route": { "final": "next-hop" }
}`

func checkConfig(config string) (*box.Box, error) {
	ctx := box.Context(
		context.Background(),
		nekoboxAndroidInboundRegistry(),
		nekoboxAndroidOutboundRegistry(),
		nekoboxAndroidEndpointRegistry(),
		nekoboxAndroidDNSTransportRegistry(nil),
		nekoboxAndroidServiceRegistry(),
		nekoboxAndroidCertificateProviderRegistry(),
	)
	ctx = service.ContextWithDefaultRegistry(ctx)
	var options option.Options
	if err := options.UnmarshalJSONContext(ctx, []byte(config)); err != nil {
		return nil, err
	}
	return box.New(box.Options{Options: options, Context: ctx})
}

func TestWireGuardSingleEndpointConfig(t *testing.T) {
	instance, err := checkConfig(wireGuardEndpointConfig)
	if err != nil {
		t.Fatalf("WireGuard endpoint config check failed: %v", err)
	}
	if err := instance.Close(); err != nil {
		t.Fatalf("close checked instance: %v", err)
	}
}

func TestWireGuardLegacyAllowedIPsStillAccepted(t *testing.T) {
	const legacyAllowedIPsConfig = `{
  "log": { "disabled": true },
  "endpoints": [
    {
      "type": "wireguard",
      "tag": "wireguard-legacy",
      "address": ["10.0.0.2/32", "fd00::2/128"],
      "private_key": "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
      "peers": [
        {
          "address": "198.51.100.10",
          "port": 51820,
          "public_key": "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB=",
          "allowed_ips": ["0.0.0.0/0", "::/0"]
        }
      ]
    }
  ],
  "outbounds": [
    { "type": "direct", "tag": "direct" }
  ],
  "route": { "final": "wireguard-legacy" }
}`
	instance, err := checkConfig(legacyAllowedIPsConfig)
	if err != nil {
		t.Fatalf("legacy WireGuard allowed_ips config check failed: %v", err)
	}
	if err := instance.Close(); err != nil {
		t.Fatalf("close checked instance: %v", err)
	}
}

func TestWireGuardMultiPeerOutboundReferences(t *testing.T) {
	const multiPeerConfig = `{
  "log": { "disabled": true },
  "endpoints": [
    {
      "type": "wireguard",
      "tag": "wireguard-main",
      "address": ["10.0.0.2/32", "fd00::2/128"],
      "private_key": "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=",
      "peers": [
        {
          "tag": "peer-a",
          "address": "198.51.100.10",
          "port": 51820,
          "public_key": "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB="
        },
        {
          "tag": "peer-b",
          "address": "198.51.100.20",
          "port": 51820,
          "public_key": "CCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCC="
        }
      ]
    }
  ],
  "outbounds": [
    {
      "type": "selector",
      "tag": "sel",
      "default": { "tag": "wireguard-main", "peer": "peer-b" },
      "outbounds": [
        { "tag": "wireguard-main", "peer": "peer-a" },
        { "tag": "wireguard-main", "peer": "peer-b" }
      ]
    },
    {
      "type": "urltest",
      "tag": "auto",
      "outbounds": [
        { "tag": "wireguard-main", "peer": "peer-a" },
        { "tag": "wireguard-main", "peer": "peer-b" }
      ]
    },
    {
      "type": "loadbalance",
      "tag": "lb",
      "default": { "tag": "wireguard-main", "peer": "peer-a" },
      "outbounds": [
        { "tag": "wireguard-main", "peer": "peer-a" },
        { "tag": "wireguard-main", "peer": "peer-b" }
      ]
    },
    {
      "type": "autoselect",
      "tag": "smart",
      "selection_mode": "priority",
      "outbounds": [
        { "tag": "wireguard-main", "peer": "peer-a" },
        { "tag": "wireguard-main", "peer": "peer-b" }
      ],
      "tiers": [
        [{ "tag": "wireguard-main", "peer": "peer-b" }],
        [{ "tag": "wireguard-main", "peer": "peer-a" }]
      ]
    },
    { "type": "direct", "tag": "direct" }
  ],
  "route": {
    "rules": [
      {
        "domain_suffix": ["example.org"],
        "action": "route",
        "outbound": { "tag": "wireguard-main", "peer": "peer-b" }
      }
    ],
    "final": { "tag": "wireguard-main", "peer": "peer-a" }
  }
}`
	instance, err := checkConfig(multiPeerConfig)
	if err != nil {
		t.Fatalf("multi-peer WireGuard OutboundReference config failed: %v", err)
	}
	defer instance.Close()
	if err := instance.Start(); err != nil {
		t.Fatalf("start multi-peer WireGuard instance failed: %v", err)
	}

	derivedTag := "wireguard-main[peer=peer-b]"
	if _, loaded := instance.Outbound().Outbound(derivedTag); !loaded {
		t.Fatalf("expected derived outbound %q to be registered", derivedTag)
	}
	for _, groupTag := range []string{"sel", "auto", "lb", "smart"} {
		ob, loaded := instance.Outbound().Outbound(groupTag)
		if !loaded {
			t.Fatalf("expected group %q to be registered", groupTag)
		}
		grp, ok := ob.(interface{ All() []string })
		if !ok {
			t.Fatalf("group %q does not implement All()", groupTag)
		}
		members := grp.All()
		foundA, foundB := false, false
		for _, m := range members {
			if m == "wireguard-main" {
				foundA = true
			}
			if m == derivedTag {
				foundB = true
			}
		}
		if !foundA || !foundB {
			t.Fatalf("group %q members %v missing resolved peer tags (want %q and %q)", groupTag, members, "wireguard-main", derivedTag)
		}
	}

	smartOb, _ := instance.Outbound().Outbound("smart")
	smartNow, ok := smartOb.(interface{ Now() string })
	if !ok || smartNow.Now() == "" {
		t.Fatalf("expected autoselect Now() to return a resolved active tag, got ok=%v now=%q", ok, smartNow.Now())
	}
	if smartNow.Now() != derivedTag {
		t.Fatalf("expected tier-0 peer-b (%q) to be selected first by autoselect, got %q", derivedTag, smartNow.Now())
	}
	ctrl, ok := smartOb.(urltest.StrategyGroupController)
	if !ok {
		t.Fatalf("autoselect does not implement StrategyGroupController")
	}
	snap := ctrl.GroupSnapshot()
	if len(snap.Members) != 2 {
		t.Fatalf("expected 2 members in autoselect snapshot, got %+v", snap.Members)
	}
	snapTags := map[string]bool{}
	for _, m := range snap.Members {
		snapTags[m.Tag] = true
	}
	if !snapTags["wireguard-main"] || !snapTags[derivedTag] {
		t.Fatalf("expected snapshot members to contain %q and %q, got %+v", "wireguard-main", derivedTag, snap.Members)
	}
}

func TestAutoSelectDuplicateResolvedPeerRejected(t *testing.T) {
	const dupPeerConfig = `{
  "log": { "disabled": true },
  "endpoints": [
    {
      "type": "wireguard",
      "tag": "wireguard-main",
      "address": ["10.0.0.2/32", "fd00::2/128"],
      "private_key": "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=",
      "peers": [
        {
          "tag": "peer-a",
          "address": "198.51.100.10",
          "port": 51820,
          "public_key": "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB="
        }
      ]
    }
  ],
  "outbounds": [
    {
      "type": "autoselect",
      "tag": "smart-dup",
      "outbounds": [
        "wireguard-main",
        { "tag": "wireguard-main", "peer": "peer-a" }
      ]
    },
    { "type": "direct", "tag": "direct" }
  ],
  "route": { "final": "smart-dup" }
}`
	instance, err := checkConfig(dupPeerConfig)
	if err != nil {
		t.Fatalf("checkConfig unexpectedly failed before Start: %v", err)
	}
	defer instance.Close()
	if err := instance.Start(); err == nil {
		t.Fatalf("expected Start to reject duplicate resolved peer tags in autoselect")
	} else if !strings.Contains(err.Error(), "duplicate tag") {
		t.Fatalf("expected duplicate tag error, got: %v", err)
	}
}

func TestWireGuardTopologyConfigs(t *testing.T) {
	testCases := []struct {
		name   string
		config string
	}{
		{name: "selector-member", config: wireGuardSelectorConfig},
		// T4A URL tests build an isolated box whose final target is the tested profile.
		{name: "urltest-main-target", config: wireGuardEndpointConfig},
		{name: "application-facing-chain", config: wireGuardApplicationFacingChainConfig},
		{name: "egress-facing-chain", config: wireGuardEgressFacingChainConfig},
	}

	for _, testCase := range testCases {
		t.Run(testCase.name, func(t *testing.T) {
			instance, err := checkConfig(testCase.config)
			if err != nil {
				t.Fatalf("WireGuard topology config check failed: %v", err)
			}
			if err := instance.Close(); err != nil {
				t.Fatalf("close checked instance: %v", err)
			}
		})
	}
}

func TestWireGuardListenPortDetourConflictRejected(t *testing.T) {
	const invalidConfig = `{
  "log": { "disabled": true },
  "endpoints": [
    {
      "type": "wireguard",
      "tag": "wireguard-main",
      "detour": "next-hop",
      "listen_port": 51820,
      "address": ["10.0.0.2/32"],
      "private_key": "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
      "peers": [
        {
          "address": "198.51.100.10",
          "port": 51820,
          "public_key": "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB="
        }
      ]
    }
  ],
  "outbounds": [
    { "type": "direct", "tag": "next-hop" }
  ],
  "route": { "final": "wireguard-main" }
}`

	instance, err := checkConfig(invalidConfig)
	if instance != nil {
		_ = instance.Close()
	}
	if err == nil || !strings.Contains(err.Error(), "`listen_port` is conflict with `detour`") {
		t.Fatalf("expected the WireGuard listen_port/detour diagnostic, got: %v", err)
	}
}

func TestWireGuardLegacyOutboundRejected(t *testing.T) {
	const legacyConfig = `{
  "outbounds": [
    { "type": "wireguard", "tag": "wireguard-main" }
  ],
  "route": { "final": "wireguard-main" }
}`
	instance, err := checkConfig(legacyConfig)
	if instance != nil {
		_ = instance.Close()
	}
	if err == nil || !strings.Contains(err.Error(), "WireGuard outbound is deprecated") {
		t.Fatalf("expected the legacy WireGuard outbound removal diagnostic, got: %v", err)
	}
}

func TestWireGuardDomainPeerWithDirectDetour(t *testing.T) {
	const config = `{
  "log": { "disabled": true },
  "dns": {
    "servers": [
      { "type": "local", "tag": "dns-direct" }
    ]
  },
  "endpoints": [
    {
      "type": "wireguard",
      "tag": "wireguard-main",
      "detour": "direct",
      "address": ["10.0.0.2/32", "fd00::2/128"],
      "private_key": "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
      "peers": [
        {
          "address": "engage.cloudflareclient.com",
          "port": 2408,
          "public_key": "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB="
        }
      ]
    }
  ],
  "outbounds": [
    { "type": "direct", "tag": "direct" }
  ],
  "route": {
    "default_domain_resolver": "dns-direct",
    "final": "wireguard-main"
  }
}`
	ctx := box.Context(
		context.Background(),
		nekoboxAndroidInboundRegistry(),
		nekoboxAndroidOutboundRegistry(),
		nekoboxAndroidEndpointRegistry(),
		nekoboxAndroidDNSTransportRegistry(nil),
		nekoboxAndroidServiceRegistry(),
		nekoboxAndroidCertificateProviderRegistry(),
	)
	ctx = service.ContextWithDefaultRegistry(ctx)
	ctx = deprecated.ContextWithCollector(ctx)

	var options option.Options
	if err := options.UnmarshalJSONContext(ctx, []byte(config)); err != nil {
		t.Fatalf("unmarshal WireGuard domain-peer config failed: %v", err)
	}
	sanitizeOutboundsWithEndpoints(options.Outbounds, options.Endpoints)
	sanitizeConfigOptions(&options)

	instance, err := box.New(box.Options{Options: options, Context: ctx})
	if err != nil {
		t.Fatalf("WireGuard domain-peer with direct detour failed: %v", err)
	}
	if err := instance.Close(); err != nil {
		t.Fatalf("close checked instance: %v", err)
	}
	if notes := deprecated.Take(ctx); len(notes) != 0 {
		t.Fatalf("expected zero deprecation notes, got: %+v", notes)
	}
}
