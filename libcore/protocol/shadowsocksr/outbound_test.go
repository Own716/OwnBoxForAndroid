package shadowsocksr

import (
	"bytes"
	"context"
	"crypto/rand"
	"encoding/hex"
	"io"
	"net"
	"net/netip"
	"strconv"
	"testing"
	"time"

	"github.com/sagernet/sing-box/adapter/outbound"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	M "github.com/sagernet/sing/common/metadata"

	"libcore/protocol/shadowsocksr/core"
	"libcore/protocol/shadowsocksr/obfs"
	"libcore/protocol/shadowsocksr/protocol"
	"libcore/protocol/shadowsocksr/shadowstream"
)

func TestShadowsocksRRegistryAndOptions(t *testing.T) {
	registry := outbound.NewRegistry()
	RegisterOutbound(registry)

	rawOpts, ok := registry.CreateOptions(TypeShadowsocksR)
	if !ok {
		t.Fatalf("expected %s to be registered in outbound registry", TypeShadowsocksR)
	}
	opts, ok := rawOpts.(*ShadowsocksROutboundOptions)
	if !ok || opts == nil {
		t.Fatalf("expected *ShadowsocksROutboundOptions, got %T", rawOpts)
	}
}

func TestChaCha20OriginalVector(t *testing.T) {
	key, _ := hex.DecodeString("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f")
	iv, _ := hex.DecodeString("0001020304050607")
	ciph, err := shadowstream.ChaCha20(key)
	if err != nil {
		t.Fatalf("ChaCha20 failed: %v", err)
	}
	if ciph.IVSize() != 8 {
		t.Fatalf("expected IVSize 8, got %d", ciph.IVSize())
	}

	plaintext := make([]byte, 150)
	for i := range plaintext {
		plaintext[i] = byte(i * 3)
	}

	single := make([]byte, len(plaintext))
	ciph.Encrypter(iv).XORKeyStream(single, plaintext)

	// Split across unaligned block boundaries (13, 51, 64, 22 bytes)
	chunked := make([]byte, len(plaintext))
	enc := ciph.Encrypter(iv)
	pos := 0
	for _, sz := range []int{13, 51, 64, 22} {
		enc.XORKeyStream(chunked[pos:pos+sz], plaintext[pos:pos+sz])
		pos += sz
	}
	if !bytes.Equal(single, chunked) {
		t.Fatal("chunked ChaCha20 encryption mismatch")
	}

	decrypted := make([]byte, len(plaintext))
	dec := ciph.Decrypter(iv)
	dec.XORKeyStream(decrypted[:40], chunked[:40])
	dec.XORKeyStream(decrypted[40:], chunked[40:])
	if !bytes.Equal(plaintext, decrypted) {
		t.Fatal("ChaCha20 decrypt mismatch")
	}
}

func TestAllStreamCiphersRoundTrip(t *testing.T) {
	ciphers := []string{
		"none",
		"dummy",
		"aes-128-ctr",
		"aes-192-ctr",
		"aes-256-ctr",
		"aes-128-cfb",
		"aes-192-cfb",
		"aes-256-cfb",
		"aes-128-ofb",
		"aes-192-ofb",
		"aes-256-ofb",
		"rc4-md5",
		"rc4-md5-6",
		"rc4",
		"chacha20",
		"chacha20-ietf",
		"xchacha20",
		"salsa20",
		"bf-cfb",
		"cast5-cfb",
		"des-cfb",
	}

	payload := make([]byte, 4096+73)
	_, _ = rand.Read(payload)

	for _, name := range ciphers {
		t.Run(name, func(t *testing.T) {
			ciph, err := core.PickCipher(name, nil, "test-secret-password")
			if err != nil {
				t.Fatalf("PickCipher(%q) failed: %v", name, err)
			}

			c1, c2 := net.Pipe()
			defer c1.Close()
			defer c2.Close()

			sc1 := ciph.StreamConn(c1)
			sc2 := ciph.StreamConn(c2)

			errCh := make(chan error, 1)
			go func() {
				// Write in multiple unaligned chunks to exercise cipher block buffering
				for offset := 0; offset < len(payload); {
					end := offset + 137
					if end > len(payload) {
						end = len(payload)
					}
					if _, werr := sc1.Write(payload[offset:end]); werr != nil {
						errCh <- werr
						return
					}
					offset = end
				}
				errCh <- sc1.Close()
			}()

			got, err := io.ReadAll(sc2)
			if err != nil {
				t.Fatalf("stream read failed for %s: %v", name, err)
			}
			if werr := <-errCh; werr != nil {
				t.Fatalf("stream write failed for %s: %v", name, werr)
			}
			if !bytes.Equal(got, payload) {
				t.Fatalf("stream roundtrip mismatch for %s", name)
			}

			if sc, ok := ciph.(*core.StreamCipher); ok {
				dst := make([]byte, len(payload)+64)
				packed, err := shadowstream.Pack(dst, payload, sc.Cipher)
				if err != nil {
					t.Fatalf("Pack failed for %s: %v", name, err)
				}
				unpacked, err := shadowstream.UnpackInplace(append([]byte(nil), packed...), sc.Cipher)
				if err != nil {
					t.Fatalf("UnpackInplace failed for %s: %v", name, err)
				}
				if !bytes.Equal(unpacked, payload) {
					t.Fatalf("packet roundtrip mismatch for %s", name)
				}
			}
		})
	}
}

func TestProtocolsAndObfsAndCompatibleSuffix(t *testing.T) {
	protocols := []string{
		"",
		"origin",
		"auth_sha1_v4",
		"auth_sha1_v4_compatible",
		"auth_aes128_md5",
		"auth_aes128_md5_compatible",
		"auth_aes128_sha1",
		"auth_aes128_sha1_compatible",
		"auth_chain_a",
		"auth_chain_a_compatible",
		"auth_chain_b",
		"auth_chain_b_compatible",
	}
	obfsList := []string{
		"",
		"plain",
		"http_simple",
		"http_simple_compatible",
		"http_post",
		"http_post_compatible",
		"random_head",
		"random_head_compatible",
		"tls1.2_ticket_auth",
		"tls1.2_ticket_auth_compatible",
		"tls1.2_ticket_fastauth",
		"tls1.2_ticket_fastauth_compatible",
	}

	for _, p := range protocols {
		if _, err := protocol.PickProtocol(p, &protocol.Base{Key: make([]byte, 16)}); err != nil {
			t.Fatalf("PickProtocol(%q) failed: %v", p, err)
		}
	}
	for _, o := range obfsList {
		if _, _, err := obfs.PickObfs(o, &obfs.Base{Host: "example.com", Port: 443, Key: make([]byte, 16), IVSize: 16}); err != nil {
			t.Fatalf("PickObfs(%q) failed: %v", o, err)
		}
	}

	out, err := NewOutbound(context.Background(), nil, log.NewNOPFactory().Logger(), "ssr-test", ShadowsocksROutboundOptions{
		ServerOptions: option.ServerOptions{Server: "127.0.0.1", ServerPort: 8388},
		Method:        "none",
		Password:      "pass",
		Protocol:      "auth_chain_a_compatible",
		Obfs:          "tls1.2_ticket_auth_compatible",
	})
	if err != nil {
		t.Fatalf("NewOutbound with none + compatible failed: %v", err)
	}
	if out.Type() != TypeShadowsocksR || out.Tag() != "ssr-test" {
		t.Fatalf("unexpected outbound metadata: type=%s tag=%s", out.Type(), out.Tag())
	}

	if _, err := NewOutbound(context.Background(), nil, log.NewNOPFactory().Logger(), "bad-cipher", ShadowsocksROutboundOptions{
		ServerOptions: option.ServerOptions{Server: "127.0.0.1", ServerPort: 8388},
		Method:        "unknown-cipher",
	}); err == nil {
		t.Fatal("expected error for unknown cipher")
	}
	if _, err := NewOutbound(context.Background(), nil, log.NewNOPFactory().Logger(), "bad-obfs", ShadowsocksROutboundOptions{
		ServerOptions: option.ServerOptions{Server: "127.0.0.1", ServerPort: 8388},
		Method:        "aes-256-cfb",
		Obfs:          "unknown-obfs",
	}); err == nil {
		t.Fatal("expected error for unknown obfs")
	}
	if _, err := NewOutbound(context.Background(), nil, log.NewNOPFactory().Logger(), "bad-proto", ShadowsocksROutboundOptions{
		ServerOptions: option.ServerOptions{Server: "127.0.0.1", ServerPort: 8388},
		Method:        "aes-256-cfb",
		Protocol:      "unknown-proto",
	}); err == nil {
		t.Fatal("expected error for unknown protocol")
	}
}

func TestTCPDialRoundTripLoopback(t *testing.T) {
	for _, method := range []string{"aes-256-cfb", "chacha20-ietf", "none"} {
		t.Run(method, func(t *testing.T) {
			ln, err := net.Listen("tcp", "127.0.0.1:0")
			if err != nil {
				t.Fatalf("listen tcp: %v", err)
			}
			defer ln.Close()

			host, portStr, _ := net.SplitHostPort(ln.Addr().String())
			port, _ := strconv.Atoi(portStr)
			ciph, err := core.PickCipher(method, nil, "loopback-pass")
			if err != nil {
				t.Fatalf("PickCipher: %v", err)
			}

			srvErr := make(chan error, 1)
			go func() {
				conn, err := ln.Accept()
				if err != nil {
					srvErr <- err
					return
				}
				defer conn.Close()
				sc := ciph.StreamConn(conn)
				dest, err := M.SocksaddrSerializer.ReadAddrPort(sc)
				if err != nil {
					srvErr <- err
					return
				}
				if dest.String() != "93.184.216.34:443" {
					srvErr <- io.ErrUnexpectedEOF
					return
				}
				_, err = io.Copy(sc, sc)
				srvErr <- err
			}()

			out, err := NewOutbound(context.Background(), nil, log.NewNOPFactory().Logger(), "ssr-tcp", ShadowsocksROutboundOptions{
				ServerOptions: option.ServerOptions{Server: host, ServerPort: uint16(port)},
				Method:        method,
				Password:      "loopback-pass",
				Protocol:      "origin",
				Obfs:          "plain",
			})
			if err != nil {
				t.Fatalf("NewOutbound: %v", err)
			}

			ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
			defer cancel()

			dest := M.Socksaddr{Addr: netip.MustParseAddr("93.184.216.34"), Port: 443}
			clientConn, err := out.DialContext(ctx, "tcp", dest)
			if err != nil {
				t.Fatalf("DialContext: %v", err)
			}
			msg := []byte("hello-ssr-tcp-" + method)
			if _, err := clientConn.Write(msg); err != nil {
				t.Fatalf("Write: %v", err)
			}
			reply := make([]byte, len(msg))
			if _, err := io.ReadFull(clientConn, reply); err != nil {
				t.Fatalf("ReadFull: %v", err)
			}
			_ = clientConn.Close()
			if !bytes.Equal(reply, msg) {
				t.Fatalf("echo mismatch: got %q want %q", reply, msg)
			}
			if serr := <-srvErr; serr != nil {
				t.Fatalf("server error: %v", serr)
			}
		})
	}
}

func TestUDPListenPacketRoundTripLoopback(t *testing.T) {
	for _, method := range []string{"aes-256-cfb", "none"} {
		t.Run(method, func(t *testing.T) {
			pc, err := net.ListenPacket("udp", "127.0.0.1:0")
			if err != nil {
				t.Fatalf("listen udp: %v", err)
			}
			defer pc.Close()

			host, portStr, _ := net.SplitHostPort(pc.LocalAddr().String())
			port, _ := strconv.Atoi(portStr)
			ciph, err := core.PickCipher(method, nil, "udp-pass")
			if err != nil {
				t.Fatalf("PickCipher: %v", err)
			}

			srvDone := make(chan error, 1)
			go func() {
				spc := ciph.PacketConn(pc)
				buf := make([]byte, 2048)
				n, rAddr, err := spc.ReadFrom(buf)
				if err != nil {
					srvDone <- err
					return
				}
				r := bytes.NewReader(buf[:n])
				dst, err := M.SocksaddrSerializer.ReadAddrPort(r)
				if err != nil {
					srvDone <- err
					return
				}
				if dst.String() != "1.1.1.1:53" {
					srvDone <- io.ErrUnexpectedEOF
					return
				}
				_, err = spc.WriteTo(buf[:n], rAddr)
				srvDone <- err
			}()

			out, err := NewOutbound(context.Background(), nil, log.NewNOPFactory().Logger(), "ssr-udp", ShadowsocksROutboundOptions{
				ServerOptions: option.ServerOptions{Server: host, ServerPort: uint16(port)},
				Method:        method,
				Password:      "udp-pass",
				Protocol:      "origin",
				Obfs:          "plain",
			})
			if err != nil {
				t.Fatalf("NewOutbound: %v", err)
			}

			ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
			defer cancel()

			dest := M.Socksaddr{Addr: netip.MustParseAddr("1.1.1.1"), Port: 53}
			clientPC, err := out.ListenPacket(ctx, dest)
			if err != nil {
				t.Fatalf("ListenPacket: %v", err)
			}
			defer clientPC.Close()

			msg := []byte("dns-query-payload")
			if _, err := clientPC.WriteTo(msg, dest.UDPAddr()); err != nil {
				t.Fatalf("WriteTo: %v", err)
			}
			recv := make([]byte, 1024)
			_ = clientPC.SetReadDeadline(time.Now().Add(3 * time.Second))
			n, fromAddr, err := clientPC.ReadFrom(recv)
			if err != nil {
				t.Fatalf("ReadFrom: %v", err)
			}
			if fromAddr.String() != "1.1.1.1:53" {
				t.Fatalf("unexpected source addr: %s", fromAddr)
			}
			if !bytes.Equal(recv[:n], msg) {
				t.Fatalf("udp echo mismatch: got %q want %q", recv[:n], msg)
			}
			if serr := <-srvDone; serr != nil {
				t.Fatalf("server error: %v", serr)
			}
		})
	}
}
