package pool

import (
	"bytes"
	"sync"
)

const RelayBufferSize = 20 * 1024

var (
	bufPool = sync.Pool{
		New: func() any {
			return &bytes.Buffer{}
		},
	}
	slicePools [17]sync.Pool // powers of two up to 64KiB (1 << 16)
)

func init() {
	for i := range slicePools {
		size := 1 << i
		slicePools[i].New = func() any {
			return make([]byte, size)
		}
	}
}

func poolIndex(size int) int {
	for i := range slicePools {
		if size <= (1 << i) {
			return i
		}
	}
	return -1
}

// Get returns a byte slice of at least size bytes.
func Get(size int) []byte {
	if size <= 0 {
		return nil
	}
	idx := poolIndex(size)
	if idx < 0 {
		return make([]byte, size)
	}
	buf := slicePools[idx].Get().([]byte)
	return buf[:size]
}

// Put returns a slice allocated by Get back to the pool.
func Put(buf []byte) {
	c := cap(buf)
	if c == 0 || c > (1<<16) {
		return
	}
	idx := poolIndex(c)
	if idx >= 0 && c == (1<<idx) {
		slicePools[idx].Put(buf[:c])
	}
}

// GetBuffer returns a clean bytes.Buffer from the pool.
func GetBuffer() *bytes.Buffer {
	buf := bufPool.Get().(*bytes.Buffer)
	buf.Reset()
	return buf
}

// PutBuffer resets and returns a bytes.Buffer to the pool.
func PutBuffer(buf *bytes.Buffer) {
	if buf == nil {
		return
	}
	if buf.Cap() <= 64*1024 {
		buf.Reset()
		bufPool.Put(buf)
	}
}
