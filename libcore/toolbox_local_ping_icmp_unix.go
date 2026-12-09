//go:build !windows

package libcore

import (
	"net"
	"net/netip"
	"os"
	"runtime"

	"golang.org/x/sys/unix"
)

const localPingStripHeader = 0x17

func newLocalICMPProber(dst netip.Addr, payload []byte) (localPingProber, error) {
	conn, target, dgram, err := openLocalICMP(dst)
	if err != nil {
		return nil, err
	}
	linuxDgram := dgram && (runtime.GOOS == "linux" || runtime.GOOS == "android")
	return newLocalSocketPinger(conn, dst, target, !linuxDgram, payload), nil
}

func openLocalICMP(dst netip.Addr) (net.PacketConn, net.Addr, bool, error) {
	family, proto := unix.AF_INET, unix.IPPROTO_ICMP
	if dst.Is6() {
		family, proto = unix.AF_INET6, unix.IPPROTO_ICMPV6
	}
	dgram := true
	fd, err := unix.Socket(family, unix.SOCK_DGRAM, proto)
	if err != nil {
		raw, rawErr := unix.Socket(family, unix.SOCK_RAW, proto)
		if rawErr != nil {
			return nil, nil, false, err
		}
		fd, dgram = raw, false
	}
	unix.CloseOnExec(fd)
	if err := protectSocketFd(fd); err != nil {
		_ = unix.Close(fd)
		return nil, nil, false, err
	}
	file := os.NewFile(uintptr(fd), "icmp")
	defer file.Close()
	raw, err := file.SyscallConn()
	if err != nil {
		return nil, nil, false, err
	}
	if dgram {
		var bindErr error
		_ = raw.Control(func(rawFd uintptr) {
			if dst.Is4() {
				if runtime.GOOS == "darwin" || runtime.GOOS == "ios" {
					_ = unix.SetsockoptInt(int(rawFd), unix.IPPROTO_IP, localPingStripHeader, 1)
				}
				bindErr = unix.Bind(int(rawFd), &unix.SockaddrInet4{})
			} else {
				bindErr = unix.Bind(int(rawFd), &unix.SockaddrInet6{})
			}
		})
		if bindErr != nil {
			return nil, nil, false, bindErr
		}
	}
	conn, err := net.FilePacketConn(file)
	if err != nil {
		return nil, nil, false, err
	}
	var target net.Addr = &net.IPAddr{IP: dst.AsSlice(), Zone: dst.Zone()}
	if dgram {
		target = &net.UDPAddr{IP: dst.AsSlice(), Zone: dst.Zone()}
	}
	return conn, target, dgram, nil
}
