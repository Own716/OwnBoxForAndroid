package io.nekohasekai.sagernet.fmt.http

import io.nekohasekai.sagernet.ktx.SubscriptionFoundException
import io.nekohasekai.sagernet.ktx.parseProxies
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpLinkParseTest {
    @Test fun httpProxyWithOnlySniParsesAsHttpBean() = runBlocking {
        val link = "https://proxy.example.com:8443/?sni=cdn.example.com#Node1"
        val single = parseProxies(link)
        assertEquals(1, single.size)
        val singleBean = single[0] as HttpBean
        assertEquals("proxy.example.com", singleBean.serverAddress)
        assertEquals(8443, singleBean.serverPort)
        assertEquals("cdn.example.com", singleBean.sni)
        assertEquals("Node1", singleBean.name)

        val multi = parseProxies("$link\nhttp://127.0.0.1:8166/url=https%3A%2F%2Fsub.example.com&hwid=1&ua=Happ%2F4.13.0")
        assertEquals(1, multi.size)
        assertTrue(multi[0] is HttpBean)
    }

    @Test fun subscriptionUrlsRemainClassifiedAsSubscriptions() = runBlocking {
        for (subUrl in listOf(
            "http://127.0.0.1:8166/url=https%3A%2F%2Fsub.example.com&hwid=1&ua=Happ%2F4.13.0",
            "https://sub.example.com/?token=abc",
            "https://proxy.example.com:8443/?sni=cdn.example.com&token=abc",
        )) {
            val thrown = runCatching { parseProxies(subUrl) }.exceptionOrNull()
            assertTrue("expected SubscriptionFoundException for $subUrl, got $thrown", thrown is SubscriptionFoundException)
            val inList = parseProxies("$subUrl\nhttps://proxy.example.com:8443/?sni=cdn.example.com#Ok")
            assertEquals(1, inList.size)
            assertEquals("Ok", (inList[0] as HttpBean).name)
        }
    }
}
