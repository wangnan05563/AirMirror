package io.github.wangnan05563.airmirror.protocol

/**
 * 单会话控制状态机（PRD v1.2 FR-01 / FR-16）。
 *
 * 约束：
 * - IDLE → REQUESTED → GRANTED → ACTIVE → STOPPED/DENIED/ERROR；
 * - 同一会话同一时刻只允许一个方向占用（REQUESTED/GRANTED/ACTIVE 均视为占用）；
 * - 同向第二个请求 `control_busy`，反向请求 `control_direction_conflict`，不排队；
 * - requestId/nonce 一旦被接受即永久占用，停止/拒绝后复用返回 `stale_request`；
 * - 只有 ACTIVE 且 requestId+direction 匹配时才允许注入。
 */
class ControlSessionStateMachine {

    enum class State {
        IDLE,
        REQUESTED,
        GRANTED,
        ACTIVE,
        STOPPED,
        DENIED,
        ERROR,
    }

    enum class Error(val wire: String) {
        CONTROL_BUSY("control_busy"),
        CONTROL_DIRECTION_CONFLICT("control_direction_conflict"),
        STALE_REQUEST("stale_request"),
        INVALID_REQUEST("bad_payload"),
        INVALID_STATE("bad_state"),
    }

    data class Snapshot(
        val state: State = State.IDLE,
        val direction: ControlPacketCodec.Direction? = null,
        val requestId: String = "",
    )

    data class Decision(
        val ok: Boolean,
        val error: Error? = null,
        val state: State = State.IDLE,
    )

    private var current = Snapshot()
    private val usedRequestIds = HashSet<String>()
    private val usedNonces = HashSet<String>()

    @Synchronized
    fun snapshot(): Snapshot = current

    /** 只读查询：用于在冷却拦截前区分「重放」与「新请求」。 */
    @Synchronized
    fun isKnown(requestId: String, nonce: String): Boolean =
        requestId in usedRequestIds || nonce in usedNonces

    @Synchronized
    fun request(
        direction: ControlPacketCodec.Direction,
        requestId: String,
        nonce: String,
    ): Decision {
        if (!validRequestId(requestId) || !validNonce(nonce)) return reject(Error.INVALID_REQUEST)

        when (current.state) {
            State.REQUESTED, State.GRANTED, State.ACTIVE -> {
                return if (current.direction == direction) {
                    reject(Error.CONTROL_BUSY)
                } else {
                    reject(Error.CONTROL_DIRECTION_CONFLICT)
                }
            }
            else -> Unit
        }

        if (requestId in usedRequestIds || nonce in usedNonces) return reject(Error.STALE_REQUEST)

        usedRequestIds += requestId
        usedNonces += nonce
        current = Snapshot(State.REQUESTED, direction, requestId)
        return Decision(ok = true, state = current.state)
    }

    @Synchronized
    fun grant(requestId: String): Decision = transition(
        expected = State.REQUESTED,
        next = State.GRANTED,
        requestId = requestId,
    )

    @Synchronized
    fun activate(requestId: String): Decision = transition(
        expected = State.GRANTED,
        next = State.ACTIVE,
        requestId = requestId,
    )

    @Synchronized
    fun deny(requestId: String): Decision {
        if (current.state != State.REQUESTED) {
            return staleOrInvalid(requestId)
        }
        return transition(expected = State.REQUESTED, next = State.DENIED, requestId = requestId)
    }

    @Synchronized
    fun stop(requestId: String, direction: ControlPacketCodec.Direction? = null): Decision {
        if (current.state != State.REQUESTED && current.state != State.GRANTED && current.state != State.ACTIVE) {
            return staleOrInvalid(requestId)
        }
        if (direction != null && direction != current.direction) return reject(Error.INVALID_REQUEST)
        return transition(
            expected = current.state,
            next = State.STOPPED,
            requestId = requestId,
        )
    }

    @Synchronized
    fun fail(requestId: String): Decision {
        if (current.state == State.IDLE) return reject(Error.INVALID_STATE)
        return transition(expected = current.state, next = State.ERROR, requestId = requestId)
    }

    @Synchronized
    fun canInject(direction: ControlPacketCodec.Direction, requestId: String): Boolean =
        current.state == State.ACTIVE &&
            current.direction == direction &&
            current.requestId == requestId

    private fun transition(expected: State, next: State, requestId: String): Decision {
        if (current.state != expected) return staleOrInvalid(requestId)
        if (current.requestId != requestId) return staleOrInvalid(requestId)
        current = current.copy(state = next)
        return Decision(ok = true, state = next)
    }

    private fun staleOrInvalid(requestId: String): Decision =
        if (requestId in usedRequestIds) reject(Error.STALE_REQUEST) else reject(Error.INVALID_REQUEST)

    private fun reject(error: Error): Decision = Decision(ok = false, error = error, state = current.state)

    private fun validRequestId(value: String): Boolean =
        value.toByteArray(Charsets.UTF_8).size in
            ControlPacketCodec.MIN_REQUEST_ID_BYTES..ControlPacketCodec.MAX_REQUEST_ID_BYTES

    private fun validNonce(value: String): Boolean =
        value.toByteArray(Charsets.UTF_8).size in
            ControlPacketCodec.MIN_NONCE_BYTES..ControlPacketCodec.MAX_NONCE_BYTES &&
            value.matches(Regex("[A-Za-z0-9_-]+"))
}
