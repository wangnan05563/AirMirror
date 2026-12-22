package io.github.wangnan05563.airmirror.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlPacketCodecTest {

    private fun request(
        direction: String = "a2p",
        requestId: String = "req-0123456789abcdef",
        nonce: String = "nonce-0123456789abcdef",
        from: String = "phone",
    ): String = "op=control_request&direction=$direction&role=controller&from=$from&sid=session-1" +
        "&requestId=$requestId&nonce=$nonce&controllerType=phone"

    @Test
    fun requestRoundTripsAndSurvivesReservedCharacters() {
        val packet = ControlPacketCodec.decode(request(from = "a%26b%3Dc%25%E4%B8%AD").toByteArray())
            ?: error("request should decode")
        assertEquals(ControlPacketCodec.OP_REQUEST, packet.op)
        assertEquals(ControlPacketCodec.Direction.A2P, packet.direction)
        assertEquals("a&b=c%中", packet.from)
        assertEquals("req-0123456789abcdef", packet.requestId)
        assertEquals(ControlPacketCodec.ControllerType.PHONE, packet.controllerType)

        val roundTrip = ControlPacketCodec.decode(packet.encode())
        assertEquals(packet, roundTrip)
    }

    @Test
    fun percentDecodingHappensBeforeFieldSplitting() {
        // %26 不能先整体解码成 &，否则会多出一个字段；严格实现必须按原始 & 切分后再解码。
        val payload = ("op=control_request&direction=a2p&role=controller&from=a%26b&sid=s1" +
            "&requestId=req-0123456789abcdef&nonce=nonce-0123456789abcdef&controllerType=phone")
            .toByteArray()
        val packet = ControlPacketCodec.decode(payload) ?: error("request should decode")
        assertEquals("a&b", packet.from)
    }

    @Test
    fun utf8MultiByteValueIsAccepted() {
        val packet = ControlPacketCodec.decode(request(from = "%E5%AE%A2%E5%8E%85%E7%9B%92%E5%AD%90").toByteArray())
            ?: error("request should decode")
        assertEquals("客厅盒子", packet.from)
    }

    @Test
    fun duplicateKeyRejectsWholeFrame() {
        val bad = request() + "&requestId=req-0123456789abcdef"
        assertBadPayload(bad)
    }

    @Test
    fun unknownKeyRejectsWholeFrame() {
        assertBadPayload(request() + "&evil=1")
    }

    @Test
    fun overlongValueRejectsWholeFrame() {
        assertBadPayload(request(from = "a".repeat(97)))
    }

    @Test
    fun illegalEscapeAndRawPlusRejectWholeFrame() {
        assertBadPayload(request(from = "%2"))
        assertBadPayload(request(from = "a+b"))
        assertBadPayload(request(from = "%GG"))
    }

    @Test
    fun tooLargeFrameRejectsBeforeParsing() {
        val payload = request(from = "a".repeat(80)) + "&x=" + "b".repeat(100)
        assertBadPayload(payload)
    }

    @Test
    fun unknownOpIsIgnoredNotRejected() {
        assertNull(ControlPacketCodec.decode("op=takeover&from=tv".toByteArray()))
    }

    @Test
    fun globalInputIsP2aOnlyAndCarriesNoCoordinates() {
        val p2a = "op=input&direction=p2a&requestId=req-0123456789abcdef&seq=7&kind=global&action=back&t=123"
        val packet = ControlPacketCodec.decode(p2a.toByteArray()) ?: error("global should decode")
        assertEquals(ControlPacketCodec.InputKind.GLOBAL, packet.kind)
        assertEquals(ControlPacketCodec.InputAction.BACK, packet.action)

        assertBadPayload(p2a.replace("direction=p2a", "direction=a2p"))
        assertBadPayload(p2a + "&x=0.1&y=0.2")
    }

    @Test
    fun pointerInputRequiresCoordinatesAndRejectsBadDecimals() {
        val valid = "op=input&direction=a2p&requestId=req-0123456789abcdef&seq=42&kind=tap&action=down" +
            "&x=0.4231&y=0.3187&pid=0&btn=left&t=123456"
        val packet = ControlPacketCodec.decode(valid.toByteArray()) ?: error("input should decode")
        assertEquals(0.4231, packet.x!!, 0.00001)
        assertEquals(0.3187, packet.y!!, 0.00001)
        assertEquals(ControlPacketCodec.InputAction.DOWN, packet.action)

        assertBadPayload(valid.replace("x=0.4231", "x=0.42315"))
        assertBadPayload(valid.replace("x=0.4231", "x=1.2"))
        assertBadPayload(valid.replace("&x=0.4231", ""))
        assertBadEvent(valid.replace("btn=left", "btn=middle"))

        val badAction = assertThrows(ControlPacketCodec.ControlPayloadException::class.java) {
            ControlPacketCodec.decode(valid.replace("action=down", "action=back").toByteArray())
        }
        assertTrue(badAction.code.startsWith("bad_event"))
    }

    @Test
    fun unknownKindOrActionIsBadEvent() {
        val valid = "op=input&direction=a2p&requestId=req-0123456789abcdef&seq=42&kind=tap&action=down" +
            "&x=0.4&y=0.3"
        val error = assertThrows(ControlPacketCodec.ControlPayloadException::class.java) {
            ControlPacketCodec.decode(valid.replace("kind=tap", "kind=swipe").toByteArray())
        }
        assertTrue(error.code.startsWith("bad_event"))
        val badAction = assertThrows(ControlPacketCodec.ControlPayloadException::class.java) {
            ControlPacketCodec.decode(valid.replace("action=down", "action=back").toByteArray())
        }
        assertTrue(badAction.code.startsWith("bad_event"))
    }

    @Test
    fun resultAndStopValidateRequestIdAndNonce() {
        val result = "op=control_result&direction=a2p&requestId=req-0123456789abcdef" +
            "&nonce=nonce-0123456789abcdef&allow=1&reason=ok"
        assertEquals(true, ControlPacketCodec.decode(result.toByteArray())!!.allow)
        assertBadPayload(result.replace("nonce=nonce-0123456789abcdef", "nonce=short"))
        assertBadPayload(result.replace("allow=1", "allow=yes"))

        val stop = "op=control_stop&direction=a2p&requestId=req-0123456789abcdef&reason=user"
        assertEquals(ControlPacketCodec.OP_STOP, ControlPacketCodec.decode(stop.toByteArray())!!.op)
        assertBadPayload(stop.replace("reason=user", "reason=panic"))
    }

    @Test
    fun scrollInputCarriesOnlyDyAndRoundTrips() {
        val scroll = "op=input&direction=a2p&requestId=req-0123456789abcdef&seq=43" +
            "&kind=scroll&action=move&dy=3&t=123457"
        val packet = ControlPacketCodec.decode(scroll.toByteArray()) ?: error("scroll should decode")
        assertEquals(ControlPacketCodec.InputKind.SCROLL, packet.kind)
        assertEquals(3, packet.dy)
        assertNull(packet.x)
        assertNull(packet.y)

        val roundTrip = ControlPacketCodec.decode(packet.encode()) ?: error("scroll should re-encode")
        assertEquals(packet, roundTrip)

        assertBadPayload(scroll + "&x=0.1&y=0.2")
        assertBadPayload(scroll.replace("&dy=3", ""))
        assertBadPayload(scroll.replace("dy=3", "dy=11"))
        assertBadEvent(scroll.replace("action=move", "action=back"))
    }

    @Test
    fun zoomInputCarriesOnlyDyAndRoundTrips() {
        val zoom = "op=input&direction=a2p&requestId=req-0123456789abcdef&seq=46" +
            "&kind=zoom&action=move&dy=-4&t=123459"
        val packet = ControlPacketCodec.decode(zoom.toByteArray()) ?: error("zoom should decode")
        assertEquals(ControlPacketCodec.InputKind.ZOOM, packet.kind)
        assertEquals(-4, packet.dy)
        assertNull(packet.x)
        assertNull(packet.y)

        val roundTrip = ControlPacketCodec.decode(packet.encode()) ?: error("zoom should re-encode")
        assertEquals(packet, roundTrip)

        assertBadPayload(zoom + "&x=0.1&y=0.2")
        assertBadPayload(zoom.replace("&dy=-4", ""))
        assertBadPayload(zoom.replace("dy=-4", "dy=11"))
        assertBadEvent(zoom.replace("action=move", "action=back"))
    }

    @Test
    fun keyShortcutInputOnlyAcceptsWhitelistAndRoundTrips() {
        val raw = "op=input&direction=a2p&requestId=req-0123456789abcdef&seq=44" +
            "&kind=key&action=down&btn=ctrl%2Bc&t=123458"
        val packet = ControlPacketCodec.decode(raw.toByteArray()) ?: error("key should decode")
        assertEquals(ControlPacketCodec.InputKind.KEY, packet.kind)
        assertEquals(ControlPacketCodec.InputAction.DOWN, packet.action)
        assertEquals("ctrl+c", packet.btn)
        assertNull(packet.x)

        val withModifiers = ControlPacketCodec.Packet(
            op = ControlPacketCodec.OP_INPUT,
            direction = ControlPacketCodec.Direction.A2P,
            requestId = "req-0123456789abcdef",
            seq = 45,
            kind = ControlPacketCodec.InputKind.KEY,
            action = ControlPacketCodec.InputAction.DOWN,
            btn = "ctrl+shift+esc",
        )
        assertEquals(withModifiers, ControlPacketCodec.decode(withModifiers.encode()))

        assertBadPayload(raw.replace("direction=a2p", "direction=p2a"))
        assertBadEvent(raw.replace("action=down", "action=up"))
        assertBadEvent(raw.replace("btn=ctrl%2Bc", "btn=alt%2Bf4"))
        assertBadPayload(raw + "&x=0.1&y=0.2")
    }

    @Test
    fun inputStatsParsesCounters() {
        val stats = "op=input_stats&direction=p2a&requestId=req-0123456789abcdef&seq=9" +
            "&injected=8&latencyMs=42&dropped=1&badPayload=2&badEvent=3"
        val packet = ControlPacketCodec.decode(stats.toByteArray()) ?: error("stats should decode")
        assertEquals(8L, packet.injected)
        assertEquals(42L, packet.latencyMs)
        assertEquals(2L, packet.badPayload)
        assertEquals(3L, packet.badEvent)
    }

    private fun assertBadPayload(text: String) {
        val error = assertThrows(ControlPacketCodec.ControlPayloadException::class.java) {
            ControlPacketCodec.decode(text.toByteArray())
        }
        assertTrue("expected bad_payload, got ${error.code}", error.code.startsWith("bad_payload"))
    }

    private fun assertBadEvent(text: String) {
        val error = assertThrows(ControlPacketCodec.ControlPayloadException::class.java) {
            ControlPacketCodec.decode(text.toByteArray())
        }
        assertTrue("expected bad_event, got ${error.code}", error.code.startsWith("bad_event"))
    }
}
