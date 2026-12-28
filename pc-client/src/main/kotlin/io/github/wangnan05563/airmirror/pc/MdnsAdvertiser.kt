package io.github.wangnan05563.airmirror.pc

import java.io.Closeable
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketTimeoutException

/**
 * PC 作为接收端时的 mDNS 通告（T05762「监听并发布 mDNS/UDP 通告」）。
 *
 * Android 侧用 NSD 浏览 `_airmirror._tcp`，所以这里必须自己拼 DNS-SD 响应：
 * 只发 PTR 不够，解析方拿不到 SRV/TXT/A 就会把服务丢掉。查询来了按 mDNS 惯例回单播，
 * 避免对端不在 5353 上收包时收不到应答。
 */
class MdnsAdvertiser(
    private val serviceName: String,
    private val port: Int,
    private val fingerprint: String,
    private val serviceType: String = MdnsDiscovery.DEFAULT_SERVICE_TYPE,
    private var hostAddress: ByteArray? = null,
    private var hostName: String = defaultHostName(),
    private val onLog: (String) -> Unit = {},
) : Closeable {

    @Volatile private var running = false
    private var socket: MulticastSocket? = null
    private var worker: Thread? = null

    val advertisedHost: String get() = hostAddress?.joinToString(".") { (it.toInt() and 0xFF).toString() } ?: ""

    fun start() {
        if (running) return
        val address: ByteArray? = hostAddress ?: runCatching { pickSiteLocal() }.getOrNull()
        if (address == null) {
            onLog("[mdns] 找不到可用的局域网 IPv4，跳过通告（手机请手输 IP + 投屏码）")
            return
        }
        hostAddress = address
        val bound = runCatching {
            MulticastSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(MDNS_PORT))
                timeToLive = 255
                soTimeout = RECEIVE_TIMEOUT_MS
            }
        }.getOrElse {
            onLog("[mdns] 5353 绑定失败（${it.message ?: it.javaClass.simpleName}），跳过通告")
            return
        }
        socket = bound
        // 多网卡机器（含 Tailscale/虚拟网卡）：显式绑定到选中地址所属网卡，避免组播从默认路由口发丢。
        outboundInterface(address)?.let { face -> runCatching { bound.networkInterface = face } }
        joinGroups(bound)
        running = true
        worker = Thread({ loop(bound) }, "airmirror-mdns-announce").apply { isDaemon = true; start() }
        onLog("[mdns] 通告 $instanceName → $advertisedHost:$port fp=$fingerprint")
    }

    override fun close() {
        if (!running) return
        running = false
        val s = socket
        // 退出前发 TTL=0 的告别记录，手机侧 NSD 才会立刻把这条从列表里摘掉而不是等 120 秒超时
        if (s != null) runCatching { send(s, group(), packet(ttlSeconds = 0L)) }
        runCatching { s?.close() }
        socket = null
        runCatching { worker?.join(1_000) }
        worker = null
    }

    private fun loop(bound: MulticastSocket) {
        var nextAnnounce = System.currentTimeMillis()
        var burstLeft = BURST_COUNT
        val buffer = ByteArray(MAX_PACKET)
        while (running) {
            val now = System.currentTimeMillis()
            if (burstLeft > 0) {
                burstLeft--
                nextAnnounce = now + BURST_INTERVAL_MS
                runCatching { send(bound, group(), packet()) }
                    .onFailure { onLog("[mdns] 通告发送失败：${it.message ?: it.javaClass.simpleName}") }
            } else if (now >= nextAnnounce) {
                nextAnnounce = now + REFRESH_INTERVAL_MS
                runCatching { send(bound, group(), packet()) }
            }
            val probe = DatagramPacket(buffer, buffer.size)
            try {
                bound.receive(probe)
            } catch (_: SocketTimeoutException) {
                continue
            } catch (_: Exception) {
                break
            }
            answerIfAsked(bound, probe)
        }
    }

    /** 只有问到我这个服务类型（或我发布的实例）的查询才回，避免变成全网的 mDNS 反射器。 */
    private fun answerIfAsked(bound: MulticastSocket, incoming: DatagramPacket) {
        val parsed = runCatching { MdnsPacket.parse(incoming.data.copyOf(incoming.length)) }.getOrNull() ?: return
        val asked = parsed.records.map { it.name.trim('.').lowercase() }
        val mine = setOf(serviceType.trim('.'), instanceName.trim('.'), hostName.trim('.')).map { it.lowercase() }
        if (asked.none { a -> mine.any { it == a || a.endsWith(it) } }) return
        val from = incoming.socketAddress as? InetSocketAddress ?: return
        runCatching { send(bound, from, packet()) }
    }

    private fun send(bound: MulticastSocket, to: InetSocketAddress, bytes: ByteArray) {
        bound.send(DatagramPacket(bytes, bytes.size, to))
    }

    private fun send(bound: MulticastSocket, address: InetAddress, bytes: ByteArray) =
        send(bound, InetSocketAddress(address, MDNS_PORT), bytes)

    private fun packet(ttlSeconds: Long = DEFAULT_TTL_SECONDS): ByteArray = MdnsPacket.announce(
        endpoint = MdnsPacket.Announcement(
            serviceType = serviceType,
            instance = instanceName,
            host = hostName,
            port = port,
        ),
        addressBytes = hostAddress ?: ByteArray(4),
        txt = buildMap {
            put("fp", fingerprint)
            put("ver", "1")
        },
        ttlSeconds = ttlSeconds,
    )

    private val instanceName: String get() = "$serviceName.$serviceType"

    private fun group(): InetAddress = InetAddress.getByName(MDNS_GROUP)

    private fun outboundInterface(address: ByteArray): NetworkInterface? {
        val faces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList() }.getOrNull().orEmpty()
        return faces.firstOrNull { face ->
            face.isUp && face.inetAddresses.toList().filterIsInstance<Inet4Address>().any { it.address.contentEquals(address) }
        }
    }

    private fun joinGroups(bound: MulticastSocket) {
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList() }.getOrNull().orEmpty()
        var joined = 0
        for (face in interfaces) {
            if (!face.isUp || face.isLoopback || !face.supportsMulticast()) continue
            runCatching {
                bound.joinGroup(InetSocketAddress(group(), MDNS_PORT), face)
                joined++
            }
        }
        if (joined == 0) runCatching { bound.joinGroup(InetSocketAddress(group(), MDNS_PORT), null) }
    }

    companion object {
        private const val MDNS_GROUP = "224.0.0.251"
        private const val MDNS_PORT = 5353
        private const val MAX_PACKET = 4096
        private const val RECEIVE_TIMEOUT_MS = 1_000
        private const val DEFAULT_TTL_SECONDS = 120L
        private const val BURST_COUNT = 3
        private const val BURST_INTERVAL_MS = 1_000L
        private const val REFRESH_INTERVAL_MS = 60_000L

        fun defaultHostName(): String {
            val raw = runCatching { InetAddress.getLocalHost().hostName }.getOrNull().orEmpty()
            val clean = raw.ifBlank { "airmirror-pc" }
            return if (clean.contains('.')) clean else "$clean.local"
        }

        /** 虚拟网卡/隧道/二级适配器的特征：这些地址手机侧路由不到，必须让位给真实局域网口。 */
        private val VIRTUAL_MARKERS = listOf(
            "virtualbox", "vbox", "vmnet", "vmware", "hyper-v", "veth", "docker", "wsl",
            "tap-", "tap-windows", "tailscale", "bluetooth", "pan", "isatap", "teredo",
            "loopback", "kernel debug", "wsasvc", "zero-configuration",
        )

        private val WIRELESS_MARKERS = listOf("wlan", "wi-fi", "wifi", "wireless", "本地连接*")

        private fun hasMarker(label: String, markers: List<String>) =
            markers.any { label.contains(it) }

        /**
         * 选一个手机可达的站点内网地址：真实口优先，wireless 的站点内网地址最优先，
         * 只剩虚拟口时才退回虚拟口（保证单机联调不被切断）。
         */
        internal fun pickSiteLocalFrom(faces: List<Pair<String, Inet4Address>>): ByteArray? {
            val usable = faces.filter { (label, addr) ->
                !addr.isLoopbackAddress && !addr.isLinkLocalAddress && !hasMarker(label, VIRTUAL_MARKERS)
            }
            val fallback = faces.filter { (label, addr) ->
                !addr.isLoopbackAddress && !addr.isLinkLocalAddress && hasMarker(label, VIRTUAL_MARKERS)
            }
            val pool = usable.ifEmpty { fallback }
            val picked = pool.firstOrNull { (label, addr) -> addr.isSiteLocalAddress && hasMarker(label, WIRELESS_MARKERS) }
                ?: pool.firstOrNull { (label, addr) -> addr.isSiteLocalAddress && !hasMarker(label, WIRELESS_MARKERS) }
                ?: pool.firstOrNull { it.second.isSiteLocalAddress }
                ?: pool.firstOrNull()
            return picked?.second?.address
        }

        /** 优先站点内网地址（192.168/10./172.16-31），手机要能路由到它；没有再退回任意非回环 IPv4。 */
        fun pickSiteLocal(): ByteArray? {
            val interfaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList() }.getOrNull().orEmpty()
            val candidates = interfaces.filter { it.isUp && !it.isLoopback }.flatMap { face ->
                val label = "${face.name} ${face.displayName}".lowercase()
                face.inetAddresses.toList().filterIsInstance<Inet4Address>().map { label to it }
            }
            return pickSiteLocalFrom(candidates)
        }
    }
}
