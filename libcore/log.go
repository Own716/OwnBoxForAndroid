package libcore

// neko_log（libneko）的自实现替代：
// 带大小截断的文件日志 writer，同时接管标准库 log 的输出。

import (
	"log"
	"os"
	"sync"
)

const logStatSyncEvery = 64

type fileLogWriter struct {
	access          sync.Mutex
	file            *os.File
	path            string
	maxSize         int64
	currentSize     int64
	writesSinceSync int
	disabled        bool
}

var platformLog = new(fileLogWriter)

// setupLog 初始化日志文件；truncateOnStart 时在原 inode 上清空旧日志。
// Android 的主进程和 :bg 进程会同时持有 neko.log。不能先 Remove 再 Open，
// 否则较早启动的进程仍会写入已取消链接的旧 inode，导出时只能看到后启动进程的日志。
func setupLog(maxSizeBytes int, path string, truncateOnStart bool, disabled bool) {
	flags := os.O_CREATE | os.O_APPEND | os.O_WRONLY
	if truncateOnStart {
		flags |= os.O_TRUNC
	}
	file, err := os.OpenFile(path, flags, 0644)
	if err != nil {
		_, _ = os.Stderr.WriteString("open log file failed: " + err.Error() + "\n")
		return
	}
	var size int64
	if !truncateOnStart {
		if info, statErr := file.Stat(); statErr == nil {
			size = info.Size()
		}
	}

	platformLog.access.Lock()
	oldFile := platformLog.file
	platformLog.maxSize = int64(maxSizeBytes)
	platformLog.path = path
	platformLog.disabled = disabled
	platformLog.file = file
	platformLog.currentSize = size
	platformLog.writesSinceSync = 0
	platformLog.access.Unlock()

	if oldFile != nil && oldFile != file {
		_ = oldFile.Close()
	}

	// 标准库 log 也写入同一文件
	log.SetOutput(platformLog)
	log.SetFlags(log.LstdFlags | log.LUTC)
}

func (w *fileLogWriter) Write(p []byte) (n int, err error) {
	w.access.Lock()
	defer w.access.Unlock()
	if w.disabled || w.file == nil {
		return len(p), nil
	}
	if w.maxSize > 0 {
		// 临近上限或定期写满一定次数时用 Stat() 同步真实文件大小，避免双进程清空日志后误删新日志
		if w.currentSize+int64(len(p)) > w.maxSize || w.writesSinceSync >= logStatSyncEvery {
			if info, statErr := w.file.Stat(); statErr == nil {
				w.currentSize = info.Size()
			}
			w.writesSinceSync = 0
		}
		if w.currentSize+int64(len(p)) > w.maxSize {
			_ = w.file.Truncate(0)
			_, _ = w.file.Seek(0, 0)
			w.currentSize = 0
			w.writesSinceSync = 0
		}
	}
	n, err = w.file.Write(p)
	if n > 0 {
		w.currentSize += int64(n)
		w.writesSinceSync++
	}
	return n, err
}

// Truncate 清空日志文件（对应原 neko_log.LogWriter.Truncate，供 NekoLogClear 调用）。
func (w *fileLogWriter) Truncate() {
	w.access.Lock()
	defer w.access.Unlock()
	if w.file == nil {
		return
	}
	_ = w.file.Truncate(0)
	_, _ = w.file.Seek(0, 0)
	w.currentSize = 0
	w.writesSinceSync = 0
}
