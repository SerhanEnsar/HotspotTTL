package com.serhanensar.hotspotttl

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * Hotspot'u paylaşan telefonda çalışan HTTP proxy.
 *
 *   iPhone ──CONNECT──▶ [bu telefon: proxy] ──yeni bağlantı──▶ hedef
 *
 * Hedefe giden bağlantıyı bu telefon kendisi açtığı için paketler yönlendirilmez, TTL azalmaz;
 * operatör telefonun kendi trafiğini görür. Bu yüzden TTL'e dokunmaya gerek yoktur.
 *
 * HTTPS için CONNECT, düz HTTP için mutlak adresli istekler desteklenir. Android sınıfı
 * kullanmaz, bilgisayarda test edilebilir.
 *
 * @param acceptClient (istemcinin adresi, istemcinin bağlandığı yerel adres). Proxy'nin hücresel
 *   ağdan kullanılmasını engellemek için servis yalnızca hotspot arayüzüne izin verir.
 */
class ProxyServer(
    private val port: Int,
    private val acceptClient: (client: InetAddress, local: InetAddress) -> Boolean,
    private val allowTarget: (InetAddress) -> Boolean = Companion::isPublicTarget,
) {
    val bytesUp = AtomicLong()
    val bytesDown = AtomicLong()
    val connectionCount get() = clients.size
    val localPort get() = server?.localPort ?: -1

    private val clients: MutableSet<Socket> = ConcurrentHashMap.newKeySet()
    @Volatile private var server: ServerSocket? = null

    /** Port kullanımdaysa IOException fırlatır. */
    fun start() {
        val s = ServerSocket()
        try {
            s.reuseAddress = true
            s.bind(InetSocketAddress(port), 128)
        } catch (e: IOException) {
            s.close()
            throw e
        }
        server = s
        thread(name = "proxy-accept", isDaemon = true) { acceptLoop(s) }
    }

    fun stop() {
        server?.closeQuietly()
        server = null
        clients.forEach { it.closeQuietly() }
    }

    private fun acceptLoop(s: ServerSocket) {
        while (!s.isClosed) {
            val client = try {
                s.accept()
            } catch (_: IOException) {
                if (s.isClosed) return
                Thread.sleep(100) // ör. geçici olarak dosya tanıtıcısı kalmadı
                continue
            }
            if (clients.size >= MAX_CLIENTS || !acceptClient(client.inetAddress, client.localAddress)) {
                client.closeQuietly()
                continue
            }
            clients.add(client)
            if (s.isClosed) client.closeQuietly() // stop() ile yarış
            thread(name = "proxy-client", isDaemon = true) {
                try {
                    handle(client)
                } catch (_: IOException) {
                    // istemci ya da hedef bağlantıyı kopardı
                } finally {
                    client.closeQuietly()
                    clients.remove(client)
                }
            }
        }
    }

    private fun handle(client: Socket) {
        client.tcpNoDelay = true
        client.soTimeout = HEADER_TIMEOUT_MS
        val input = client.getInputStream()
        val output = client.getOutputStream()

        val head = readHead(input) ?: return
        val request = ProxyRequest.parse(head)
        if (request == null) {
            respond(output, "400 Bad Request", "Geçersiz istek")
            return
        }
        // Tarayıcıdan doğrudan telefonun adresi açıldı: kurulum denemesi için bilgi sayfası
        if (request.host == null || isSelf(request, client)) {
            respond(output, "200 OK", "Hotspot TTL proxy çalışıyor. iPhone bu telefona ulaşabiliyor.")
            return
        }

        val remote = try {
            connect(request.host, request.port)
        } catch (_: ForbiddenTargetException) {
            respond(output, "403 Forbidden", "Bu adrese izin verilmiyor")
            return
        } catch (e: SocketTimeoutException) {
            respond(output, "504 Gateway Timeout", "${request.host}: zaman aşımı")
            return
        } catch (e: IOException) {
            respond(output, "502 Bad Gateway", "${request.host}: bağlanılamadı")
            return
        }

        remote.use {
            if (request.isConnect) output.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
            else remote.getOutputStream().write(request.forwardHead)
            relay(client, remote)
        }
    }

    private fun isSelf(request: ProxyRequest, client: Socket) =
        request.port == client.localPort && request.host == client.localAddress.hostAddress

    private fun connect(host: String, port: Int): Socket {
        val addresses = InetAddress.getAllByName(host).filter(allowTarget)
        if (addresses.isEmpty()) throw ForbiddenTargetException()
        var last: IOException? = null
        // IPv6 yolu bozuksa IPv4'e geçebilmek için adresler sırayla denenir
        for (address in addresses.take(MAX_ADDRESSES)) {
            val socket = Socket()
            try {
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(address, port), CONNECT_TIMEOUT_MS)
                return socket
            } catch (e: IOException) {
                socket.closeQuietly()
                last = e
            }
        }
        throw last!!
    }

    /** İki yönü de taşır; ikisi de bitince ya da bağlantı uzun süre boş kalınca döner. */
    private fun relay(client: Socket, remote: Socket) {
        val lastActivity = AtomicLong(System.nanoTime())
        client.soTimeout = IDLE_CHECK_MS
        remote.soTimeout = IDLE_CHECK_MS
        val up = thread(name = "proxy-up", isDaemon = true) { pump(client, remote, bytesUp, lastActivity) }
        pump(remote, client, bytesDown, lastActivity)
        up.join()
    }

    private fun pump(from: Socket, to: Socket, counter: AtomicLong, lastActivity: AtomicLong) {
        val buffer = ByteArray(16 * 1024)
        try {
            val input = from.getInputStream()
            val output = to.getOutputStream()
            while (true) {
                val n = try {
                    input.read(buffer)
                } catch (e: SocketTimeoutException) {
                    // Bir yön sessizken diğeri akıyor olabilir (ör. indirme)
                    if (System.nanoTime() - lastActivity.get() > IDLE_TIMEOUT_NS) throw e
                    continue
                }
                if (n < 0) break
                output.write(buffer, 0, n)
                counter.addAndGet(n.toLong())
                lastActivity.set(System.nanoTime())
            }
            to.shutdownOutput() // yarım kapatma: diğer yön sürebilir
        } catch (_: IOException) {
            from.closeQuietly()
            to.closeQuietly()
        }
    }

    private fun respond(output: OutputStream, status: String, message: String) {
        val body = "<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width'><p>$message\n"
            .toByteArray()
        val head = "HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\n" +
            "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
        output.write(head.toByteArray() + body)
        output.flush()
    }

    private class ForbiddenTargetException : IOException()

    companion object {
        private const val MAX_CLIENTS = 512
        private const val MAX_ADDRESSES = 4
        private const val MAX_HEAD = 64 * 1024
        private const val HEADER_TIMEOUT_MS = 60_000
        private const val CONNECT_TIMEOUT_MS = 6_000
        private const val IDLE_CHECK_MS = 60_000
        private const val IDLE_TIMEOUT_NS = 15 * 60 * 1_000_000_000L

        /**
         * İstek başlıklarını boş satıra kadar okur. Gövdeden bayt yutmamak için tek tek okunur;
         * başlıklar kısa olduğu için maliyeti önemsiz. Bağlantı erken kapanırsa null.
         */
        internal fun readHead(input: InputStream): ByteArray? {
            val out = ByteArrayOutputStream(1024)
            var matched = 0
            while (out.size() < MAX_HEAD) {
                val b = input.read()
                if (b < 0) return null
                out.write(b)
                matched = when {
                    b == '\n'.code && matched % 2 == 1 -> matched + 1
                    b == '\r'.code -> if (matched == 2) 3 else 1
                    else -> 0
                }
                if (matched == 4) return out.toByteArray()
            }
            return null
        }

        /**
         * Hotspot'taki bir cihaz proxy üzerinden bu telefonun yalnızca kendi içine açık
         * servislerine (localhost) erişemesin.
         */
        fun isPublicTarget(address: InetAddress): Boolean =
            !address.isLoopbackAddress && !address.isAnyLocalAddress && !address.isLinkLocalAddress &&
                !address.isMulticastAddress && NetworkInterface.getByInetAddress(address) == null
    }
}

/** Proxy isteğinin ilk satırı ve hedefe iletilecek başlıkları. */
internal class ProxyRequest(
    val isConnect: Boolean,
    /** null: istek proxy'ye değil doğrudan bu telefona yapılmış. */
    val host: String?,
    val port: Int,
    /** Düz HTTP'de hedefe gönderilecek başlık bloğu. */
    val forwardHead: ByteArray,
) {
    companion object {
        private val HOP_BY_HOP = setOf("connection", "proxy-connection", "keep-alive", "proxy-authorization")

        fun parse(head: ByteArray): ProxyRequest? {
            // ISO-8859-1 baytları birebir korur
            val lines = String(head, Charsets.ISO_8859_1).trimEnd('\r', '\n').split("\r\n")
            val parts = lines[0].split(' ')
            if (parts.size != 3 || !parts[2].startsWith("HTTP/1.")) return null
            val (method, target, version) = parts

            if (method == "CONNECT") {
                val (host, port) = splitHostPort(target, defaultPort = null) ?: return null
                return ProxyRequest(true, host, port, ByteArray(0))
            }
            if (target.startsWith("/")) return ProxyRequest(false, null, 0, ByteArray(0))
            if (!target.startsWith("http://", ignoreCase = true)) return null

            val rest = target.substring("http://".length)
            val pathStart = rest.indexOfFirst { it == '/' || it == '?' }.let { if (it < 0) rest.length else it }
            val (host, port) = splitHostPort(rest.substring(0, pathStart), defaultPort = 80) ?: return null
            val path = rest.substring(pathStart).let { if (it.startsWith("/")) it else "/$it" }

            // Her bağlantıda tek istek taşınır: "Connection: close" sayesinde gövde uzunluğunu
            // ve ardışık istekleri ayrıştırmak gerekmez, iki yön olduğu gibi aktarılır.
            val headers = lines.drop(1).filter { it.substringBefore(':').trim().lowercase() !in HOP_BY_HOP }
            val out = (listOf("$method $path $version") + headers + "Connection: close")
                .joinToString("\r\n", postfix = "\r\n\r\n")
            return ProxyRequest(false, host, port, out.toByteArray(Charsets.ISO_8859_1))
        }

        /** "ad:443", "1.2.3.4", "[2001:db8::1]:443" */
        private fun splitHostPort(text: String, defaultPort: Int?): Pair<String, Int>? {
            val authority = text.substringAfterLast('@')
            val host: String
            val portText: String
            if (authority.startsWith("[")) {
                val end = authority.indexOf(']')
                if (end < 0) return null
                host = authority.substring(1, end)
                portText = authority.substring(end + 1).removePrefix(":")
            } else {
                host = authority.substringBefore(':')
                portText = authority.substringAfter(':', "")
            }
            val port = if (portText.isEmpty()) defaultPort else portText.toIntOrNull()
            if (host.isEmpty() || port == null || port !in 1..65535) return null
            return host to port
        }
    }
}

private fun Socket.closeQuietly() {
    try { close() } catch (_: IOException) {}
}

private fun ServerSocket.closeQuietly() {
    try { close() } catch (_: IOException) {}
}
