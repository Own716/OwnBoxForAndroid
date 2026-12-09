//go:build !(linux || android)

package libcore

import (
	"net"
	"net/netip"
	"syscall"
)

func newTraceProber(dst netip.Addr) (traceProber, error) {
	return nil, syscall.EACCES
}

func traceErrQueueReader(conn net.PacketConn, is6 bool) func([]byte) (traceEvent, bool, error) {
	return nil
}
