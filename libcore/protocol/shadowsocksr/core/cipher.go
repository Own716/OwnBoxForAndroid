package core

import (
	"crypto/md5"
	"errors"
	"net"
	"sort"
	"strings"

	"libcore/protocol/shadowsocksr/shadowstream"
)

type Cipher interface {
	StreamConnCipher
	PacketConnCipher
}

type StreamConnCipher interface {
	StreamConn(net.Conn) net.Conn
}

type PacketConnCipher interface {
	PacketConn(net.PacketConn) net.PacketConn
}

// ErrCipherNotSupported occurs when a cipher is not supported.
var ErrCipherNotSupported = errors.New("cipher not supported")

var streamList = map[string]struct {
	KeySize int
	New     func(key []byte) (shadowstream.Cipher, error)
}{
	"RC4":           {16, shadowstream.RC4},
	"RC4-MD5":       {16, shadowstream.RC4MD5},
	"RC4-MD5-6":     {16, shadowstream.RC4MD56},
	"AES-128-CTR":   {16, shadowstream.AESCTR},
	"AES-192-CTR":   {24, shadowstream.AESCTR},
	"AES-256-CTR":   {32, shadowstream.AESCTR},
	"AES-128-CFB":   {16, shadowstream.AESCFB},
	"AES-192-CFB":   {24, shadowstream.AESCFB},
	"AES-256-CFB":   {32, shadowstream.AESCFB},
	"AES-128-OFB":   {16, shadowstream.AESOFB},
	"AES-192-OFB":   {24, shadowstream.AESOFB},
	"AES-256-OFB":   {32, shadowstream.AESOFB},
	"CHACHA20":      {32, shadowstream.ChaCha20},
	"CHACHA20-IETF": {32, shadowstream.Chacha20IETF},
	"XCHACHA20":     {32, shadowstream.Xchacha20},
	"SALSA20":       {32, shadowstream.Salsa20},
	"BF-CFB":        {16, shadowstream.BlowfishCFB},
	"CAST5-CFB":     {16, shadowstream.Cast5CFB},
	"DES-CFB":       {8, shadowstream.DESCFB},
}

// ListCipher returns a list of available SSR stream cipher names sorted alphabetically.
func ListCipher() []string {
	l := make([]string, 0, len(streamList)+1)
	l = append(l, "NONE")
	for k := range streamList {
		l = append(l, k)
	}
	sort.Strings(l)
	return l
}

// PickCipher returns a Cipher of the given name. Derives key from password if key is empty.
func PickCipher(name string, key []byte, password string) (Cipher, error) {
	name = strings.ToUpper(strings.TrimSpace(name))
	if name == "" || name == "NONE" || name == "DUMMY" {
		return &dummy{}, nil
	}

	if choice, ok := streamList[name]; ok {
		if len(key) == 0 {
			key = Kdf(password, choice.KeySize)
		}
		if len(key) != choice.KeySize {
			return nil, shadowstream.KeySizeError(choice.KeySize)
		}
		ciph, err := choice.New(key)
		return &StreamCipher{Cipher: ciph, Key: key}, err
	}

	return nil, ErrCipherNotSupported
}

type StreamCipher struct {
	shadowstream.Cipher
	Key []byte
}

func (ciph *StreamCipher) StreamConn(c net.Conn) net.Conn { return shadowstream.NewConn(c, ciph) }
func (ciph *StreamCipher) PacketConn(c net.PacketConn) net.PacketConn {
	return shadowstream.NewPacketConn(c, ciph)
}

type dummy struct{}

func (dummy) StreamConn(c net.Conn) net.Conn             { return c }
func (dummy) PacketConn(c net.PacketConn) net.PacketConn { return c }

// Kdf implements the EVP_BytesToKey MD5 key-derivation function from original Shadowsocks.
func Kdf(password string, keyLen int) []byte {
	var b, prev []byte
	h := md5.New()
	for len(b) < keyLen {
		_, _ = h.Write(prev)
		_, _ = h.Write([]byte(password))
		b = h.Sum(b)
		prev = b[len(b)-h.Size():]
		h.Reset()
	}
	return b[:keyLen]
}
