package libcore

import (
	"fmt"
	"libcore/device"
	"os"
	"path/filepath"
	"runtime/debug"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"
	_ "unsafe"

	"log"

	"github.com/sagernet/sing-box/option"
	"golang.org/x/sys/unix"
)

var (
	assetsExtractMu        sync.Mutex
	assetsExtractOnce      sync.Once
	assetsExtractDone      atomic.Bool
	assetsExtractNotify    = make(chan struct{})
	assetsExtractScheduled atomic.Bool
)

func markAssetsExtractionDone() {
	assetsExtractDone.Store(true)
	assetsExtractOnce.Do(func() {
		close(assetsExtractNotify)
	})
}

func waitAssetsExtraction(timeout time.Duration) {
	if !assetsExtractScheduled.Load() || assetsExtractDone.Load() {
		return
	}
	timer := time.NewTimer(timeout)
	defer timer.Stop()
	select {
	case <-assetsExtractNotify:
	case <-timer.C:
	}
}

var (
	resourcePaths      []string
	protectSocketPath  string
	boxProxySocketPath string
)

func GetProtectSocketPath() string {
	if protectSocketPath != "" {
		return protectSocketPath
	}
	return "protect_path"
}

func GetBoxProxySocketPath() string {
	return boxProxySocketPath
}

func NekoLogPrintln(s string) {
	log.Println(s)
}

func NekoLogClear() {
	platformLog.Truncate()
}

var trimInProgress atomic.Bool

func ForceGc() {
	// FreeOSMemory already runs a full GC. Coalesce overlapping trim requests
	// from Android and test instances without changing the runtime limits.
	if !trimInProgress.CompareAndSwap(false, true) {
		return
	}
	go func() {
		defer trimInProgress.Store(false)
		debug.FreeOSMemory()
	}()
}

func InitCore(process, cachePath, internalAssets, externalAssets string,
	maxLogSizeKb int32, logEnable bool,
	if1 NB4AInterface, if2 BoxPlatformInterface, if3 LocalDNSTransport,
) {
	defer device.DeferPanicToError("InitCore", func(err error) { log.Println(err) })
	isBgProcess = strings.HasSuffix(process, ":bg")

	// Apply memory profile based on user preference flag file written by Android before initCore.
	// File noBackup/perf_mode exists → high-performance mode; absent → extreme low-memory mode.
	// This avoids needing a new JNI binding for runtime memory tuning.
	tmp := filepath.Join(cachePath, "../no_backup")
	os.MkdirAll(tmp, 0755)
	os.Chdir(tmp)
	protectSocketPath = filepath.Join(tmp, "protect_path")
	boxProxySocketPath = filepath.Join(tmp, "box_proxy_path")

	memLimitFile := filepath.Join(tmp, "mem_limit_mb")
	if data, err := os.ReadFile(memLimitFile); err == nil {
		atomic.StoreInt64(&balancedMemoryLimitBytes, parseMemoryLimitMiB(string(data))*1024*1024)
	} else {
		atomic.StoreInt64(&balancedMemoryLimitBytes, defaultBalancedMemoryLimitMiB*1024*1024)
	}

	perfModeFile := filepath.Join(tmp, "perf_mode")
	if _, err := os.Stat(perfModeFile); err == nil {
		SetMemoryProfile(true)
	} else {
		SetMemoryProfile(false)
	}

	intfNB4A = if1
	intfBox = if2
	useProcfs = intfBox.UseProcFS()
	gLocalDNSTransport = newPlatformTransport(if3, "", option.LocalDNSServerOptions{})

	// sing-box fs
	resourcePaths = append(resourcePaths, externalAssets)
	externalAssetsPath = externalAssets
	internalAssetsPath = internalAssets

	// Set up log
	if maxLogSizeKb < 50 {
		maxLogSizeKb = 50
	}
	setupLog(int(maxLogSizeKb)*1024, filepath.Join(cachePath, "neko.log"), isBgProcess, !logEnable)

	// Set up some component
	if isBgProcess {
		assetsExtractScheduled.Store(true)
	}
	go func() {
		defer device.DeferPanicToError("InitCore-go", func(err error) { log.Println(err) })
		device.GoDebug(process)

		// certs
		pem, err := os.ReadFile(externalAssetsPath + "ca.pem")
		if err == nil {
			updateRootCACerts(pem)
		}

		// bg
		if isBgProcess {
			extractAssets()
		}
	}()
}

func sendFdToProtect(fd int, path string) error {
	socketFd, err := unix.Socket(unix.AF_UNIX, unix.SOCK_STREAM|unix.SOCK_CLOEXEC, 0)
	if err != nil {
		return fmt.Errorf("failed to create unix socket: %w", err)
	}
	defer unix.Close(socketFd)

	var timeout unix.Timeval
	timeout.Sec = 2
	timeout.Usec = 0

	for _, opt := range []int{unix.SO_RCVTIMEO, unix.SO_SNDTIMEO} {
		if err := unix.SetsockoptTimeval(socketFd, unix.SOL_SOCKET, opt, &timeout); err != nil {
			return fmt.Errorf("protect socket deadline: %w", err)
		}
	}

	err = unix.Connect(socketFd, &unix.SockaddrUnix{Name: path})
	if err != nil {
		return fmt.Errorf("failed to connect: %w", err)
	}

	err = unix.Sendmsg(socketFd, []byte{1}, unix.UnixRights(fd), nil, 0)
	if err != nil {
		return fmt.Errorf("failed to send: %w", err)
	}

	dummy := []byte{0}
	n, err := unix.Read(socketFd, dummy)
	if err != nil {
		return fmt.Errorf("failed to receive: %w", err)
	}
	if n != 1 || dummy[0] != 1 {
		return fmt.Errorf("VPN protection not acknowledged")
	}
	return nil
}

const (
	defaultBalancedMemoryLimitMiB int64 = 384
	minBalancedMemoryLimitMiB     int64 = 96
	maxBalancedMemoryLimitMiB     int64 = 768
)

var balancedMemoryLimitBytes int64 = defaultBalancedMemoryLimitMiB * 1024 * 1024

func parseMemoryLimitMiB(raw string) int64 {
	v, err := strconv.ParseInt(strings.TrimSpace(raw), 10, 64)
	if err != nil || v <= 0 {
		return defaultBalancedMemoryLimitMiB
	}
	if v < minBalancedMemoryLimitMiB {
		return minBalancedMemoryLimitMiB
	}
	if v > maxBalancedMemoryLimitMiB {
		return maxBalancedMemoryLimitMiB
	}
	return v
}

// SetMemoryProfile dynamically switches the Go runtime GC profile.
// Called from Android at VPN service start based on user's "性能优先模式" toggle.
//   - performancePriority=false (default): balanced low-power mode — GOGC=100, soft limit=512MB.
//     Provides ample headroom for high-throughput streaming and downloads without GC mutator assist throttling.
//   - performancePriority=true: high-performance mode — GOGC=100, no memory limit.
//     Maximises throughput for power users at the cost of higher background RAM.
//
// NOTE: interrupt_exist_connections and tolerance for leastPing are NOT affected by this switch.

func SetMemoryProfile(performancePriority bool) {
	if performancePriority {
		// High-perf: let Go runtime grow freely (same as upstream default)
		debug.SetGCPercent(100)
		debug.SetMemoryLimit(-1) // -1 = math.MaxInt64, disables the soft limit
	} else {
		// Balanced mode: adapt soft limit to device RAM via mem_limit_mb (default 256 MiB)
		// to mitigate Android 17 MemoryLimiter:AnonSwap and low-RAM Android 9 kills.
		limit := atomic.LoadInt64(&balancedMemoryLimitBytes)
		if limit <= 0 {
			limit = defaultBalancedMemoryLimitMiB * 1024 * 1024
		}
		debug.SetGCPercent(100)
		debug.SetMemoryLimit(limit)
	}
}
