package io.github.wangnan05563.airmirror.dlna

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import io.github.wangnan05563.airmirror.privacy.Redactor
import java.net.DatagramPacket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * T09180 发送端 DLNA/UPnP 发现：极光盒子等第三方投屏接收端只广播 SSDP，
 * 不会注册 AirMirror 的 `_airmirror._tcp.`，此前发送端只监听 NSD + 私有 UDP 探测，
 * 所以列表里永远搜不到它们。
 *
 * 这一层只做纯报文解析，网络收发在 [SsdpBrowser]；把解析独立出来便于 JVM 单测锁死
 * M-SEARCH 应答、NOTIFY alive/byebye、AirMirror 自身过滤与 description.xml 读取。
 */
object SsdpDiscovery {

    const val MEDIA_RENDERER = "urn:schemas-upnp-org:device:MediaRenderer:1"
    const val AV_TRANSPORT = "urn:schemas-upnp-org:service:AVTransport:1"

    /** M-SEARCH 只打这三个 ST：具体渲染器/传输服务提高命中率，ssdp:all 兜底只声明 rootdevice 的盒子。 */
    val SEARCH_TARGETS = listOf(MEDIA_RENDERER, AV_TRANSPORT, Ssdp.ST_ALL)

    data class Message(
        val st: String,
        val nt: String,
        val nts: String,
        val location: String,
        val usn: String,
        val server: String,
    ) {
        val isByeBye: Boolean get() = nts.equals("ssdp:byebye", ignoreCase = true)
        val type: String get() = st.ifEmpty { nt }
    }

    data class Description(
        val friendlyName: String,
        val manufacturer: String,
        val modelName: String,
    ) {
        val isAirMirror: Boolean get() = manufacturer.equals("AirMirror", ignoreCase = true)
    }

    data class Address(val host: String, val port: Int)

    fun search(target: String): String = buildString {
        append("M-SEARCH * HTTP/1.1\r\n")
        append("HOST: ").append(Ssdp.GROUP).append(':').append(Ssdp.PORT).append("\r\n")
        append("MAN: \"ssdp:discover\"\r\n")
        append("MX: 2\r\n")
        append("ST: ").append(target).append("\r\n")
        append("USER-AGENT: Android UPnP/1.0 AirMirror/1.0\r\n")
        append("\r\n")
    }

    fun parse(raw: String): Message? {
        val lines = raw.split("\r\n", "\n")
        val first = lines.firstOrNull()?.trim().orEmpty()
        val response = first.startsWith("HTTP/1.1 200", ignoreCase = true) ||
            first.startsWith("HTTP/1.0 200", ignoreCase = true)
        val notify = first.startsWith("NOTIFY", ignoreCase = true)
        if (!response && !notify) return null
        val headers = HashMap<String, String>()
        for (line in lines.drop(1)) {
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
        }
        val usn = headers["usn"].orEmpty()
        if (usn.isEmpty()) return null
        val nts = headers["nts"].orEmpty()
        if (notify && !nts.equals("ssdp:alive", ignoreCase = true) && !nts.equals("ssdp:byebye", ignoreCase = true)) {
            return null
        }
        val location = headers["location"].orEmpty()
        if (notify && nts.equals("ssdp:alive", ignoreCase = true) && location.isEmpty()) return null
        if (response && location.isEmpty()) return null
        return Message(
            st = headers["st"].orEmpty(),
            nt = headers["nt"].orEmpty(),
            nts = nts,
            location = location,
            usn = usn,
            server = headers["server"].orEmpty(),
        )
    }

    /** 只收渲染器相关目标：路由器/NAS 的 rootdevice 应答不进入投屏设备列表。 */
    fun isRenderer(message: Message): Boolean {
        val type = message.type
        return type.contains("MediaRenderer", ignoreCase = true) ||
            type.contains("DigitalMediaRenderer", ignoreCase = true) ||
            type.contains("AVTransport", ignoreCase = true)
    }

    /** AirMirror 接收端自己已经通过 NSD/私有 UDP 被发现，跳过它的 DLNA 广播避免同机出现两张卡片。 */
    fun isSelf(message: Message): Boolean =
        message.server.contains("AirMirror/", ignoreCase = true)

    fun fingerprint(message: Message): String {
        val raw = message.usn.substringBefore("::").trim().ifEmpty { message.usn.trim() }
        return "dlna:$raw"
    }

    fun addressOf(location: String, senderHost: String): Address? {
        val url = runCatching { URL(location) }.getOrNull() ?: return null
        val host = url.host?.trim()?.takeIf { it.isNotEmpty() } ?: senderHost.takeIf { it.isNotBlank() } ?: return null
        val port = if (url.port in 1..65_535) url.port else 80
        return Address(host, port)
    }

    fun fallbackName(): String = "DLNA 投屏设备"

    fun parseDescription(xml: String): Description? {
        val friendly = tag(xml, "friendlyName")
        val model = tag(xml, "modelName")
        val manufacturer = tag(xml, "manufacturer")
        val name = friendly.ifEmpty { model }
        if (name.isEmpty()) return null
        return Description(friendlyName = name.take(80), manufacturer = manufacturer, modelName = model)
    }

    private fun tag(xml: String, name: String): String {
        val match = Regex(
            "<$name[^>]*>(.*?)</$name>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        ).find(xml) ?: return ""
        return Upnp.unescape(match.groupValues[1].trim()).replace(Regex("\\s+"), " ").trim()
    }
}

/**
 * 发送端 SSDP 浏览线程：绑 1900 收 NOTIFY（被占用时退回临时端口只收 M-SEARCH 单播应答），
 * 周期重发 M-SEARCH，拿到 LOCATION 后异步读取 description.xml 取设备名。
 *
 * 所有回调都发生在后台线程，调用方（SenderActivity）负责切回主线程再改 DeviceRegistry。
 */
class SsdpBrowser(
    context: Context,
    private val onFound: (Device) -> Unit,
    private val onLost: (fingerprint: String) -> Unit,
) {
    data class Device(
        val fingerprint: String,
        val name: String,
        val host: String,
        val port: Int,
        val protocol: String = PROTOCOL_DLNA,
    )

    private val appContext = context.applicationContext
    @Volatile private var running = false
    private var socket: MulticastSocket? = null
    private var worker: Thread? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private val seenAt = ConcurrentHashMap<String, Long>()
    private val names = ConcurrentHashMap<String, String>()
    private val reportedAt = ConcurrentHashMap<String, Long>()
    private val fetching = ConcurrentHashMap.newKeySet<String>()
    private val selfHosts: Set<String> = runCatching { localIpv4s() }.getOrDefault(emptySet())

    fun start() {
        if (running) return
        val opened = openSocket()
        if (opened == null) {
            Log.w(TAG, "ssdp browser socket unavailable")
            return
        }
        socket = opened
        acquireMulticastLock()
        running = true
        worker = thread(name = "airmirror-ssdp-browser", isDaemon = true) { loop(opened) }
        Log.i(TAG, "ssdp browser up")
    }

    fun stop() {
        running = false
        runCatching { socket?.close() }
        socket = null
        runCatching { worker?.join(1_000) }
        worker = null
        runCatching { multicastLock?.release() }
        multicastLock = null
        seenAt.clear()
        names.clear()
        reportedAt.clear()
        fetching.clear()
    }

    private fun openSocket(): MulticastSocket? {
        val bound = runCatching {
            MulticastSocket(null as SocketAddress?).apply {
                reuseAddress = true
                soTimeout = RECEIVE_TIMEOUT_MS
                bind(InetSocketAddress(Ssdp.PORT))
            }
        }.getOrNull()
        if (bound != null) return bound
        return runCatching {
            MulticastSocket().apply {
                reuseAddress = true
                soTimeout = RECEIVE_TIMEOUT_MS
            }
        }.getOrNull()
    }

    private fun acquireMulticastLock() {
        val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
        multicastLock = runCatching {
            wifi.createMulticastLock("airmirror-ssdp-browser").apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()
    }

    private fun loop(listener: MulticastSocket) {
        val group = runCatching { InetAddress.getByName(Ssdp.GROUP) }.getOrNull()
        if (group == null) {
            Log.w(TAG, "ssdp group unavailable")
            return
        }
        val faces = activeIpv4Interfaces()
        if (listener.localPort == Ssdp.PORT) {
            if (faces.isEmpty()) {
                runCatching { @Suppress("DEPRECATION") listener.joinGroup(group) }
            } else {
                for (face in faces) {
                    runCatching { listener.joinGroup(InetSocketAddress(group, Ssdp.PORT), face) }
                }
            }
        }
        var nextSearchAt = 0L
        val buffer = ByteArray(MAX_DATAGRAM)
        while (running) {
            val now = System.currentTimeMillis()
            if (now >= nextSearchAt) {
                sendSearches(listener, group, faces)
                nextSearchAt = now + SEARCH_INTERVAL_MS
            }
            val packet = DatagramPacket(buffer, buffer.size)
            val arrived = try {
                listener.receive(packet)
                true
            } catch (_: SocketTimeoutException) {
                false
            } catch (_: Exception) {
                if (running) Thread.sleep(RECEIVE_ERROR_BACKOFF_MS)
                false
            }
            if (arrived) {
                handle(String(packet.data, 0, packet.length, Charsets.ISO_8859_1), packet.address?.hostAddress.orEmpty())
            }
            expire(System.currentTimeMillis())
        }
    }

    private fun sendSearches(listener: MulticastSocket, group: InetAddress, faces: List<NetworkInterface>) {
        val targets = if (faces.isEmpty()) listOf<NetworkInterface?>(null) else faces
        for (face in targets) {
            if (face != null) runCatching { listener.networkInterface = face }
            for (st in SsdpDiscovery.SEARCH_TARGETS) {
                val bytes = SsdpDiscovery.search(st).toByteArray(Charsets.US_ASCII)
                runCatching {
                    listener.send(DatagramPacket(bytes, bytes.size, InetSocketAddress(group, Ssdp.PORT)))
                }
            }
        }
    }

    private fun handle(raw: String, senderHost: String) {
        val message = SsdpDiscovery.parse(raw) ?: return
        if (!SsdpDiscovery.isRenderer(message) || SsdpDiscovery.isSelf(message)) return
        val fingerprint = SsdpDiscovery.fingerprint(message)
        if (message.isByeBye) {
            if (seenAt.remove(fingerprint) != null) {
                names.remove(fingerprint)
                reportedAt.remove(fingerprint)
                onLost(fingerprint)
            }
            return
        }
        val address = SsdpDiscovery.addressOf(message.location, senderHost) ?: return
        if (address.host in selfHosts) return
        val now = System.currentTimeMillis()
        seenAt[fingerprint] = now
        val knownName = names[fingerprint]
        val lastReport = reportedAt[fingerprint] ?: 0L
        if (knownName == null || now - lastReport >= REPORT_INTERVAL_MS) {
            val name = knownName ?: SsdpDiscovery.fallbackName()
            reportedAt[fingerprint] = now
            onFound(Device(fingerprint, name, address.host, address.port))
        }
        if (knownName == null && fetching.add(fingerprint)) fetchNameAsync(fingerprint, message.location, address)
    }

    private fun fetchNameAsync(fingerprint: String, location: String, address: SsdpDiscovery.Address) {
        thread(name = "airmirror-ssdp-desc", isDaemon = true) {
            try {
                val description = fetchDescription(location) ?: return@thread
                if (description.isAirMirror || !running) return@thread
                // 抓描述期间设备已 byebye/过期（移除 seenAt）：不要把已离线设备重新塞回列表。
                // 不能比较时间戳是否相等：期间可能收到新的 M-SEARCH 心跳，设备仍然在线。
                if (!seenAt.containsKey(fingerprint)) return@thread
                names[fingerprint] = description.friendlyName
                reportedAt[fingerprint] = System.currentTimeMillis()
                onFound(Device(fingerprint, description.friendlyName, address.host, address.port))
            } finally {
                fetching.remove(fingerprint)
            }
        }
    }

    private fun fetchDescription(location: String): SsdpDiscovery.Description? {
        return try {
            val url = URL(location)
            if (!url.protocol.equals("http", ignoreCase = true) || url.host.isNullOrBlank()) return null
            val connection = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = FETCH_TIMEOUT_MS
                readTimeout = FETCH_TIMEOUT_MS
                instanceFollowRedirects = true
                requestMethod = "GET"
                setRequestProperty("Accept", "text/xml, application/xml, */*")
                setRequestProperty("Connection", "close")
            }
            try {
                if (connection.responseCode !in 200..299) return null
                val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    val out = StringBuilder()
                    val chunk = CharArray(4096)
                    var total = 0
                    while (total < MAX_DESCRIPTION_CHARS) {
                        val read = reader.read(chunk, 0, minOf(chunk.size, MAX_DESCRIPTION_CHARS - total))
                        if (read < 0) break
                        out.append(chunk, 0, read)
                        total += read
                    }
                    out.toString()
                }
                SsdpDiscovery.parseDescription(body)
            } finally {
                connection.disconnect()
            }
        } catch (e: Exception) {
            Log.w(TAG, "description fetch failed: ${Redactor.throwable(e)}")
            null
        }
    }

    private fun expire(now: Long) {
        for ((fingerprint, seen) in seenAt) {
            if (now - seen < EXPIRE_MS) continue
            if (seenAt.remove(fingerprint, seen)) {
                names.remove(fingerprint)
                reportedAt.remove(fingerprint)
                onLost(fingerprint)
            }
        }
    }

    private fun activeIpv4Interfaces(): List<NetworkInterface> {
        val out = mutableListOf<NetworkInterface>()
        runCatching {
            val all = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (all.hasMoreElements()) {
                val face = all.nextElement()
                if (!face.isUp || face.isLoopback) continue
                val addresses = face.inetAddresses ?: continue
                var hasLanIpv4 = false
                while (addresses.hasMoreElements()) {
                    val address = addresses.nextElement()
                    if (address is Inet4Address && !address.isLoopbackAddress && address.isSiteLocalAddress) {
                        hasLanIpv4 = true
                        break
                    }
                }
                if (hasLanIpv4) out.add(face)
            }
        }
        return out.sortedBy { face ->
            val lower = face.name.lowercase()
            if (lower.startsWith("wlan") || lower.startsWith("wifi") || lower.startsWith("eth") || lower.startsWith("en")) 0 else 1
        }
    }

    private companion object {
        const val TAG = "AirMirrorSsdpBrowser"
        const val PROTOCOL_DLNA = "DLNA"
        const val MAX_DATAGRAM = 4096
        const val MAX_DESCRIPTION_CHARS = 64 * 1024
        const val RECEIVE_TIMEOUT_MS = 400
        const val RECEIVE_ERROR_BACKOFF_MS = 200L
        const val SEARCH_INTERVAL_MS = 2_500L
        const val REPORT_INTERVAL_MS = 2_500L
        const val EXPIRE_MS = 12_000L
        const val FETCH_TIMEOUT_MS = 1_200
    }
}