package io.nekohasekai.sagernet.ui

import java.net.ServerSocket
import java.net.SocketException
import kotlin.concurrent.thread
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.*
import org.junit.Test

class WebdavRedirectTest {
    @Test fun onlyTheSameCollectionCanReceiveCredentials() {
        val url = "https://dav.example.org:8443/a%20b/OwnBox?x=1".toHttpUrl()
        assertEquals("/a%20b/OwnBox/", WebdavBackupPaths.directoryRedirect(url, "OwnBox/?x=1")?.encodedPath)
        for (unsafe in listOf(null, "", "/login", "/a%20b/OwnBox/?x=2", "/a%20b/OwnBox/?x=1#f",
            "https://other.example.org:8443/a%20b/OwnBox/?x=1", "https://dav.example.org/a%20b/OwnBox/?x=1",
            "http://dav.example.org:8443/a%20b/OwnBox/?x=1", "https://user@dav.example.org:8443/a%20b/OwnBox/?x=1")) {
            assertNull(unsafe, WebdavBackupPaths.directoryRedirect(url, unsafe))
        }
    }

    @Test fun redirectsPreserveMethodsDepthAndAuthAndCannotLoopOrReplayFiles() {
        val seen = CopyOnWriteArrayList<String>()
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val worker = thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = try { server.accept() } catch (e: SocketException) {
                    if (server.isClosed) break else throw e
                }
                socket.use {
                    it.soTimeout = 3000
                    val reader = it.getInputStream().bufferedReader()
                    val (method, path) = (reader.readLine() ?: return@use).split(" ")
                    val headers = generateSequence { reader.readLine() }.takeWhile { line -> line.isNotEmpty() }
                        .associate { line -> line.substringBefore(':').lowercase() to line.substringAfter(':').trim() }
                    repeat(headers["content-length"]?.toInt() ?: 0) { reader.read() }
                    seen.add(listOf(method, path, headers["depth"], headers["authorization"]).joinToString(" "))
                    val status = when {
                        path == "/dav/" -> if (method == "MKCOL") "201 Created" else "207 Multi-Status"
                        path.startsWith("/loop") -> "308 Redirect"
                        else -> "301 Redirect"
                    }
                    val target = if (path == "/loop/") "/loop" else "$path/"
                    val reply = "HTTP/1.1 $status\r\nLocation: $target\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    it.getOutputStream().write(reply.toByteArray())
                }
            }
        }
        val client = WebdavBackupPaths.buildHttpClient()
        try {
            fun call(path: String, method: String): Int {
                val request = Request.Builder().url("http://127.0.0.1:${server.localPort}$path")
                    .header("Depth", "1").header("Authorization", "Basic dummy")
                    .method(method, if (method == "PUT") "local".toRequestBody() else null).build()
                return client.newCall(request).execute().use { it.code }
            }
            for (method in listOf("PROPFIND", "MKCOL")) {
                seen.clear()
                assertEquals(if (method == "MKCOL") 201 else 207, call("/dav", method))
                assertEquals(listOf("$method /dav 1 Basic dummy", "$method /dav/ 1 Basic dummy"), seen.toList())
            }
            for (method in listOf("GET", "PUT", "PROPFIND")) {
                seen.clear()
                assertTrue(runCatching { call("/loop", method) }.exceptionOrNull() is IOException)
                assertEquals(if (method == "PROPFIND") 2 else 1, seen.size)
            }
        } finally {
            client.connectionPool.evictAll()
            server.close()
            worker.join(3000)
        }
    }
}
