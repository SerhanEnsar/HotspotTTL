package com.serhanensar.hotspotttl

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.random.Random

/** Gerçek soketlerle: test → proxy → bu makinedeki hedef sunucu. */
class ProxyServerTest {
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val cleanup = mutableListOf<() -> Unit>()

    @After
    fun tearDown() = cleanup.asReversed().forEach { it() }

    private fun proxy(
        accept: (InetAddress, InetAddress) -> Boolean = { _, _ -> true },
        allow: (InetAddress) -> Boolean = { true },
    ) = ProxyServer(0, accept, allow).also { it.start(); cleanup += it::stop }

    /** Her bağlantıyı [handler]'a veren hedef sunucu; portunu döner. */
    private fun origin(handler: (Socket) -> Unit): Int {
        val server = ServerSocket(0, 50, loopback)
        cleanup += server::close
        thread(isDaemon = true) {
            while (true) {
                val s = try { server.accept() } catch (_: Exception) { return@thread }
                thread(isDaemon = true) { s.use(handler) }
            }
        }
        return server.localPort
    }

    private fun client(proxy: ProxyServer) =
        Socket(loopback, proxy.localPort).also { it.soTimeout = 5000; cleanup += it::close }

    private fun Socket.sendText(text: String) = getOutputStream().write(text.toByteArray())
    private fun Socket.head() = ProxyServer.readHead(getInputStream())?.let { String(it) }

    @Test
    fun connectTunnelsBothDirectionsIntact() {
        val port = origin { s -> s.getInputStream().copyTo(s.getOutputStream()); s.shutdownOutput() }
        val proxy = proxy()
        val s = client(proxy)
        s.sendText("CONNECT 127.0.0.1:$port HTTP/1.1\r\nHost: 127.0.0.1:$port\r\n\r\n")
        assertTrue(s.head()!!.startsWith("HTTP/1.1 200 "))

        val data = Random(1).nextBytes(5 * 1024 * 1024)
        thread { s.getOutputStream().write(data); s.shutdownOutput() }
        assertArrayEquals(data, s.getInputStream().readBytes())
        assertEquals(data.size.toLong(), proxy.bytesUp.get())
        assertEquals(data.size.toLong(), proxy.bytesDown.get())
    }

    @Test
    fun plainHttpIsRewrittenForOrigin() {
        val seen = LinkedBlockingQueue<String>()
        val port = origin { s ->
            seen.put(s.head()!!)
            seen.put(String(ByteArray(5).also { s.getInputStream().read(it) }))
            s.sendText("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok")
        }
        val s = client(proxy())
        s.sendText(
            "POST http://127.0.0.1:$port/a?b=c HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nContent-Length: 5\r\n" +
                "Proxy-Connection: keep-alive\r\nConnection: keep-alive\r\nX-Deneme: 1\r\n\r\nhello"
        )
        val response = String(s.getInputStream().readBytes())
        assertTrue(response, response.endsWith("\r\n\r\nok"))
        assertEquals(
            "POST /a?b=c HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nContent-Length: 5\r\nX-Deneme: 1\r\nConnection: close\r\n\r\n",
            seen.poll(5, TimeUnit.SECONDS),
        )
        assertEquals("hello", seen.poll(5, TimeUnit.SECONDS))
    }

    @Test
    fun localServicesAreNotReachableByDefault() {
        var reached = false
        val port = origin { reached = true }
        val proxy = proxy(allow = ProxyServer.Companion::isPublicTarget)
        for (host in listOf("127.0.0.1", "localhost", "0.0.0.0", "[::1]")) {
            val s = client(proxy)
            s.sendText("CONNECT $host:$port HTTP/1.1\r\n\r\n")
            assertTrue(host, s.head()!!.startsWith("HTTP/1.1 403 "))
        }
        assertFalse(reached)
    }

    @Test
    fun clientsOutsideHotspotAreDropped() {
        val s = client(proxy(accept = { _, _ -> false }))
        assertEquals(-1, s.getInputStream().read())
    }

    @Test
    fun openingTheProxyAddressShowsInfoPage() {
        val proxy = proxy()
        for (target in listOf("/", "http://127.0.0.1:${proxy.localPort}/")) {
            val s = client(proxy)
            s.sendText("GET $target HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
            val response = String(s.getInputStream().readBytes())
            assertTrue(response, response.startsWith("HTTP/1.1 200 ") && response.contains("proxy çalışıyor"))
        }
    }

    @Test
    fun unreachableTargetAndBadRequestGetErrors() {
        val closedPort = ServerSocket(0, 1, loopback).use { it.localPort }
        val proxy = proxy()
        val refused = client(proxy)
        refused.sendText("CONNECT 127.0.0.1:$closedPort HTTP/1.1\r\n\r\n")
        assertTrue(refused.head()!!.startsWith("HTTP/1.1 502 "))
        val bad = client(proxy)
        bad.sendText("merhaba\r\n\r\n")
        assertTrue(bad.head()!!.startsWith("HTTP/1.1 400 "))
    }

    @Test
    fun stopClosesOpenTunnels() {
        val port = origin { s -> s.getInputStream().read() }
        val proxy = proxy()
        val s = client(proxy)
        s.sendText("CONNECT 127.0.0.1:$port HTTP/1.1\r\n\r\n")
        s.head()
        assertEquals(1, proxy.connectionCount)
        proxy.stop()
        val end = try { s.getInputStream().read() } catch (_: java.net.SocketException) { -1 }
        assertEquals(-1, end)
    }

    @Test
    fun parsesTargets() {
        fun parse(line: String) = ProxyRequest.parse("$line\r\n\r\n".toByteArray())
        parse("CONNECT [2001:db8::1]:443 HTTP/1.1")!!.let { assertEquals("2001:db8::1" to 443, it.host to it.port) }
        parse("GET http://example.com HTTP/1.1")!!.let {
            assertEquals("example.com" to 80, it.host to it.port)
            assertTrue(String(it.forwardHead).startsWith("GET / HTTP/1.1\r\n"))
        }
        parse("GET http://example.com?q=1 HTTP/1.1")!!.let {
            assertTrue(String(it.forwardHead).startsWith("GET /?q=1 HTTP/1.1\r\n"))
        }
        assertNull(parse("CONNECT example.com HTTP/1.1"))
        assertNull(parse("CONNECT example.com:99999 HTTP/1.1"))
        assertNull(parse("GET ftp://example.com/ HTTP/1.1"))
    }

    @Test
    fun readHeadLeavesBodyUnread() {
        val input = ByteArrayInputStream("GET / HTTP/1.1\r\nA: b\r\n\r\ngövde".toByteArray())
        assertEquals("GET / HTTP/1.1\r\nA: b\r\n\r\n", String(ProxyServer.readHead(input)!!))
        assertEquals("gövde", String(input.readBytes()))
        assertNull(ProxyServer.readHead(ByteArrayInputStream("GET / HTTP/1.1\r\n".toByteArray())))
    }
}
