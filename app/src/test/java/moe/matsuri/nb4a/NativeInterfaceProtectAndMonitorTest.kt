package moe.matsuri.nb4a

import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.OwnBoxVpnLease
import libcore.InterfaceUpdateListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

class NativeInterfaceProtectAndMonitorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun shouldSkipProtectAllowsIdleMainProcessEvenWhenStalePersistedFlagIsTrue() {
        assertTrue(
            shouldSkipProtect(
                isBgProcess = false,
                hasActiveVpnService = false,
                serviceMode = Key.MODE_VPN,
                serviceState = BaseService.State.Stopped,
                liveServiceState = BaseService.State.Stopped,
                vpnLeaseHeld = false,
                serviceConnectedPersisted = true,
            )
        )
        assertTrue(
            shouldSkipProtect(
                isBgProcess = false,
                hasActiveVpnService = false,
                serviceMode = Key.MODE_VPN,
                serviceState = BaseService.State.Idle,
                liveServiceState = BaseService.State.Stopped,
                vpnLeaseHeld = false,
                serviceConnectedPersisted = false,
            )
        )
        assertTrue(
            shouldSkipProtect(
                isBgProcess = false,
                hasActiveVpnService = false,
                serviceMode = Key.MODE_VPN,
                serviceState = BaseService.State.Suspended,
                liveServiceState = BaseService.State.Suspended,
                vpnLeaseHeld = false,
                serviceConnectedPersisted = false,
            )
        )
    }

    @Test
    fun shouldSkipProtectRespectsProxyModeAndFailClosedConditions() {
        assertTrue(
            shouldSkipProtect(
                isBgProcess = false,
                hasActiveVpnService = false,
                serviceMode = Key.MODE_PROXY,
                serviceState = BaseService.State.Connected,
                liveServiceState = BaseService.State.Connected,
                vpnLeaseHeld = true,
                serviceConnectedPersisted = true,
            )
        )
        assertFalse(
            shouldSkipProtect(
                isBgProcess = false,
                hasActiveVpnService = true,
                serviceMode = Key.MODE_PROXY,
                serviceState = BaseService.State.Connected,
                liveServiceState = BaseService.State.Connected,
                vpnLeaseHeld = false,
                serviceConnectedPersisted = true,
            )
        )
        assertFalse(
            shouldSkipProtect(
                isBgProcess = false,
                hasActiveVpnService = false,
                serviceMode = Key.MODE_VPN,
                serviceState = BaseService.State.Idle,
                liveServiceState = BaseService.State.Stopped,
                vpnLeaseHeld = true,
                serviceConnectedPersisted = false,
            )
        )
        for (activeState in listOf(
            BaseService.State.Connecting,
            BaseService.State.Connected,
            BaseService.State.Stopping,
        )) {
            assertFalse(
                "Expected fail-closed for state=$activeState",
                shouldSkipProtect(
                    isBgProcess = false,
                    hasActiveVpnService = false,
                    serviceMode = Key.MODE_VPN,
                    serviceState = activeState,
                    liveServiceState = BaseService.State.Stopped,
                    vpnLeaseHeld = false,
                    serviceConnectedPersisted = false,
                )
            )
        }
        assertTrue(
            shouldSkipProtect(
                isBgProcess = false,
                hasActiveVpnService = false,
                serviceMode = Key.MODE_VPN,
                serviceState = BaseService.State.Stopped,
                liveServiceState = BaseService.State.Stopped,
                vpnLeaseHeld = null,
                serviceConnectedPersisted = false,
            )
        )
        assertFalse(
            shouldSkipProtect(
                isBgProcess = false,
                hasActiveVpnService = false,
                serviceMode = Key.MODE_VPN,
                serviceState = BaseService.State.Stopped,
                liveServiceState = BaseService.State.Stopped,
                vpnLeaseHeld = null,
                serviceConnectedPersisted = true,
            )
        )
    }

    @Test
    fun shouldSkipProtectHandlesBgProcess() {
        assertTrue(
            shouldSkipProtect(
                isBgProcess = true,
                hasActiveVpnService = false,
                serviceMode = Key.MODE_VPN,
                serviceState = BaseService.State.Stopped,
                liveServiceState = BaseService.State.Stopped,
                vpnLeaseHeld = false,
                serviceConnectedPersisted = false,
            )
        )
        assertFalse(
            shouldSkipProtect(
                isBgProcess = true,
                hasActiveVpnService = true,
                serviceMode = Key.MODE_VPN,
                serviceState = BaseService.State.Stopped,
                liveServiceState = BaseService.State.Stopped,
                vpnLeaseHeld = false,
                serviceConnectedPersisted = false,
            )
        )
        assertFalse(
            shouldSkipProtect(
                isBgProcess = true,
                hasActiveVpnService = false,
                serviceMode = Key.MODE_VPN,
                serviceState = BaseService.State.Stopped,
                liveServiceState = BaseService.State.Stopped,
                vpnLeaseHeld = true,
                serviceConnectedPersisted = false,
            )
        )
        assertFalse(
            shouldSkipProtect(
                isBgProcess = true,
                hasActiveVpnService = false,
                serviceMode = Key.MODE_VPN,
                serviceState = BaseService.State.Stopped,
                liveServiceState = BaseService.State.Stopping,
                vpnLeaseHeld = false,
                serviceConnectedPersisted = false,
            )
        )
    }

    @Test
    fun ownBoxVpnLeaseSameProcessLifecycle() {
        val lockFile = File(tempFolder.root, OwnBoxVpnLease.LOCK_FILE_NAME)
        OwnBoxVpnLease.release()
        try {
            assertEquals(false, OwnBoxVpnLease.isHeld(lockFile))
            assertFalse(OwnBoxVpnLease.isHeldInCurrentProcess())

            assertTrue(OwnBoxVpnLease.acquire(lockFile))
            assertTrue(OwnBoxVpnLease.isHeldInCurrentProcess())
            assertEquals(true, OwnBoxVpnLease.isHeld(lockFile))

            assertTrue(OwnBoxVpnLease.acquire(lockFile))
            assertTrue(OwnBoxVpnLease.isHeldInCurrentProcess())
            assertEquals(true, OwnBoxVpnLease.isHeld(lockFile))

            OwnBoxVpnLease.release()
            assertFalse(OwnBoxVpnLease.isHeldInCurrentProcess())
            assertEquals(false, OwnBoxVpnLease.isHeld(lockFile))
        } finally {
            OwnBoxVpnLease.release()
        }
    }

    @Test
    fun ownBoxVpnLeaseDetectsCrossProcessLockAndReleasesOnCrash() {
        val lockFile = File(tempFolder.root, "cross_process_vpn_tun.lock")
        val javaBin = File(System.getProperty("java.home"), "bin/java").absolutePath
        val classpath = System.getProperty("java.class.path")
        val process = ProcessBuilder(
            javaBin,
            "-cp",
            classpath,
            OwnBoxVpnLeaseChildMain::class.java.name,
            lockFile.absolutePath,
        ).start()

        try {
            val reader = BufferedReader(InputStreamReader(process.inputStream))
            val line = reader.readLine()
            assertEquals("LOCKED", line)
            assertEquals(true, OwnBoxVpnLease.isHeld(lockFile))

            // Simulate :bg OOM / SIGKILL crash without running release().
            process.destroyForcibly()
            assertTrue(process.waitFor(5, TimeUnit.SECONDS))
            assertEquals(false, OwnBoxVpnLease.isHeld(lockFile))
        } finally {
            if (process.isAlive) {
                process.destroyForcibly()
                process.waitFor(5, TimeUnit.SECONDS)
            }
        }
    }

    @Test
    fun interfaceMonitorRegistryUnregistersAcrossDistinctProxyInstances() {
        val proxy1 = object : InterfaceUpdateListener {
            override fun monitorId(): Long = 42L
            override fun updateDefaultInterface(interfaceName: String?, interfaceIndex: Int) = Unit
        }
        val proxy2 = object : InterfaceUpdateListener {
            override fun monitorId(): Long = 42L
            override fun updateDefaultInterface(interfaceName: String?, interfaceIndex: Int) = Unit
        }
        assertNotSame(proxy1, proxy2)
        assertFalse(proxy1 == proxy2)

        val registry = InterfaceMonitorRegistry()
        val listeners = mutableMapOf<Any, Unit>()

        val (key1, state1) = registry.register(proxy1)
        listeners[key1] = Unit
        assertEquals(1, registry.activeCount())
        assertEquals(1, listeners.size)
        assertFalse(state1.closed)

        val key2 = registry.unregister(proxy2)
        assertEquals(key1, key2)
        assertEquals(0, registry.activeCount())
        assertTrue(state1.closed)

        listeners.remove(key2)
        assertEquals(0, listeners.size)
    }
}

object OwnBoxVpnLeaseChildMain {
    @JvmStatic
    fun main(args: Array<String>) {
        val lockFile = File(args[0])
        check(OwnBoxVpnLease.acquire(lockFile)) { "Failed to acquire lock in child process" }
        println("LOCKED")
        System.out.flush()
        // Wait until killed by parent.
        System.`in`.read()
    }
}
