// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet.bg

import android.content.Context
import io.nekohasekai.sagernet.ktx.Logs
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException

/**
 * Cross-process OS file lock held by the `:bg` process while OwnBox's own TUN interface is active.
 *
 * The kernel releases this lock automatically if `:bg` dies (OOM/SIGKILL/crash), allowing the main
 * process to distinguish OwnBox's own VPN from unrelated system networks or third-party VPNs
 * without relying on `ConnectivityManager.allNetworks`.
 */
object OwnBoxVpnLease {

    internal const val LOCK_FILE_NAME = "vpn_tun.lock"

    private val guard = Any()

    @Volatile
    private var heldInCurrentProcess = false
    private var heldRaf: RandomAccessFile? = null
    private var heldChannel: FileChannel? = null
    private var heldLock: FileLock? = null

    fun lockFile(context: Context): File = File(context.noBackupFilesDir, LOCK_FILE_NAME)

    fun isHeldInCurrentProcess(): Boolean = heldInCurrentProcess

    fun acquire(context: Context): Boolean = acquire(lockFile(context))

    internal fun acquire(file: File): Boolean = synchronized(guard) {
        if (heldInCurrentProcess && heldLock?.isValid == true) {
            return@synchronized true
        }
        releaseLocked()
        try {
            file.parentFile?.mkdirs()
            val raf = RandomAccessFile(file, "rw")
            val channel = raf.channel
            val lock = channel.lock()
            heldRaf = raf
            heldChannel = channel
            heldLock = lock
            heldInCurrentProcess = true
            true
        } catch (error: Throwable) {
            Logs.w("OwnBoxVpnLease: failed to acquire lock ${file.absolutePath}", error)
            releaseLocked()
            false
        }
    }

    fun release() = synchronized(guard) {
        releaseLocked()
    }

    private fun releaseLocked() {
        heldInCurrentProcess = false
        val lock = heldLock
        val channel = heldChannel
        val raf = heldRaf
        heldLock = null
        heldChannel = null
        heldRaf = null
        runCatching { lock?.release() }
        runCatching { channel?.close() }
        runCatching { raf?.close() }
    }

    /**
     * Returns `true` if the lease is currently held, `false` if definitively free, or `null` if
     * probing failed unexpectedly.
     */
    fun isHeld(context: Context): Boolean? = isHeld(lockFile(context))

    internal fun isHeld(file: File): Boolean? = synchronized(guard) {
        // Never open and close a second descriptor on the same inode in a process holding the lock:
        // POSIX fcntl drops all process locks for an inode when any fd referring to it is closed.
        if (heldInCurrentProcess) {
            return@synchronized true
        }
        if (!file.exists()) {
            return@synchronized false
        }
        var raf: RandomAccessFile? = null
        var channel: FileChannel? = null
        var probeLock: FileLock? = null
        try {
            raf = RandomAccessFile(file, "r")
            channel = raf.channel
            probeLock = channel.tryLock(0L, Long.MAX_VALUE, true)
            probeLock == null
        } catch (_: OverlappingFileLockException) {
            true
        } catch (error: Throwable) {
            Logs.w("OwnBoxVpnLease: failed to probe lock ${file.absolutePath}", error)
            null
        } finally {
            runCatching { probeLock?.release() }
            runCatching { channel?.close() }
            runCatching { raf?.close() }
        }
    }
}
