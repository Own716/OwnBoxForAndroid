package amneziawg

import (
	"encoding/base64"
	"encoding/hex"
	"errors"
	"fmt"
	"net/netip"
	"strconv"
	"strings"

	"github.com/amnezia-vpn/amneziawg-go/v3/conn"
	"github.com/amnezia-vpn/amneziawg-go/v3/device"
	"github.com/amnezia-vpn/amneziawg-go/v3/tun/netstack"
)

type config struct {
	Addresses    []string          `json:"addresses"`
	DNS          []string          `json:"dns"`
	PrivateKey   string            `json:"privateKey"`
	PublicKey    string            `json:"publicKey"`
	PresharedKey string            `json:"presharedKey"`
	Reserved     string            `json:"reserved"`
	MTU          int               `json:"mtu"`
	Port         int               `json:"port"`
	ListenPort   int               `json:"listenPort"`
	Keepalive    int               `json:"keepalive"`
	Parameters   map[string]string `json:"parameters"`
}

func (c config) addresses() ([]netip.Addr, error) {
	var addresses []netip.Addr
	for _, value := range c.Addresses {
		address, err := netip.ParseAddr(value)
		if err != nil {
			prefix, prefixErr := netip.ParsePrefix(value)
			if prefixErr != nil {
				return nil, errors.New("AmneziaWG: invalid local address")
			}
			address = prefix.Addr()
		}
		addresses = append(addresses, address.Unmap())
	}
	if len(addresses) == 0 {
		return nil, errors.New("AmneziaWG: missing local address")
	}
	return addresses, nil
}

func (c config) start() (*device.Device, *netstack.Net, error) {
	addresses, err := c.addresses()
	if err != nil {
		return nil, nil, err
	}
	settings, err := c.settings(addresses)
	if err != nil {
		return nil, nil, err
	}
	var dns []netip.Addr
	for _, value := range c.DNS {
		if address, err := netip.ParseAddr(value); err == nil {
			dns = append(dns, address.Unmap())
		}
	}
	if len(dns) == 0 {
		// Domain destinations are resolved inside the tunnel.
		dns = []netip.Addr{
			netip.MustParseAddr("1.1.1.1"), netip.MustParseAddr("2606:4700:4700::1111"),
		}
	}
	mtu := c.MTU
	if mtu == 0 {
		mtu = 1420
	}
	if mtu < 576 || mtu > device.MaxContentSize-32 {
		return nil, nil, errors.New("AmneziaWG: invalid MTU")
	}
	tunnel, stack, err := netstack.CreateNetTUN(addresses, dns, mtu)
	if err != nil {
		return nil, nil, fmt.Errorf("AmneziaWG: %w", err)
	}
	// The peer address is an OwnBox UDP mapping on loopback. sing-box handles
	// routing and Android VPN socket protection for the actual peer.
	engine := device.NewDevice(tunnel, conn.NewStdNetBind(), device.NewLogger(device.LogLevelSilent, ""))
	if err = engine.IpcSet(settings); err != nil {
		engine.Close()
		return nil, nil, errors.New("AmneziaWG: invalid tunnel parameters")
	}
	if err = engine.Up(); err != nil {
		engine.Close()
		return nil, nil, fmt.Errorf("AmneziaWG: start tunnel: %w", err)
	}
	return engine, stack, nil
}

func (c config) settings(addresses []netip.Addr) (string, error) {
	if c.Port < 1 || c.Port > 65535 || c.ListenPort < 0 || c.ListenPort > 65535 ||
		c.Keepalive < 0 || c.Keepalive > 65535 {
		return "", errors.New("AmneziaWG: invalid port or persistent keepalive")
	}
	if c.Reserved != "" && c.Reserved != "AAAA" {
		return "", errors.New("AmneziaWG: nonzero WireGuard reserved bytes are unsupported")
	}
	var settings strings.Builder
	if err := appendKey(&settings, "private_key", c.PrivateKey); err != nil {
		return "", err
	}
	fmt.Fprintf(&settings, "listen_port=%d\n", c.ListenPort)
	for name, value := range c.Parameters {
		if err := appendParameter(&settings, name, value); err != nil {
			return "", err
		}
	}
	if err := appendKey(&settings, "public_key", c.PublicKey); err != nil {
		return "", err
	}
	if c.PresharedKey != "" {
		if err := appendKey(&settings, "preshared_key", c.PresharedKey); err != nil {
			return "", err
		}
	}
	fmt.Fprintf(&settings, "endpoint=127.0.0.1:%d\npersistent_keepalive_interval=%d\n", c.Port, c.Keepalive)
	var ipv4, ipv6 bool
	for _, address := range addresses {
		ipv4 = ipv4 || address.Is4()
		ipv6 = ipv6 || address.Is6()
	}
	if ipv4 {
		settings.WriteString("allowed_ip=0.0.0.0/0\n")
	}
	if ipv6 {
		settings.WriteString("allowed_ip=::/0\n")
	}
	return settings.String(), nil
}

func appendKey(settings *strings.Builder, name, encoded string) error {
	key, err := decodeKey(encoded)
	if err != nil {
		return fmt.Errorf("AmneziaWG: invalid %s", name)
	}
	fmt.Fprintf(settings, "%s=%x\n", name, key)
	return nil
}

func decodeKey(encoded string) ([]byte, error) {
	key, err := base64.StdEncoding.DecodeString(encoded)
	if err != nil {
		key, err = base64.RawStdEncoding.DecodeString(encoded)
	}
	if err != nil || len(key) != 32 {
		return nil, errors.New("invalid key")
	}
	return key, nil
}

func appendParameter(settings *strings.Builder, name, value string) error {
	var valid bool
	switch name {
	case "jc", "jmin", "jmax", "s1", "s2", "s3", "s4":
		number, err := strconv.ParseUint(value, 10, 16)
		valid = err == nil && number <= uint64(device.MaxContentSize-256) && (name != "jc" || number <= 128)
	case "h1", "h2", "h3", "h4":
		var header device.UintRange
		valid = header.FromString(value) == nil
	case "header_protection_key":
		var key device.HeaderCipherKey
		valid = key.FromHex(value) == nil
	case "i1", "i2", "i3", "i4", "i5":
		valid = validPacketSpec(value)
	default:
		return errors.New("AmneziaWG: unrecognized tunnel parameter")
	}
	if !valid || strings.ContainsAny(value, "\r\n") {
		return fmt.Errorf("AmneziaWG: invalid %s", name)
	}
	fmt.Fprintf(settings, "%s=%s\n", name, value)
	return nil
}

// Bound the generated packet too: a short random-data tag can request an
// arbitrarily large allocation. The engine validates the tag grammar.
func validPacketSpec(value string) bool {
	if len(value) > 4096 {
		return false
	}
	total := 0
	for {
		value = strings.TrimSpace(value)
		if len(value) == 0 {
			return total > 0
		}
		if value[0] != '<' {
			return false
		}
		tag, rest, ok := strings.Cut(value[1:], ">")
		if !ok {
			return false
		}
		value = rest
		fields := strings.Fields(tag)
		if len(fields) == 0 || len(fields) > 2 {
			return false
		}
		switch fields[0] {
		case "b":
			if len(fields) != 2 {
				return false
			}
			data, err := hex.DecodeString(strings.TrimPrefix(fields[1], "0x"))
			if err != nil || len(data) == 0 {
				return false
			}
			total += len(data)
		case "r", "rc", "rd", "dz":
			if len(fields) != 2 {
				return false
			}
			n, err := strconv.ParseUint(fields[1], 10, 16)
			if err != nil {
				return false
			}
			total += int(n)
		case "t":
			total += 4
		case "d", "ds": // The device supplies an empty payload for I1-I5.
		default:
			return false
		}
		if total > 65507 {
			return false
		}
	}
}
