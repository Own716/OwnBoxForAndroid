package io.nekohasekai.sagernet.bg.proto

import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.fmt.mieru.MieruBean
import io.nekohasekai.sagernet.fmt.naive.NaiveBean
import org.junit.Assert.*
import org.junit.Test

class ProbePolicyTest {
    @Test fun allowSingleUrlProbeWithinBudget() {
        assertEquals(5000L, urlTestBudgetMillis(3000, false))
        assertEquals(6000L, urlTestBudgetMillis(4000, false))
        assertEquals(6000L, urlTestBudgetMillis(0, false))
        assertEquals(3000L, urlTestBudgetMillis(500, false))
        assertEquals(13000L, urlTestBudgetMillis(3000, true))
    }

    @Test fun onlyProbeRealTcpEndpoints() {
        for (type in listOf(ProxyEntity.TYPE_BALANCER, ProxyEntity.TYPE_CHAIN, ProxyEntity.TYPE_CONFIG,
                ProxyEntity.TYPE_WG, ProxyEntity.TYPE_HYSTERIA, ProxyEntity.TYPE_TUIC, ProxyEntity.TYPE_JUICITY)) {
            assertFalse(supportsTcpPing(ProxyEntity(type = type)))
        }
        assertTrue(supportsTcpPing(ProxyEntity(type = ProxyEntity.TYPE_ANYTLS)))
        val mieru = ProxyEntity(type = ProxyEntity.TYPE_MIERU, mieruBean = MieruBean().apply { protocol = "UDP" })
        assertFalse(supportsTcpPing(mieru))
        mieru.mieruBean!!.protocol = "TCP"
        assertTrue(supportsTcpPing(mieru))
        val naiveQuic = ProxyEntity(type = ProxyEntity.TYPE_NAIVE, naiveBean = NaiveBean().apply { proto = "quic" })
        assertFalse(supportsTcpPing(naiveQuic))
    }

    @Test fun urlTestPreservesConcurrencyClosesBeforeResumeAndSkipsCarrierDnsPreResolve() {
        fun repoFile(relative: String) = sequenceOf(java.io.File(relative), java.io.File("..", relative))
            .firstOrNull { it.exists() } ?: java.io.File(relative)

        val configBuilder = repoFile("app/src/main/java/io/nekohasekai/sagernet/fmt/ConfigBuilder.kt").readText()
        assertFalse(
            "forTest must not run bypassed carrier-DNS pre-resolution via NodeCountryResolver.resolveHostPublicIps",
            configBuilder.contains("NodeCountryResolver.resolveHostPublicIps")
        )

        val testInstance = repoFile("app/src/main/java/io/nekohasekai/sagernet/bg/proto/TestInstance.kt").readText()
        val closeIdx = testInstance.indexOf("runCatching { close() }")
        val resumeIdx = testInstance.indexOf("c.resumeOnce(resultLatency)")
        val failIdx = testInstance.indexOf("c.failOnce(resultError)")
        assertTrue(closeIdx > 0 && resumeIdx > closeIdx && failIdx > closeIdx)

        val fragment = repoFile("app/src/main/java/io/nekohasekai/sagernet/ui/ConfigurationFragment.kt").readText()
        assertTrue(fragment.contains("val concurrency = DataStore.connectionTestConcurrent.coerceAtLeast(1)"))
        assertFalse(fragment.contains("if (retry) minOf(concurrency"))
        assertFalse(fragment.contains("if (retry) 1 else concurrency"))
    }
}
