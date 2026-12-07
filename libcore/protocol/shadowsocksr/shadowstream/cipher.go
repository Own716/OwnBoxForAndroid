package shadowstream

import (
	"crypto/aes"
	"crypto/cipher"
	"crypto/des"
	"crypto/md5"
	"crypto/rc4"
	"encoding/binary"
	"math/bits"
	"strconv"

	"golang.org/x/crypto/blowfish"
	"golang.org/x/crypto/cast5"
	"golang.org/x/crypto/chacha20"
	"golang.org/x/crypto/salsa20/salsa"
)

// Cipher generates a pair of stream ciphers for encryption and decryption.
type Cipher interface {
	IVSize() int
	Encrypter(iv []byte) cipher.Stream
	Decrypter(iv []byte) cipher.Stream
}

type KeySizeError int

func (e KeySizeError) Error() string {
	return "key size error: need " + strconv.Itoa(int(e)) + " bytes"
}

// CTR mode
type ctrStream struct{ cipher.Block }

func (b *ctrStream) IVSize() int                       { return b.BlockSize() }
func (b *ctrStream) Decrypter(iv []byte) cipher.Stream { return b.Encrypter(iv) }
func (b *ctrStream) Encrypter(iv []byte) cipher.Stream { return cipher.NewCTR(b.Block, iv) }

func AESCTR(key []byte) (Cipher, error) {
	blk, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	return &ctrStream{blk}, nil
}

// CFB mode
type cfbStream struct{ cipher.Block }

func (b *cfbStream) IVSize() int                       { return b.BlockSize() }
func (b *cfbStream) Decrypter(iv []byte) cipher.Stream { return cipher.NewCFBDecrypter(b.Block, iv) }
func (b *cfbStream) Encrypter(iv []byte) cipher.Stream { return cipher.NewCFBEncrypter(b.Block, iv) }

func AESCFB(key []byte) (Cipher, error) {
	blk, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	return &cfbStream{blk}, nil
}

func BlowfishCFB(key []byte) (Cipher, error) {
	blk, err := blowfish.NewCipher(key)
	if err != nil {
		return nil, err
	}
	return &cfbStream{blk}, nil
}

func Cast5CFB(key []byte) (Cipher, error) {
	blk, err := cast5.NewCipher(key)
	if err != nil {
		return nil, err
	}
	return &cfbStream{blk}, nil
}

func DESCFB(key []byte) (Cipher, error) {
	blk, err := des.NewCipher(key)
	if err != nil {
		return nil, err
	}
	return &cfbStream{blk}, nil
}

// OFB mode
type ofbStream struct{ cipher.Block }

func (b *ofbStream) IVSize() int                       { return b.BlockSize() }
func (b *ofbStream) Decrypter(iv []byte) cipher.Stream { return cipher.NewOFB(b.Block, iv) }
func (b *ofbStream) Encrypter(iv []byte) cipher.Stream { return cipher.NewOFB(b.Block, iv) }

func AESOFB(key []byte) (Cipher, error) {
	blk, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	return &ofbStream{blk}, nil
}

// RC4-MD5 (16-byte IV)
type rc4Md5Key []byte

func (k rc4Md5Key) IVSize() int { return 16 }

func (k rc4Md5Key) Encrypter(iv []byte) cipher.Stream {
	h := md5.New()
	_, _ = h.Write([]byte(k))
	_, _ = h.Write(iv)
	rc4key := h.Sum(nil)
	c, _ := rc4.NewCipher(rc4key)
	return c
}

func (k rc4Md5Key) Decrypter(iv []byte) cipher.Stream { return k.Encrypter(iv) }

func RC4MD5(key []byte) (Cipher, error) {
	return rc4Md5Key(key), nil
}

// RC4-MD5-6 (6-byte IV)
type rc4Md56Key []byte

func (k rc4Md56Key) IVSize() int { return 6 }

func (k rc4Md56Key) Encrypter(iv []byte) cipher.Stream {
	return rc4Md5Key(k).Encrypter(iv)
}

func (k rc4Md56Key) Decrypter(iv []byte) cipher.Stream { return k.Encrypter(iv) }

func RC4MD56(key []byte) (Cipher, error) {
	return rc4Md56Key(key), nil
}

// RC4 (0-byte IV)
type rc4Key []byte

func (k rc4Key) IVSize() int { return 0 }

func (k rc4Key) Encrypter(iv []byte) cipher.Stream {
	c, _ := rc4.NewCipher([]byte(k))
	return c
}

func (k rc4Key) Decrypter(iv []byte) cipher.Stream { return k.Encrypter(iv) }

func RC4(key []byte) (Cipher, error) {
	return rc4Key(key), nil
}

// ChaCha20-IETF (12-byte nonce) & XChaCha20 (24-byte nonce)
type chacha20IetfKey []byte

func (k chacha20IetfKey) IVSize() int { return chacha20.NonceSize }

func (k chacha20IetfKey) Encrypter(iv []byte) cipher.Stream {
	c, err := chacha20.NewUnauthenticatedCipher([]byte(k), iv)
	if err != nil {
		panic(err)
	}
	return c
}

func (k chacha20IetfKey) Decrypter(iv []byte) cipher.Stream { return k.Encrypter(iv) }

func Chacha20IETF(key []byte) (Cipher, error) {
	if len(key) != chacha20.KeySize {
		return nil, KeySizeError(chacha20.KeySize)
	}
	return chacha20IetfKey(key), nil
}

type xchacha20Key []byte

func (k xchacha20Key) IVSize() int { return chacha20.NonceSizeX }

func (k xchacha20Key) Encrypter(iv []byte) cipher.Stream {
	c, err := chacha20.NewUnauthenticatedCipher([]byte(k), iv)
	if err != nil {
		panic(err)
	}
	return c
}

func (k xchacha20Key) Decrypter(iv []byte) cipher.Stream { return k.Encrypter(iv) }

func Xchacha20(key []byte) (Cipher, error) {
	if len(key) != chacha20.KeySize {
		return nil, KeySizeError(chacha20.KeySize)
	}
	return xchacha20Key(key), nil
}

// Original DJB ChaCha20 with 8-byte nonce and 64-bit block counter.
type chacha20Key []byte

func (k chacha20Key) IVSize() int                       { return 8 }
func (k chacha20Key) Encrypter(iv []byte) cipher.Stream { return newChaCha20Stream([]byte(k), iv) }
func (k chacha20Key) Decrypter(iv []byte) cipher.Stream { return k.Encrypter(iv) }

func ChaCha20(key []byte) (Cipher, error) {
	if len(key) != chacha20.KeySize {
		return nil, KeySizeError(chacha20.KeySize)
	}
	return chacha20Key(key), nil
}

type chacha20Stream struct {
	state   [16]uint32
	block   [64]byte
	used    int
	counter uint64
}

func newChaCha20Stream(key, iv []byte) *chacha20Stream {
	s := &chacha20Stream{used: 64}
	s.state[0] = 0x61707865
	s.state[1] = 0x3320646e
	s.state[2] = 0x79622d32
	s.state[3] = 0x6b206574
	for i := 0; i < 8; i++ {
		s.state[4+i] = binary.LittleEndian.Uint32(key[i*4 : i*4+4])
	}
	s.state[14] = binary.LittleEndian.Uint32(iv[0:4])
	s.state[15] = binary.LittleEndian.Uint32(iv[4:8])
	return s
}

func quarterRound(x *[16]uint32, a, b, c, d int) {
	x[a] += x[b]
	x[d] = bits.RotateLeft32(x[d]^x[a], 16)
	x[c] += x[d]
	x[b] = bits.RotateLeft32(x[b]^x[c], 12)
	x[a] += x[b]
	x[d] = bits.RotateLeft32(x[d]^x[a], 8)
	x[c] += x[d]
	x[b] = bits.RotateLeft32(x[b]^x[c], 7)
}

func (s *chacha20Stream) nextBlock() {
	s.state[12] = uint32(s.counter)
	s.state[13] = uint32(s.counter >> 32)
	s.counter++

	var x [16]uint32
	copy(x[:], s.state[:])
	for i := 0; i < 10; i++ {
		quarterRound(&x, 0, 4, 8, 12)
		quarterRound(&x, 1, 5, 9, 13)
		quarterRound(&x, 2, 6, 10, 14)
		quarterRound(&x, 3, 7, 11, 15)
		quarterRound(&x, 0, 5, 10, 15)
		quarterRound(&x, 1, 6, 11, 12)
		quarterRound(&x, 2, 7, 8, 13)
		quarterRound(&x, 3, 4, 9, 14)
	}
	for i := 0; i < 16; i++ {
		binary.LittleEndian.PutUint32(s.block[i*4:i*4+4], x[i]+s.state[i])
	}
	s.used = 0
}

func (s *chacha20Stream) XORKeyStream(dst, src []byte) {
	for i, b := range src {
		if s.used == len(s.block) {
			s.nextBlock()
		}
		dst[i] = b ^ s.block[s.used]
		s.used++
	}
}

// Salsa20 with 8-byte nonce and buffered keystream blocks.
type salsa20Key []byte

func (k salsa20Key) IVSize() int                       { return 8 }
func (k salsa20Key) Encrypter(iv []byte) cipher.Stream { return newSalsa20Stream([]byte(k), iv) }
func (k salsa20Key) Decrypter(iv []byte) cipher.Stream { return k.Encrypter(iv) }

func Salsa20(key []byte) (Cipher, error) {
	if len(key) != 32 {
		return nil, KeySizeError(32)
	}
	return salsa20Key(key), nil
}

type salsa20Stream struct {
	key     [32]byte
	nonce   [16]byte
	block   [64]byte
	used    int
	counter uint64
}

func newSalsa20Stream(key, iv []byte) *salsa20Stream {
	s := &salsa20Stream{used: 64}
	copy(s.key[:], key)
	copy(s.nonce[:8], iv)
	return s
}

func (s *salsa20Stream) XORKeyStream(dst, src []byte) {
	var zeros [64]byte
	for i, b := range src {
		if s.used == len(s.block) {
			binary.LittleEndian.PutUint64(s.nonce[8:16], s.counter)
			s.counter++
			salsa.XORKeyStream(s.block[:], zeros[:], &s.nonce, &s.key)
			s.used = 0
		}
		dst[i] = b ^ s.block[s.used]
		s.used++
	}
}
