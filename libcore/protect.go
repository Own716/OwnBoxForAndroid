package libcore

// libneko/protect_server 的自实现替代：
// unix socket 服务端，接收主进程通过 SCM_RIGHTS 发来的 fd，
// 在 :bg 进程中回调 VpnService.protect。
// 协议与 sendFdToProtect（nb4a.go）对应：收 fd → 回调 → 回写 1 字节 ack。

import (
	"io"
	"log"
	"net"
	"os"
	"time"

	"golang.org/x/sys/unix"
)

type protectServer struct {
	listener *net.UnixListener
	done     chan struct{}
}

func (p *protectServer) Close() error {
	err := p.listener.Close()
	<-p.done
	return err
}

// serveProtect 监听 unix socket path（位于 no_backup 目录下）。
// listen 失败时返回 nil（调用方按不可 protect 降级处理）。
func serveProtect(path string, callback func(fd int) error) io.Closer {
	_ = os.Remove(path)
	listener, err := net.ListenUnix("unix", &net.UnixAddr{Name: path, Net: "unix"})
	if err != nil {
		log.Println("serveProtect listen failed:", err)
		return nil
	}
	if err := os.Chmod(path, 0600); err != nil {
		listener.Close()
		return nil
	}
	server := &protectServer{listener: listener, done: make(chan struct{})}
	go server.loop(callback)
	return server
}

func (p *protectServer) loop(callback func(fd int) error) {
	defer close(p.done)
	for {
		conn, err := p.listener.AcceptUnix()
		if err != nil {
			return // listener 已关闭
		}
		// 并发处理：串行时 JNI protect 回调逐一排队，主进程
		// sendFdToProtect 的 2s 超时容易失败 → fd 未 protect，
		// 测速流量回环进 tun（真机日志可见 tun-in 收到测试包）。
		go handleProtectConn(conn, callback)
	}
}

func handleProtectConn(conn *net.UnixConn, callback func(fd int) error) {
	defer conn.Close()
	// 并发 goroutine 中兜底：单次 protect 失败（如 VPN 关闭中 JNI 回调异常）
	// 不应击垮整个 :bg 进程。
	defer func() {
		if r := recover(); r != nil {
			log.Println("protect: platform callback failed")
		}
	}()

	if err := conn.SetDeadline(time.Now().Add(2 * time.Second)); err != nil {
		return
	}
	buf := make([]byte, 1)
	oob := make([]byte, unix.CmsgSpace(4))
	n, oobn, flags, _, err := conn.ReadMsgUnix(buf, oob)
	if err != nil {
		log.Println("protect: read msg failed:", err)
		return
	}
	messages, err := unix.ParseSocketControlMessage(oob[:oobn])
	if err != nil || len(messages) == 0 {
		log.Println("protect: parse control message failed:", err)
		return
	}
	var fds []int
	defer func() {
		for _, fd := range fds {
			_ = unix.Close(fd)
		}
	}()
	for i := range messages {
		rights, err := unix.ParseUnixRights(&messages[i])
		if err != nil {
			return
		}
		fds = append(fds, rights...)
	}
	ack := byte(0)
	if n == 1 && buf[0] == 1 && flags&unix.MSG_CTRUNC == 0 && len(fds) == 1 && callback(fds[0]) == nil {
		ack = 1
	}
	_, _ = conn.Write([]byte{ack})
}
