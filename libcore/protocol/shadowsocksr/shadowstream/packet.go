package shadowstream

import (
	"crypto/rand"
	"errors"
	"io"
	"net"

	"libcore/protocol/shadowsocksr/pool"
)

// ErrShortPacket means the packet is too short to be a valid encrypted packet.
var ErrShortPacket = errors.New("short packet")

// Pack encrypts plaintext using stream cipher s and a random IV.
func Pack(dst, plaintext []byte, s Cipher) ([]byte, error) {
	ivSize := s.IVSize()
	if len(dst) < ivSize+len(plaintext) {
		return nil, io.ErrShortBuffer
	}
	iv := dst[:ivSize]
	if ivSize > 0 {
		if _, err := rand.Read(iv); err != nil {
			return nil, err
		}
	}
	s.Encrypter(iv).XORKeyStream(dst[ivSize:], plaintext)
	return dst[:ivSize+len(plaintext)], nil
}

// UnpackInplace decrypts pkt using stream cipher s in-place.
func UnpackInplace(pkt []byte, s Cipher) ([]byte, error) {
	ivSize := s.IVSize()
	if len(pkt) < ivSize {
		return nil, ErrShortPacket
	}
	iv, dst := pkt[:ivSize], pkt[ivSize:]
	s.Decrypter(iv).XORKeyStream(dst, dst)
	return dst, nil
}

// Unpack decrypts pkt using stream cipher s into dst.
func Unpack(dst, pkt []byte, s Cipher) ([]byte, error) {
	ivSize := s.IVSize()
	if len(pkt) < ivSize {
		return nil, ErrShortPacket
	}
	if len(dst) < len(pkt)-ivSize {
		return nil, io.ErrShortBuffer
	}
	iv := pkt[:ivSize]
	s.Decrypter(iv).XORKeyStream(dst[:len(pkt)-ivSize], pkt[ivSize:])
	return dst[:len(pkt)-ivSize], nil
}

type PacketConn struct {
	net.PacketConn
	Cipher
}

// NewPacketConn wraps a net.PacketConn with stream cipher encryption/decryption.
func NewPacketConn(c net.PacketConn, ciph Cipher) *PacketConn {
	return &PacketConn{PacketConn: c, Cipher: ciph}
}

const maxPacketSize = 64 * 1024

func (c *PacketConn) WriteTo(b []byte, addr net.Addr) (int, error) {
	buf := pool.Get(maxPacketSize)
	defer pool.Put(buf)
	packed, err := Pack(buf, b, c.Cipher)
	if err != nil {
		return 0, err
	}
	_, err = c.PacketConn.WriteTo(packed, addr)
	if err != nil {
		return 0, err
	}
	return len(b), nil
}

func (c *PacketConn) ReadFrom(b []byte) (int, net.Addr, error) {
	n, addr, err := c.PacketConn.ReadFrom(b)
	if err != nil {
		return n, addr, err
	}
	bb, err := UnpackInplace(b[:n], c.Cipher)
	if err != nil {
		return 0, addr, err
	}
	copy(b, bb)
	return len(bb), addr, nil
}
