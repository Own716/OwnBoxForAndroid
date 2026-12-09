//go:build windows

package libcore

import (
	"net/netip"
	"syscall"
)

func newLocalICMPProber(dst netip.Addr, payload []byte) (localPingProber, error) {
	return nil, syscall.EACCES
}
