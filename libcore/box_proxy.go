package libcore

import (
	"bufio"
	"context"
	"io"
	"log"
	"net"
	"net/netip"
	"os"
	"sync"
	"time"

	"github.com/sagernet/sing/common/metadata"
	"github.com/sagernet/sing/protocol/socks/socks5"
	"golang.org/x/sys/unix"
)

type boxProxyServer struct {
	path     string
	listener *net.UnixListener
	ctx      context.Context
	cancel   context.CancelFunc
	done     chan struct{}
}

func (s *boxProxyServer) Close() error {
	s.cancel()
	err := s.listener.Close()
	<-s.done
	_ = os.Remove(s.path)
	return err
}

// serveBoxProxy listens on an app-private Unix domain socket (mode 0600 with
// SO_PEERCRED UID verification) so the main process can dial through the :bg
// box's default outbound when mixed inbound is disabled without opening any TCP port.
func serveBoxProxy(
	path string,
	dialFn func(ctx context.Context, network string, dest metadata.Socksaddr) (net.Conn, error),
) io.Closer {
	if path == "" || dialFn == nil {
		return nil
	}
	_ = os.Remove(path)
	listener, err := net.ListenUnix("unix", &net.UnixAddr{Name: path, Net: "unix"})
	if err != nil {
		log.Println("serveBoxProxy listen failed:", err)
		return nil
	}
	if err := os.Chmod(path, 0600); err != nil {
		listener.Close()
		_ = os.Remove(path)
		return nil
	}
	ctx, cancel := context.WithCancel(context.Background())
	server := &boxProxyServer{
		path:     path,
		listener: listener,
		ctx:      ctx,
		cancel:   cancel,
		done:     make(chan struct{}),
	}
	go server.loop(dialFn)
	return server
}

func (s *boxProxyServer) loop(
	dialFn func(ctx context.Context, network string, dest metadata.Socksaddr) (net.Conn, error),
) {
	defer close(s.done)
	for {
		conn, err := s.listener.AcceptUnix()
		if err != nil {
			return
		}
		go s.handleConn(conn, dialFn)
	}
}

func verifyPeerSameUID(conn *net.UnixConn) bool {
	raw, err := conn.SyscallConn()
	if err != nil {
		return false
	}
	var allowed bool
	var sockErr error
	ctrlErr := raw.Control(func(fd uintptr) {
		ucred, err := unix.GetsockoptUcred(int(fd), unix.SOL_SOCKET, unix.SO_PEERCRED)
		if err != nil {
			sockErr = err
			return
		}
		allowed = ucred.Uid == uint32(os.Getuid())
	})
	return ctrlErr == nil && sockErr == nil && allowed
}

func (s *boxProxyServer) handleConn(
	conn *net.UnixConn,
	dialFn func(ctx context.Context, network string, dest metadata.Socksaddr) (net.Conn, error),
) {
	defer conn.Close()
	defer func() {
		if r := recover(); r != nil {
			log.Println("box_proxy: handler recovered from panic:", r)
		}
	}()

	if !verifyPeerSameUID(conn) {
		return
	}
	if err := conn.SetDeadline(time.Now().Add(10 * time.Second)); err != nil {
		return
	}

	reader := bufio.NewReader(conn)
	authReq, err := socks5.ReadAuthRequest(reader)
	if err != nil {
		return
	}
	noAuthAccepted := false
	for _, m := range authReq.Methods {
		if m == socks5.AuthTypeNotRequired {
			noAuthAccepted = true
			break
		}
	}
	if !noAuthAccepted {
		_ = socks5.WriteAuthResponse(conn, socks5.AuthResponse{Method: socks5.AuthTypeNoAcceptedMethods})
		return
	}
	if err := socks5.WriteAuthResponse(conn, socks5.AuthResponse{Method: socks5.AuthTypeNotRequired}); err != nil {
		return
	}

	req, err := socks5.ReadRequest(reader)
	if err != nil {
		return
	}
	zeroBind := metadata.Socksaddr{Addr: netip.IPv4Unspecified()}
	if req.Command != socks5.CommandConnect {
		_ = socks5.WriteResponse(conn, socks5.Response{ReplyCode: socks5.ReplyCodeUnsupported, Bind: zeroBind})
		return
	}

	dialCtx, dialCancel := context.WithTimeout(s.ctx, 15*time.Second)
	upstream, err := dialFn(dialCtx, "tcp", req.Destination)
	dialCancel()
	if err != nil {
		code := socks5.ReplyCodeForError(err)
		if code == socks5.ReplyCodeSuccess {
			code = socks5.ReplyCodeFailure
		}
		_ = socks5.WriteResponse(conn, socks5.Response{ReplyCode: code, Bind: zeroBind})
		return
	}
	defer upstream.Close()

	if err := socks5.WriteResponse(conn, socks5.Response{ReplyCode: socks5.ReplyCodeSuccess, Bind: zeroBind}); err != nil {
		return
	}
	if err := conn.SetDeadline(time.Time{}); err != nil {
		return
	}

	stopWatch := make(chan struct{})
	defer close(stopWatch)
	go func() {
		select {
		case <-s.ctx.Done():
			_ = conn.Close()
			_ = upstream.Close()
		case <-stopWatch:
		}
	}()

	var wg sync.WaitGroup
	wg.Add(2)
	go func() {
		defer wg.Done()
		// Must copy from reader so buffered bytes read past the SOCKS5 request are preserved.
		_, _ = io.Copy(upstream, reader)
		if cw, ok := upstream.(interface{ CloseWrite() error }); ok {
			_ = cw.CloseWrite()
		} else {
			_ = upstream.Close()
		}
	}()
	go func() {
		defer wg.Done()
		_, _ = io.Copy(conn, upstream)
		_ = conn.CloseWrite()
	}()
	wg.Wait()
}
