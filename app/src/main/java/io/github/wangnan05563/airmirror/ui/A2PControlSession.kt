package io.github.wangnan05563.airmirror.ui

/**
 * A2P 控制端状态（T08574）：requestId / active / seq 的唯一持有者。
 *
 * 断线、停止、重连一律 [reset]，旧 requestId 不再复用、seq 归零；
 * 旧会话迟到的 result 由 [accept] 拒绝，避免重连后把历史授权误当成本次授权。
 */
class A2PControlSession {

    var requestId: String = ""
        private set
    var nonce: String = ""
        private set
    var active: Boolean = false
        private set
    var seq: Long = 0
        private set

    val pending: Boolean get() = requestId.isNotEmpty()

    /** 发起新请求：覆盖旧状态并把 seq 归零，天然拒绝旧队列残留。 */
    fun begin(requestId: String, nonce: String) {
        this.requestId = requestId
        this.nonce = nonce
        active = false
        seq = 0
    }

    /** 只接受当前 requestId 的应答；旧会话迟到结果返回 false。 */
    fun accept(requestId: String): Boolean =
        this.requestId.isNotEmpty() && this.requestId == requestId

    fun activate(requestId: String): Boolean {
        if (!accept(requestId)) return false
        active = true
        return true
    }

    /** 返回被清理的 requestId（可能为空串），供调用方决定是否发 control_stop。 */
    fun reset(): String {
        val id = requestId
        requestId = ""
        nonce = ""
        active = false
        seq = 0
        return id
    }

    /**
     * 输入帧序号只在 active 且 requestId 匹配时递增。
     * 断线后仍持有旧 requestId 的触摸事件拿不到序号，从源头阻止补发。
     */
    fun nextSeq(requestId: String): Long? {
        if (!active || this.requestId != requestId) return null
        seq += 1
        return seq
    }
}
