package urltest

import (
	"context"
	"io"
	"net"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing/common/buf"
	"github.com/sagernet/sing/common/bufio"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
)

const DefaultFirstByteStallTimeout = 8 * time.Second

// ResetFailedOutbound flushes idle pools and transport sessions on a failing member outbound
// without recursively broadcasting into container outbound groups.
func ResetFailedOutbound(ctx context.Context, ob adapter.Outbound) {
	if ob == nil {
		return
	}
	if keeper, ok := ob.(adapter.IdleConnectionKeeper); ok {
		keeper.CloseIdleConnections()
	}
	if _, isGroup := ob.(adapter.OutboundGroup); !isGroup && ob.Type() != "autoselect" {
		if listener, ok := ob.(adapter.InterfaceUpdateListener); ok {
			if ctx == nil {
				ctx = context.Background()
			}
			listener.InterfaceUpdated(ctx)
		}
	}
}

// PassiveConn intercepts initial Write/Read traffic to capture TTFB, unanswered failures,
// and first-byte blackhole stalls, releasing zero-copy fast paths once a response arrives.
type PassiveConn struct {
	conn              net.Conn
	ext               N.ExtendedConn
	onSuccess         func(ttfb time.Duration)
	onFail            func()
	onStall           func()
	onActivity        func(n int)
	stallTimeout      time.Duration
	nowFn             func() time.Time
	written           atomic.Bool
	responded         atomic.Bool
	closed            atomic.Bool
	reported          atomic.Bool
	stalled           atomic.Bool
	firstWriteNs      atomic.Int64
	lastUplinkResetNs atomic.Int64
	stallMu           sync.Mutex
	stallTimer        *time.Timer
}

func NewPassiveConn(
	conn net.Conn,
	onSuccess func(time.Duration),
	onFail func(),
	onStall func(),
	stallTimeout time.Duration,
	nowFn func() time.Time,
) *PassiveConn {
	if nowFn == nil {
		nowFn = time.Now
	}
	return &PassiveConn{
		conn:         conn,
		ext:          bufio.NewExtendedConn(conn),
		onSuccess:    onSuccess,
		onFail:       onFail,
		onStall:      onStall,
		stallTimeout: stallTimeout,
		nowFn:        nowFn,
	}
}

// SetOnActivity registers a callback invoked with byte counts of confirmed bidirectional data flow.
func (c *PassiveConn) SetOnActivity(fn func(n int)) {
	if c != nil {
		c.onActivity = fn
	}
}

func (c *PassiveConn) armStallTimer() {
	if c.onStall == nil || c.stallTimeout <= 0 || c.closed.Load() || c.responded.Load() {
		return
	}
	c.stallMu.Lock()
	defer c.stallMu.Unlock()
	if c.closed.Load() || c.responded.Load() || c.stallTimer != nil {
		return
	}
	c.stallTimer = time.AfterFunc(c.stallTimeout, func() {
		if c.responded.Load() || c.closed.Load() {
			return
		}
		if c.stalled.CompareAndSwap(false, true) && c.onStall != nil {
			c.onStall()
		}
	})
}

func (c *PassiveConn) resetStallTimer() {
	if c.onStall == nil || c.stallTimeout <= 0 || c.closed.Load() || c.responded.Load() {
		return
	}
	c.stallMu.Lock()
	if !c.closed.Load() && !c.responded.Load() && c.stallTimer != nil {
		c.stallTimer.Reset(c.stallTimeout)
	}
	c.stallMu.Unlock()
}

func (c *PassiveConn) stopStallTimer() {
	c.stallMu.Lock()
	timer := c.stallTimer
	c.stallTimer = nil
	c.stallMu.Unlock()
	if timer != nil {
		timer.Stop()
	}
}

func (c *PassiveConn) recordUplink(n int) {
	if n <= 0 {
		return
	}
	nowNs := c.nowFn().UnixNano()
	if c.written.CompareAndSwap(false, true) {
		c.firstWriteNs.CompareAndSwap(0, nowNs)
		c.lastUplinkResetNs.Store(nowNs)
		c.armStallTimer()
		return
	}
	if c.responded.Load() {
		if c.onActivity != nil {
			c.onActivity(n)
		}
		return
	}
	if !c.closed.Load() && c.stallTimeout > 0 {
		step := int64(c.stallTimeout / 4)
		minStep := int64(5 * time.Millisecond)
		if step < minStep {
			step = minStep
		}
		prev := c.lastUplinkResetNs.Load()
		if nowNs-prev >= step && c.lastUplinkResetNs.CompareAndSwap(prev, nowNs) {
			c.resetStallTimer()
		}
	}
}

func (c *PassiveConn) recordDownlink(n int, err error) {
	if n > 0 {
		if c.responded.CompareAndSwap(false, true) {
			c.stopStallTimer()
			var ttfb time.Duration
			if fw := c.firstWriteNs.Load(); fw > 0 {
				ttfb = time.Duration(c.nowFn().UnixNano() - fw)
				if ttfb < 0 {
					ttfb = 0
				}
			}
			if c.reported.CompareAndSwap(false, true) && c.onSuccess != nil {
				c.onSuccess(ttfb)
			}
		}
		if c.onActivity != nil {
			c.onActivity(n)
		}
	} else if err != nil && c.written.Load() && !c.responded.Load() {
		c.stopStallTimer()
		c.reportFailureOnce()
	}
}

func (c *PassiveConn) Read(b []byte) (int, error) {
	n, err := c.conn.Read(b)
	c.recordDownlink(n, err)
	return n, err
}

func (c *PassiveConn) Write(b []byte) (int, error) {
	if len(b) > 0 {
		c.recordUplink(len(b))
	}
	return c.conn.Write(b)
}

func (c *PassiveConn) ReadBuffer(buffer *buf.Buffer) error {
	err := c.ext.ReadBuffer(buffer)
	n := 0
	if buffer != nil {
		n = buffer.Len()
	}
	c.recordDownlink(n, err)
	return err
}

func (c *PassiveConn) WriteBuffer(buffer *buf.Buffer) error {
	if buffer != nil && buffer.Len() > 0 {
		c.recordUplink(buffer.Len())
	}
	return c.ext.WriteBuffer(buffer)
}

func (c *PassiveConn) CreateReadWaiter() (N.ReadWaiter, bool) {
	waiter, ok := bufio.CreateReadWaiter(c.conn)
	if !ok {
		return nil, false
	}
	return &passiveReadWaiter{
		ReadWaiter: waiter,
		passive:    c,
	}, true
}

func (c *PassiveConn) CreateVectorisedWriter() (N.VectorisedWriter, bool) {
	writer, ok := bufio.CreateVectorisedWriter(c.conn)
	if !ok {
		return nil, false
	}
	return &passiveVectorisedWriter{
		VectorisedWriter: writer,
		passive:          c,
	}, true
}

type passiveReadWaiter struct {
	N.ReadWaiter
	passive *PassiveConn
}

func (w *passiveReadWaiter) WaitReadBuffer() (*buf.Buffer, error) {
	buffer, err := w.ReadWaiter.WaitReadBuffer()
	n := 0
	if buffer != nil {
		n = buffer.Len()
	}
	w.passive.recordDownlink(n, err)
	return buffer, err
}

type passiveVectorisedWriter struct {
	N.VectorisedWriter
	passive *PassiveConn
}

func (w *passiveVectorisedWriter) WriteVectorised(buffers []*buf.Buffer) error {
	if total := buf.LenMulti(buffers); total > 0 {
		w.passive.recordUplink(total)
	}
	return w.VectorisedWriter.WriteVectorised(buffers)
}

func (c *PassiveConn) Close() error {
	c.closed.Store(true)
	c.stopStallTimer()
	if c.written.Load() && !c.responded.Load() {
		c.reportFailureOnce()
	}
	return c.conn.Close()
}

func (c *PassiveConn) reportFailureOnce() {
	if c.reported.CompareAndSwap(false, true) && c.onFail != nil {
		c.onFail()
	}
}

func (c *PassiveConn) LocalAddr() net.Addr                { return c.conn.LocalAddr() }
func (c *PassiveConn) RemoteAddr() net.Addr               { return c.conn.RemoteAddr() }
func (c *PassiveConn) SetDeadline(t time.Time) error      { return c.conn.SetDeadline(t) }
func (c *PassiveConn) SetReadDeadline(t time.Time) error  { return c.conn.SetReadDeadline(t) }
func (c *PassiveConn) SetWriteDeadline(t time.Time) error { return c.conn.SetWriteDeadline(t) }
func (c *PassiveConn) Upstream() any                      { return c.conn }
func (c *PassiveConn) ReaderReplaceable() bool            { return c.responded.Load() }
func (c *PassiveConn) WriterReplaceable() bool            { return c.written.Load() && c.responded.Load() }

func (c *PassiveConn) SyscallConn() (syscall.RawConn, error) {
	syscallConn, isSyscallConn := c.conn.(syscall.Conn)
	if !isSyscallConn {
		return nil, syscall.EINVAL
	}
	return syscallConn.SyscallConn()
}

// PassivePacketConn mirrors PassiveConn monitoring for UDP packet connections
// while preserving sing N.NetPacketConn ReadPacket/WritePacket zero-copy support.
type PassivePacketConn struct {
	N.NetPacketConn
	origConn     net.PacketConn
	onSuccess    func(ttfb time.Duration)
	onFail       func()
	onStall      func()
	onActivity   func(n int)
	stallTimeout time.Duration
	nowFn        func() time.Time
	written      atomic.Bool
	responded    atomic.Bool
	closed       atomic.Bool
	reported     atomic.Bool
	stalled      atomic.Bool
	firstWriteNs atomic.Int64
	stallMu      sync.Mutex
	stallTimer   *time.Timer
}

func NewPassivePacketConn(
	conn net.PacketConn,
	onSuccess func(time.Duration),
	onFail func(),
	onStall func(),
	stallTimeout time.Duration,
	nowFn func() time.Time,
) *PassivePacketConn {
	if nowFn == nil {
		nowFn = time.Now
	}
	return &PassivePacketConn{
		NetPacketConn: bufio.NewPacketConn(conn),
		origConn:      conn,
		onSuccess:     onSuccess,
		onFail:        onFail,
		onStall:       onStall,
		stallTimeout:  stallTimeout,
		nowFn:         nowFn,
	}
}

func (c *PassivePacketConn) armStallTimer() {
	if c.onStall == nil || c.stallTimeout <= 0 || c.closed.Load() || c.responded.Load() {
		return
	}
	c.stallMu.Lock()
	defer c.stallMu.Unlock()
	if c.closed.Load() || c.responded.Load() || c.stallTimer != nil {
		return
	}
	c.stallTimer = time.AfterFunc(c.stallTimeout, func() {
		if c.responded.Load() || c.closed.Load() {
			return
		}
		if c.stalled.CompareAndSwap(false, true) && c.onStall != nil {
			c.onStall()
		}
	})
}

func (c *PassivePacketConn) stopStallTimer() {
	c.stallMu.Lock()
	timer := c.stallTimer
	c.stallTimer = nil
	c.stallMu.Unlock()
	if timer != nil {
		timer.Stop()
	}
}

// SetOnActivity registers a callback invoked with byte counts of confirmed bidirectional packet flow.
func (c *PassivePacketConn) SetOnActivity(fn func(n int)) {
	if c != nil {
		c.onActivity = fn
	}
}

func (c *PassivePacketConn) recordDownlink(n int) {
	if n <= 0 {
		return
	}
	if c.responded.CompareAndSwap(false, true) {
		c.stopStallTimer()
		var ttfb time.Duration
		if fw := c.firstWriteNs.Load(); fw > 0 {
			ttfb = time.Duration(c.nowFn().UnixNano() - fw)
			if ttfb < 0 {
				ttfb = 0
			}
		}
		if c.reported.CompareAndSwap(false, true) && c.onSuccess != nil {
			c.onSuccess(ttfb)
		}
	}
	if c.onActivity != nil {
		c.onActivity(n)
	}
}

func (c *PassivePacketConn) recordUplink(n int) {
	if n <= 0 {
		return
	}
	if c.written.CompareAndSwap(false, true) {
		c.firstWriteNs.CompareAndSwap(0, c.nowFn().UnixNano())
		c.armStallTimer()
		return
	}
	if c.responded.Load() && c.onActivity != nil {
		c.onActivity(n)
	}
}

func (c *PassivePacketConn) ReadFrom(p []byte) (int, net.Addr, error) {
	n, addr, err := c.NetPacketConn.ReadFrom(p)
	if n > 0 {
		c.recordDownlink(n)
	} else if err != nil && c.written.Load() && !c.responded.Load() {
		c.stopStallTimer()
	}
	return n, addr, err
}

func (c *PassivePacketConn) WriteTo(p []byte, addr net.Addr) (int, error) {
	if len(p) > 0 {
		c.recordUplink(len(p))
	}
	return c.NetPacketConn.WriteTo(p, addr)
}

func (c *PassivePacketConn) ReadPacket(buffer *buf.Buffer) (M.Socksaddr, error) {
	dest, err := c.NetPacketConn.ReadPacket(buffer)
	if err == nil && buffer != nil && buffer.Len() > 0 {
		c.recordDownlink(buffer.Len())
	} else if err != nil && c.written.Load() && !c.responded.Load() {
		c.stopStallTimer()
	}
	return dest, err
}

func (c *PassivePacketConn) WritePacket(buffer *buf.Buffer, destination M.Socksaddr) error {
	if buffer != nil && buffer.Len() > 0 {
		c.recordUplink(buffer.Len())
	}
	return c.NetPacketConn.WritePacket(buffer, destination)
}

func (c *PassivePacketConn) Close() error {
	c.closed.Store(true)
	c.stopStallTimer()
	if c.written.Load() && !c.responded.Load() && c.reported.CompareAndSwap(false, true) && c.onFail != nil {
		c.onFail()
	}
	return c.NetPacketConn.Close()
}

func (c *PassivePacketConn) Upstream() any           { return c.origConn }
func (c *PassivePacketConn) ReaderReplaceable() bool { return c.responded.Load() }
func (c *PassivePacketConn) WriterReplaceable() bool { return c.written.Load() && c.responded.Load() }

func (c *PassivePacketConn) SyscallConn() (syscall.RawConn, error) {
	syscallConn, isSyscallConn := c.origConn.(syscall.Conn)
	if !isSyscallConn {
		return nil, syscall.EINVAL
	}
	return syscallConn.SyscallConn()
}
