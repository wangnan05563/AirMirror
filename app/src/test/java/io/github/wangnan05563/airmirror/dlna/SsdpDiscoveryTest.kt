package io.github.wangnan05563.airmirror.dlna

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** T09180 发送端发现极光盒子等第三方 DLNA 设备的报文解析与过滤回归。 */
class SsdpDiscoveryTest {

    private val searchResponse = """
        HTTP/1.1 200 OK
        CACHE-CONTROL: max-age=1800
        EXT:
        LOCATION: http://192.168.1.20:49152/description.xml
        SERVER: Linux/4.9 UPnP/1.0 AVTransport/1.0
        ST: urn:schemas-upnp-org:device:MediaRenderer:1
        USN: uuid:aurora-box-123::urn:schemas-upnp-org:device:MediaRenderer:1

    """.trimIndent().replace("\n", "\r\n")

    @Test
    fun `解析极光盒子的 M-SEARCH 应答并识别为渲染器`() {
        val message = SsdpDiscovery.parse(searchResponse)
        assertNotNull(message)
        assertTrue(SsdpDiscovery.isRenderer(message!!))
        assertFalse(SsdpDiscovery.isSelf(message))
        assertEquals("dlna:uuid:aurora-box-123", SsdpDiscovery.fingerprint(message))
        val address = SsdpDiscovery.addressOf(message.location, "192.168.1.99")
        assertEquals("192.168.1.20", address?.host)
        assertEquals(49152, address?.port)
    }

    @Test
    fun `非渲染器设备与 AirMirror 自身广播不进入列表`() {
        val mediaServer = searchResponse
            .replace("urn:schemas-upnp-org:device:MediaRenderer:1", "urn:schemas-upnp-org:device:MediaServer:1")
        assertFalse(SsdpDiscovery.isRenderer(SsdpDiscovery.parse(mediaServer)!!))

        val self = searchResponse.replace(
            "Linux/4.9 UPnP/1.0 AVTransport/1.0",
            "AirMirror/1.0 UPnP/1.0 DLNADOC/1.50",
        )
        assertTrue(SsdpDiscovery.isSelf(SsdpDiscovery.parse(self)!!))
    }

    @Test
    fun `NOTIFY alive 与 byebye 都可解析`() {
        val alive = """
            NOTIFY * HTTP/1.1
            HOST: 239.255.255.250:1900
            LOCATION: http://192.168.1.20:49152/description.xml
            NT: urn:schemas-upnp-org:device:MediaRenderer:1
            NTS: ssdp:alive
            SERVER: Linux/4.9 UPnP/1.0
            USN: uuid:aurora-box-123::urn:schemas-upnp-org:device:MediaRenderer:1

        """.trimIndent().replace("\n", "\r\n")
        val byebye = """
            NOTIFY * HTTP/1.1
            HOST: 239.255.255.250:1900
            NT: urn:schemas-upnp-org:device:MediaRenderer:1
            NTS: ssdp:byebye
            USN: uuid:aurora-box-123::urn:schemas-upnp-org:device:MediaRenderer:1

        """.trimIndent().replace("\n", "\r\n")
        assertTrue(SsdpDiscovery.isRenderer(SsdpDiscovery.parse(alive)!!))
        assertTrue(SsdpDiscovery.parse(byebye)!!.isByeBye)
        assertFalse(SsdpDiscovery.parse(searchResponse)!!.isByeBye)
    }

    @Test
    fun `description xml 取出设备名并识别 AirMirror 自己`() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <root><device>
              <friendlyName>客厅极光盒子 &amp; 投屏</friendlyName>
              <manufacturer>Tencent</manufacturer>
              <modelName>Aurora Box</modelName>
            </device></root>
        """.trimIndent()
        val description = SsdpDiscovery.parseDescription(xml)
        assertEquals("客厅极光盒子 & 投屏", description?.friendlyName)
        assertFalse(description!!.isAirMirror)

        val self = SsdpDiscovery.parseDescription(
            "<root><device><friendlyName>客厅电视</friendlyName><manufacturer>AirMirror</manufacturer></device></root>",
        )
        assertTrue(self!!.isAirMirror)
        assertNull(SsdpDiscovery.parseDescription("<root><device></device></root>"))
    }

    @Test
    fun `M-SEARCH 带齐 discover 必需头且支持三种搜索目标`() {
        val packet = SsdpDiscovery.search(SsdpDiscovery.MEDIA_RENDERER)
        assertTrue(packet.startsWith("M-SEARCH * HTTP/1.1"))
        assertTrue(packet.contains("HOST: 239.255.255.250:1900"))
        assertTrue(packet.contains("MAN: \"ssdp:discover\""))
        assertTrue(packet.contains("ST: ${SsdpDiscovery.MEDIA_RENDERER}"))
        assertTrue(SsdpDiscovery.SEARCH_TARGETS.contains(Ssdp.ST_ALL))
        assertTrue(SsdpDiscovery.SEARCH_TARGETS.contains(SsdpDiscovery.AV_TRANSPORT))
    }
}