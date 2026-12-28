package io.github.wangnan05563.airmirror.protocol

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Locale

/**
 * 远程控制 CONTROL 载荷的严格编解码（PRD v1.2 §10.3.2 / FR-03）。
 *
 * 旧 [SessionControl] 只解析 `op/from/allow`，继续保留给 pause/resume/takeover 等旧指令；
 * 本对象只处理 control_request/result/stop/input/input_stats，未知 op 返回 null 供调用方忽略，
 * 已知 op 的任何非法字段整帧拒绝，不做部分注入。
 */
object ControlPacketCodec {
    // request 帧要带 from/sid/requestId/nonce/controllerType，真实设备名 + 96 字节 sid 上限时
    // 200 字节装不下（P2A 实测 bad_payload: too_large），放宽到 384：仍然只是几帧控制载荷的量级。
    const val MAX_PAYLOAD_BYTES = 384
    const val MAX_KEY_BYTES = 32
    const val MAX_VALUE_BYTES = 96
    const val MAX_REQUEST_ID_BYTES = 64
    const val MIN_REQUEST_ID_BYTES = 16
    const val MAX_NONCE_BYTES = 32
    const val MIN_NONCE_BYTES = 16
    /** 显示器数量上限：与 UI 列表和协议取值范围共用，避免两端各写一个魔法数。 */
    const val MAX_DISPLAYS = 8

    /**
     * A2P 快捷按键白名单：手机端图标面板只能发送这里列出的组合，PC 端也只注入白名单。
     * 不开放任意键码与危险系统组合（如 Alt+F4、Win+L、Ctrl+Alt+Del）。
     */
    val KEY_SHORTCUTS: Set<String> = linkedSetOf(
        // 常用编辑
        "ctrl+c", "ctrl+v", "ctrl+x", "ctrl+a", "ctrl+z", "ctrl+s",
        // 基础按键
        "esc", "tab", "enter", "backspace", "delete", "space",
        // 方向与翻页
        "up", "down", "left", "right", "home", "end", "pageup", "pagedown",
        // 系统与浏览器
        "alt+tab", "win+d", "ctrl+shift+esc", "ctrl+t", "ctrl+w", "ctrl+shift+t", "f5", "f11",
    )

    const val OP_REQUEST = "control_request"
    const val OP_RESULT = "control_result"
    const val OP_STOP = "control_stop"
    const val OP_INPUT = "input"
    const val OP_STATS = "input_stats"
    const val OP_DISPLAY_LIST = "display_list"
    const val OP_DISPLAY_SWITCH = "display_switch"
    const val OP_SYNC_STATE = "sync_state"

    private val KNOWN_OPS = setOf(
        OP_REQUEST, OP_RESULT, OP_STOP, OP_INPUT, OP_STATS, OP_DISPLAY_LIST, OP_DISPLAY_SWITCH, OP_SYNC_STATE,
    )

    private val COMMON_KEYS = setOf("op", "direction", "requestId")
    private val REQUEST_KEYS = COMMON_KEYS + setOf("role", "from", "sid", "nonce", "controllerType")
    private val RESULT_KEYS = COMMON_KEYS + setOf("nonce", "allow", "reason")
    private val STOP_KEYS = COMMON_KEYS + setOf("reason")
    private val INPUT_KEYS = COMMON_KEYS + setOf("seq", "kind", "action", "x", "y", "pid", "btn", "dy", "t")
    private val STATS_KEYS = COMMON_KEYS + setOf("seq", "injected", "latencyMs", "dropped", "badPayload", "badEvent")
    private val DISPLAY_LIST_KEYS = COMMON_KEYS + setOf("count", "current")
    private val DISPLAY_SWITCH_KEYS = COMMON_KEYS + setOf("index")
    private val SYNC_STATE_KEYS = COMMON_KEYS + setOf("active", "mode", "role", "group", "count")

    private val UNRESERVED =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_.~".toSet()

    enum class Direction(val wire: String, val capabilityBit: Int) {
        A2P("a2p", Handshake.Capability.CONTROL_A2P),
        P2A("p2a", Handshake.Capability.CONTROL_P2A);

        companion object {
            fun parse(value: String): Direction =
                entries.firstOrNull { it.wire == value } ?: throw ControlPayloadException("bad_payload: direction=$value")
        }
    }

    enum class Role(val wire: String) {
        CONTROLLER("controller"),
        CONTROLLED("controlled");

        companion object {
            fun parse(value: String): Role =
                entries.firstOrNull { it.wire == value } ?: throw ControlPayloadException("bad_payload: role=$value")
        }
    }

    enum class ControllerType(val wire: String) {
        PHONE("phone"),
        TABLET("tablet"),
        DESKTOP("desktop"),
        TV("tv");

        companion object {
            fun parse(value: String): ControllerType =
                entries.firstOrNull { it.wire == value }
                    ?: throw ControlPayloadException("bad_payload: controllerType=$value")
        }
    }

    enum class InputKind(val wire: String) {
        TAP("tap"),
        DRAG("drag"),
        LONG("long"),
        SCROLL("scroll"),
        /** A2P 双指捏合缩放：PC 端映射 Ctrl+滚轮，dy 正数缩小、负数放大（与滚轮方向一致）。 */
        ZOOM("zoom"),
        BUTTON("button"),
        GLOBAL("global"),
        KEY("key");

        companion object {
            fun parse(value: String): InputKind =
                entries.firstOrNull { it.wire == value } ?: throw ControlPayloadException("bad_event: kind=$value")
        }
    }

    /** `sync_state` 的同步模式 wire 值（PRD §6.2：master/broadcast）。 */
    enum class SyncStateMode(val wire: String) {
        MASTER("master"),
        BROADCAST("broadcast");

        companion object {
            fun parse(value: String): SyncStateMode =
                entries.firstOrNull { it.wire == value } ?: throw ControlPayloadException("bad_payload: sync mode=$value")
        }
    }

    /** `sync_state` 的被控端角色 wire 值（全广播成员统一为 member）。 */
    enum class SyncRouteRole(val wire: String) {
        MASTER("master"),
        SLAVE("slave"),
        MEMBER("member");

        companion object {
            fun parse(value: String): SyncRouteRole =
                entries.firstOrNull { it.wire == value } ?: throw ControlPayloadException("bad_payload: sync role=$value")
        }
    }

    enum class InputAction(val wire: String) {
        DOWN("down"),
        MOVE("move"),
        UP("up"),
        CANCEL("cancel"),
        BACK("back"),
        HOME("home"),
        RECENTS("recents");

        companion object {
            fun parse(value: String): InputAction =
                entries.firstOrNull { it.wire == value } ?: throw ControlPayloadException("bad_event: action=$value")
        }
    }

    data class Packet(
        val op: String,
        val direction: Direction? = null,
        val role: Role? = null,
        val from: String = "",
        val sid: String = "",
        val requestId: String = "",
        val nonce: String = "",
        val controllerType: ControllerType? = null,
        val allow: Boolean? = null,
        val reason: String = "",
        val seq: Long? = null,
        val kind: InputKind? = null,
        val action: InputAction? = null,
        val x: Double? = null,
        val y: Double? = null,
        val pid: Int? = null,
        val btn: String = "",
        val dy: Int? = null,
        val t: Long? = null,
        val injected: Long? = null,
        val latencyMs: Long? = null,
        val dropped: Long? = null,
        val badPayload: Long? = null,
        val badEvent: Long? = null,
        val count: Int? = null,
        val current: Int? = null,
        val index: Int? = null,
        val syncActive: Boolean? = null,
        val syncMode: SyncStateMode? = null,
        val syncRole: SyncRouteRole? = null,
        val syncGroup: Int? = null,
        val syncCount: Int? = null,
    ) {
        /** 编码为线协议 CONTROL 载荷；字段顺序固定，方便日志与跨端测试向量复核。 */
        fun encode(): ByteArray {
            val fields = LinkedHashMap<String, String>()
            fields["op"] = op
            direction?.let { fields["direction"] = it.wire }
            fillOpFields(fields)
            return fields.entries.joinToString("&") { (key, value) -> "$key=${escape(value)}" }
                .toByteArray(Charsets.UTF_8)
        }

        private fun fillOpFields(fields: MutableMap<String, String>) {
            when (op) {
                OP_REQUEST -> fillRequestFields(fields)
                OP_RESULT -> fillResultFields(fields)
                OP_STOP -> fillStopFields(fields)
                OP_INPUT -> fillInputFields(fields)
                OP_STATS -> fillStatsFields(fields)
                OP_DISPLAY_LIST -> fillDisplayListFields(fields)
                OP_DISPLAY_SWITCH -> fillDisplaySwitchFields(fields)
                OP_SYNC_STATE -> fillSyncStateFields(fields)
                else -> throw ControlPayloadException("bad_payload: unknown op=$op")
            }
        }

        private fun fillRequestFields(fields: MutableMap<String, String>) {
            fields["role"] = (role ?: Role.CONTROLLER).wire
            putRequired(fields, "from", from)
            putRequired(fields, "sid", sid)
            putRequired(fields, "requestId", requestId)
            putRequired(fields, "nonce", nonce)
            fields["controllerType"] = (controllerType
                ?: throw ControlPayloadException("bad_payload: controllerType missing")).wire
        }

        private fun fillResultFields(fields: MutableMap<String, String>) {
            putRequired(fields, "requestId", requestId)
            putRequired(fields, "nonce", nonce)
            fields["allow"] = if (allow == true) "1" else "0"
            fields["reason"] = reason.ifEmpty { if (allow == true) "ok" else "denied" }
        }

        private fun fillStopFields(fields: MutableMap<String, String>) {
            putRequired(fields, "requestId", requestId)
            fields["reason"] = reason.ifEmpty { "user" }
        }

        private fun fillInputFields(fields: MutableMap<String, String>) {
            putRequired(fields, "requestId", requestId)
            putRequired(fields, "seq", seq?.toString() ?: throw ControlPayloadException("bad_payload: seq missing"))
            val eventKind = kind ?: throw ControlPayloadException("bad_payload: kind missing")
            fields["kind"] = eventKind.wire
            fields["action"] = (action ?: throw ControlPayloadException("bad_payload: action missing")).wire
            fillInputPayload(fields, eventKind)
            pid?.let { fields["pid"] = it.toString() }
            if (btn.isNotEmpty()) fields["btn"] = btn
            // SCROLL/ZOOM 的 dy 已由 fillInputPayload 校验并写入；其余类型允许携带同键，这里重复写同值无副作用。
            dy?.let { fields["dy"] = it.toString() }
            t?.let { fields["t"] = it.toString() }
        }

        private fun fillInputPayload(fields: MutableMap<String, String>, eventKind: InputKind) {
            when (eventKind) {
                InputKind.GLOBAL -> {
                    if (x != null || y != null) throw ControlPayloadException("bad_payload: global has coordinates")
                }
                InputKind.SCROLL -> {
                    if (x != null || y != null) throw ControlPayloadException("bad_payload: scroll has coordinates")
                    fields["dy"] = (dy ?: throw ControlPayloadException("bad_payload: dy missing")).toString()
                }
                InputKind.ZOOM -> {
                    if (x != null || y != null) throw ControlPayloadException("bad_payload: zoom has coordinates")
                    fields["dy"] = (dy ?: throw ControlPayloadException("bad_payload: dy missing")).toString()
                }
                InputKind.KEY -> {
                    if (x != null || y != null) throw ControlPayloadException("bad_payload: key has coordinates")
                }
                else -> {
                    fields["x"] = formatCoordinate(x ?: throw ControlPayloadException("bad_payload: x missing"))
                    fields["y"] = formatCoordinate(y ?: throw ControlPayloadException("bad_payload: y missing"))
                }
            }
        }

        private fun fillStatsFields(fields: MutableMap<String, String>) {
            putRequired(fields, "requestId", requestId)
            putRequired(fields, "seq", seq?.toString() ?: throw ControlPayloadException("bad_payload: seq missing"))
            injected?.let { fields["injected"] = it.toString() }
            latencyMs?.let { fields["latencyMs"] = it.toString() }
            dropped?.let { fields["dropped"] = it.toString() }
            badPayload?.let { fields["badPayload"] = it.toString() }
            badEvent?.let { fields["badEvent"] = it.toString() }
        }

        private fun fillDisplayListFields(fields: MutableMap<String, String>) {
            putRequired(fields, "requestId", requestId)
            fields["count"] = (count ?: throw ControlPayloadException("bad_payload: count missing")).toString()
            fields["current"] = (current ?: throw ControlPayloadException("bad_payload: current missing")).toString()
        }

        private fun fillDisplaySwitchFields(fields: MutableMap<String, String>) {
            putRequired(fields, "requestId", requestId)
            fields["index"] = (index ?: throw ControlPayloadException("bad_payload: index missing")).toString()
        }

        private fun fillSyncStateFields(fields: MutableMap<String, String>) {
            putRequired(fields, "requestId", requestId)
            fields["active"] = if ((syncActive ?: throw ControlPayloadException("bad_payload: active missing"))) "1" else "0"
            fields["mode"] = (syncMode ?: throw ControlPayloadException("bad_payload: mode missing")).wire
            fields["role"] = (syncRole ?: throw ControlPayloadException("bad_payload: role missing")).wire
            val group = syncGroup ?: throw ControlPayloadException("bad_payload: group missing")
            val count = syncCount ?: throw ControlPayloadException("bad_payload: count missing")
            if (group !in 0..MAX_SYNC_GROUP || count !in 0..MAX_SYNC_GROUP) {
                throw ControlPayloadException("bad_payload: sync group/count out of range")
            }
            if (count > group) throw ControlPayloadException("bad_payload: count > group")
            fields["group"] = group.toString()
            fields["count"] = count.toString()
        }
    }

    /** 已知 op 但字段非法时抛出；[code] 统一为 bad_payload/bad_event，调用方据此计数。 */
    class ControlPayloadException(val code: String) : IllegalArgumentException(code)

    /**
     * 解析 CONTROL 载荷。未知 op 返回 null（老端规则：忽略，不影响投屏）；
     * 已知 op 的任一字段非法抛 [ControlPayloadException]，整帧拒绝。
     */
    fun decode(payload: ByteArray): Packet? {
        if (payload.size > MAX_PAYLOAD_BYTES) throw ControlPayloadException("bad_payload: too_large")
        val fields = parseFields(payload)
        val op = fields["op"] ?: throw ControlPayloadException("bad_payload: op missing")
        if (op !in KNOWN_OPS) return null
        val allowed = when (op) {
            OP_REQUEST -> REQUEST_KEYS
            OP_RESULT -> RESULT_KEYS
            OP_STOP -> STOP_KEYS
            OP_INPUT -> INPUT_KEYS
            OP_DISPLAY_LIST -> DISPLAY_LIST_KEYS
            OP_DISPLAY_SWITCH -> DISPLAY_SWITCH_KEYS
            OP_SYNC_STATE -> SYNC_STATE_KEYS
            else -> STATS_KEYS
        }
        for (key in fields.keys) {
            if (key !in allowed) throw ControlPayloadException("bad_payload: unknown_key=$key")
        }
        return when (op) {
            OP_REQUEST -> decodeRequest(fields)
            OP_RESULT -> decodeResult(fields)
            OP_STOP -> decodeStop(fields)
            OP_INPUT -> decodeInput(fields)
            OP_DISPLAY_LIST -> decodeDisplayList(fields)
            OP_DISPLAY_SWITCH -> decodeDisplaySwitch(fields)
            OP_SYNC_STATE -> decodeSyncState(fields)
            else -> decodeStats(fields)
        }
    }

    private fun decodeSyncState(fields: Map<String, String>): Packet {
        val direction = Direction.parse(required(fields, "direction"))
        val requestId = required(fields, "requestId").also { validateRequestId(it) }
        val active = boolean(fields, "active")
        val mode = SyncStateMode.parse(required(fields, "mode"))
        val role = SyncRouteRole.parse(required(fields, "role"))
        val group = integer(required(fields, "group"), "group", 0, MAX_SYNC_GROUP)
        val count = integer(required(fields, "count"), "count", 0, MAX_SYNC_GROUP)
        if (count > group) throw ControlPayloadException("bad_payload: count > group")
        return Packet(
            op = OP_SYNC_STATE,
            direction = direction,
            requestId = requestId,
            syncActive = active,
            syncMode = mode,
            syncRole = role,
            syncGroup = group,
            syncCount = count,
        )
    }

    private fun decodeDisplayList(fields: Map<String, String>): Packet {
        val direction = Direction.parse(required(fields, "direction"))
        val requestId = required(fields, "requestId").also { validateRequestId(it) }
        val count = integer(required(fields, "count"), "count", 1, MAX_DISPLAYS)
        val current = integer(required(fields, "current"), "current", 0, MAX_DISPLAYS - 1)
        if (current >= count) throw ControlPayloadException("bad_payload: current out of range")
        return Packet(
            op = OP_DISPLAY_LIST,
            direction = direction,
            requestId = requestId,
            count = count,
            current = current,
        )
    }

    private fun decodeDisplaySwitch(fields: Map<String, String>): Packet {
        val direction = Direction.parse(required(fields, "direction"))
        val requestId = required(fields, "requestId").also { validateRequestId(it) }
        val index = integer(required(fields, "index"), "index", 0, MAX_DISPLAYS - 1)
        return Packet(
            op = OP_DISPLAY_SWITCH,
            direction = direction,
            requestId = requestId,
            index = index,
        )
    }

    private fun decodeRequest(fields: Map<String, String>): Packet {
        val direction = Direction.parse(required(fields, "direction"))
        val role = Role.parse(required(fields, "role"))
        if (role != Role.CONTROLLER) throw ControlPayloadException("bad_payload: role must be controller")
        val requestId = required(fields, "requestId").also { validateRequestId(it) }
        val nonce = required(fields, "nonce").also { validateNonce(it) }
        val from = required(fields, "from").also { validateText(it, "from", 64) }
        val sid = required(fields, "sid").also { validateText(it, "sid", 64) }
        val controllerType = ControllerType.parse(required(fields, "controllerType"))
        return Packet(
            op = OP_REQUEST,
            direction = direction,
            role = role,
            from = from,
            sid = sid,
            requestId = requestId,
            nonce = nonce,
            controllerType = controllerType,
        )
    }

    private fun decodeResult(fields: Map<String, String>): Packet {
        val direction = Direction.parse(required(fields, "direction"))
        val requestId = required(fields, "requestId").also { validateRequestId(it) }
        val nonce = required(fields, "nonce").also { validateNonce(it) }
        val allow = boolean(fields, "allow")
        val reason = required(fields, "reason").also { validateText(it, "reason", 32) }
        return Packet(
            op = OP_RESULT,
            direction = direction,
            requestId = requestId,
            nonce = nonce,
            allow = allow,
            reason = reason,
        )
    }

    private fun decodeStop(fields: Map<String, String>): Packet {
        val direction = Direction.parse(required(fields, "direction"))
        val requestId = required(fields, "requestId").also { validateRequestId(it) }
        val reason = required(fields, "reason")
        if (reason !in STOP_REASONS) throw ControlPayloadException("bad_payload: stop reason=$reason")
        return Packet(
            op = OP_STOP,
            direction = direction,
            requestId = requestId,
            reason = reason,
        )
    }

    private fun decodeInput(fields: Map<String, String>): Packet {
        val direction = Direction.parse(required(fields, "direction"))
        val requestId = required(fields, "requestId").also { validateRequestId(it) }
        val seq = uint32(fields, "seq")
        val kind = InputKind.parse(required(fields, "kind"))
        val action = InputAction.parse(required(fields, "action"))
        validateInputKind(direction, kind, action, fields)
        val x = fields["x"]?.let { coordinate(it, "x") }
        val y = fields["y"]?.let { coordinate(it, "y") }
        requirePointerCoordinates(kind, x, y)
        val pid = fields["pid"]?.let { integer(it, "pid", 0, 1) }
        val btn = fields["btn"].orEmpty().also {
            if (it.isNotEmpty() && it !in BUTTONS && kind != InputKind.KEY) {
                throw ControlPayloadException("bad_event: btn=$it")
            }
        }
        val dy = fields["dy"]?.let { integer(it, "dy", -10, 10) }
        if ((kind == InputKind.SCROLL || kind == InputKind.ZOOM) && dy == null) {
            throw ControlPayloadException("bad_payload: dy missing")
        }
        val t = fields["t"]?.let { uint32(it, "t") }
        return Packet(
            op = OP_INPUT,
            direction = direction,
            requestId = requestId,
            seq = seq,
            kind = kind,
            action = action,
            x = x,
            y = y,
            pid = pid,
            btn = btn,
            dy = dy,
            t = t,
        )
    }

    private fun validateInputKind(
        direction: Direction,
        kind: InputKind,
        action: InputAction,
        fields: Map<String, String>,
    ) {
        when (kind) {
            InputKind.GLOBAL -> {
                if (direction != Direction.P2A) throw ControlPayloadException("bad_payload: global only p2a")
                if (action !in GLOBAL_ACTIONS) throw ControlPayloadException("bad_event: action=$action")
                if ("x" in fields || "y" in fields) throw ControlPayloadException("bad_payload: global has coordinates")
            }
            InputKind.SCROLL -> {
                if (action !in POINTER_ACTIONS) throw ControlPayloadException("bad_event: action=$action")
                if ("x" in fields || "y" in fields) throw ControlPayloadException("bad_payload: scroll has coordinates")
            }
            InputKind.ZOOM -> {
                if (action !in POINTER_ACTIONS) throw ControlPayloadException("bad_event: action=$action")
                if ("x" in fields || "y" in fields) throw ControlPayloadException("bad_payload: zoom has coordinates")
            }
            InputKind.KEY -> {
                if (direction != Direction.A2P) throw ControlPayloadException("bad_payload: key only a2p")
                if (action != InputAction.DOWN) throw ControlPayloadException("bad_event: action=$action")
                if ("x" in fields || "y" in fields) throw ControlPayloadException("bad_payload: key has coordinates")
                val combo = fields["btn"].orEmpty()
                if (combo !in KEY_SHORTCUTS) throw ControlPayloadException("bad_event: btn=$combo")
            }
            else -> if (action !in POINTER_ACTIONS) throw ControlPayloadException("bad_event: action=$action")
        }
    }

    private fun requirePointerCoordinates(kind: InputKind, x: Double?, y: Double?) {
        if (kind != InputKind.GLOBAL && kind != InputKind.SCROLL && kind != InputKind.ZOOM &&
            kind != InputKind.KEY && (x == null || y == null)
        ) {
            throw ControlPayloadException("bad_payload: x/y missing")
        }
    }

    private fun decodeStats(fields: Map<String, String>): Packet {
        val direction = Direction.parse(required(fields, "direction"))
        val requestId = required(fields, "requestId").also { validateRequestId(it) }
        val seq = uint32(fields, "seq")
        return Packet(
            op = OP_STATS,
            direction = direction,
            requestId = requestId,
            seq = seq,
            injected = fields["injected"]?.let { uint32(it, "injected") },
            latencyMs = fields["latencyMs"]?.let { uint32(it, "latencyMs") },
            dropped = fields["dropped"]?.let { uint32(it, "dropped") },
            badPayload = fields["badPayload"]?.let { uint32(it, "badPayload") },
            badEvent = fields["badEvent"]?.let { uint32(it, "badEvent") },
        )
    }

    private fun parseFields(payload: ByteArray): Map<String, String> {
        val fields = LinkedHashMap<String, String>()
        var start = 0
        while (start <= payload.size) {
            val amp = indexOf(payload, '&'.code.toByte(), start, payload.size)
            val end = if (amp < 0) payload.size else amp
            if (end == start) throw ControlPayloadException("bad_payload: empty segment")
            val eq = indexOf(payload, '='.code.toByte(), start, end)
            if (eq < 0) throw ControlPayloadException("bad_payload: missing '='")
            val key = decodeComponent(payload, start, eq, MAX_KEY_BYTES)
            val value = decodeComponent(payload, eq + 1, end, MAX_VALUE_BYTES)
            if (key.isEmpty()) throw ControlPayloadException("bad_payload: empty key")
            if (fields.put(key, value) != null) throw ControlPayloadException("bad_payload: duplicate key=$key")
            if (amp < 0) break
            start = amp + 1
        }
        return fields
    }

    private fun decodeComponent(payload: ByteArray, from: Int, to: Int, maxBytes: Int): String {
        val out = ByteArrayOutputStream(to - from)
        var index = from
        while (index < to) {
            val byte = payload[index].toInt() and 0xFF
            when {
                byte == '%'.code -> {
                    if (index + 2 >= to) throw ControlPayloadException("bad_payload: truncated escape")
                    val hi = hex(payload[index + 1].toInt() and 0xFF)
                    val lo = hex(payload[index + 2].toInt() and 0xFF)
                    out.write((hi shl 4) or lo)
                    index += 3
                }
                byte < 0x80 && byte.toChar() in UNRESERVED -> {
                    out.write(byte)
                    index++
                }
                else -> throw ControlPayloadException("bad_payload: illegal raw byte")
            }
        }
        if (out.size() > maxBytes) throw ControlPayloadException("bad_payload: component too long")
        val bytes = out.toByteArray()
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: CharacterCodingException) {
            throw ControlPayloadException("bad_payload: invalid utf8")
        }
    }

    private fun hex(byte: Int): Int = when (byte) {
        in '0'.code..'9'.code -> byte - '0'.code
        in 'A'.code..'F'.code -> byte - 'A'.code + 10
        in 'a'.code..'f'.code -> byte - 'a'.code + 10
        else -> throw ControlPayloadException("bad_payload: invalid escape")
    }

    private fun indexOf(payload: ByteArray, needle: Byte, from: Int, to: Int): Int {
        for (index in from until to) if (payload[index] == needle) return index
        return -1
    }

    private fun required(fields: Map<String, String>, key: String): String =
        fields[key]?.takeIf { it.isNotEmpty() } ?: throw ControlPayloadException("bad_payload: $key missing")

    private fun validateText(value: String, key: String, maxBytes: Int) {
        if (value.toByteArray(Charsets.UTF_8).size > maxBytes) {
            throw ControlPayloadException("bad_payload: $key too long")
        }
    }

    private fun validateRequestId(value: String) {
        val size = value.toByteArray(Charsets.UTF_8).size
        if (size !in MIN_REQUEST_ID_BYTES..MAX_REQUEST_ID_BYTES) {
            throw ControlPayloadException("bad_payload: requestId length")
        }
    }

    private fun validateNonce(value: String) {
        val size = value.toByteArray(Charsets.UTF_8).size
        if (size !in MIN_NONCE_BYTES..MAX_NONCE_BYTES || !value.matches(Regex("[A-Za-z0-9_-]+"))) {
            throw ControlPayloadException("bad_payload: nonce")
        }
    }

    private fun boolean(fields: Map<String, String>, key: String): Boolean =
        when (required(fields, key)) {
            "1" -> true
            "0" -> false
            else -> throw ControlPayloadException("bad_payload: $key must be 0/1")
        }

    private fun uint32(fields: Map<String, String>, key: String): Long =
        uint32(required(fields, key), key)

    private fun uint32(value: String, key: String): Long {
        if (value.isEmpty() || value.any { it !in '0'..'9' }) {
            throw ControlPayloadException("bad_payload: $key not uint32")
        }
        val parsed = value.toLongOrNull() ?: throw ControlPayloadException("bad_payload: $key not uint32")
        if (parsed > 0xFFFFFFFFL) throw ControlPayloadException("bad_payload: $key out of range")
        return parsed
    }

    private fun integer(value: String, key: String, min: Int, max: Int): Int {
        val parsed = value.toIntOrNull() ?: throw ControlPayloadException("bad_payload: $key not integer")
        if (parsed !in min..max) throw ControlPayloadException("bad_payload: $key out of range")
        return parsed
    }

    private fun coordinate(value: String, key: String): Double {
        if (!COORDINATE.matches(value)) throw ControlPayloadException("bad_payload: $key invalid")
        val parsed = value.toDoubleOrNull() ?: throw ControlPayloadException("bad_payload: $key invalid")
        if (parsed !in 0.0..1.0) throw ControlPayloadException("bad_payload: $key out of range")
        return parsed
    }

    private fun formatCoordinate(value: Double): String {
        if (value !in 0.0..1.0) throw ControlPayloadException("bad_payload: coordinate out of range")
        val text = String.format(Locale.US, "%.4f", value).trimEnd('0').trimEnd('.')
        return if (text.isEmpty() || text == "-0") "0" else text
    }

    private fun putRequired(fields: MutableMap<String, String>, key: String, value: String) {
        if (value.isEmpty()) throw ControlPayloadException("bad_payload: $key missing")
        fields[key] = value
    }

    private fun escape(value: String): String = buildString {
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val numeric = byte.toInt() and 0xFF
            if (numeric < 0x80 && numeric.toChar() in UNRESERVED) append(numeric.toChar())
            else append('%').append("%02X".format(numeric))
        }
    }

    private const val MAX_SYNC_GROUP = 9

    private val STOP_REASONS = setOf(
        "user", "timeout", "lock", "error", "conflict", "projection_revoked", "accessibility_revoked",
    )
    private val GLOBAL_ACTIONS = setOf(InputAction.BACK, InputAction.HOME, InputAction.RECENTS)
    private val POINTER_ACTIONS = setOf(InputAction.DOWN, InputAction.MOVE, InputAction.UP, InputAction.CANCEL)
    private val BUTTONS = setOf("left", "right")
    private val COORDINATE = Regex("^(?:0(?:\\.\\d{1,4})?|1(?:\\.0{1,4})?)$")
}
