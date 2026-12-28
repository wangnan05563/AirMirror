package io.github.wangnan05563.airmirror.pc.receiver

import io.github.wangnan05563.airmirror.protocol.Auth
import io.github.wangnan05563.airmirror.protocol.CodeAnchor
import io.github.wangnan05563.airmirror.protocol.Handshake
import io.github.wangnan05563.airmirror.protocol.KeyExchange
import io.github.wangnan05563.airmirror.protocol.MediaCipher
import io.github.wangnan05563.airmirror.protocol.Protocol
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.IOException
import java.net.Socket

/**
 * PC 作为接收端（服务端）的一条私有通道连接。
 *
 * 与 Android `net/StreamConnection.acceptAsServer` 同口径，差异只有两处：
 * 密钥角色互换（我们读 clientToServer、写 serverToClient），以及投屏码由 PC 自己 mint。
 * 帧的字节格式、身份锚与 AES-256-GCM 全部来自 protocol-core，两端不需要第二套实现。
 */
class PcReceiverConnection(private val socket: Socket) : Closeable {

    private val input = BufferedInputStream(socket.getInputStream())
    private val output = BufferedOutputStream(socket.getOutputStream())
    private var writeCipher: MediaCipher? = null
    private var readCipher: MediaCipher? = null

    val secure: Boolean get() = writeCipher != null

    init {
        runCatching { socket.tcpNoDelay = true }
    }

    class Session(
        val peerName: String,
        val deviceId: String,
        /** 双方协商交集（supportedCapabilities and hello.capabilities）。 */
        val capabilities: Int,
        val protocolVersion: Int,
        val anchored: Boolean,
        /** 对端（客户端）在 HELLO 中声明的原始能力位，用于判断对端真实能力而不是交集。 */
        val peerCapabilities: Int = 0,
    )

    /**
     * HELLO → HELLO_ACK → AUTH → AUTH_RESULT 全流程。
     * 身份锚在 HELLO 阶段就校验：对端签的码与本机当前码对不上，直接 ERROR 关闭，
     * 不给它留一条「能握手但解不开」的假连接。
     */
    fun acceptSession(
        deviceName: String,
        codes: PcPairingCode,
        supportedCapabilities: Int,
        handshakeTimeoutMs: Int = 30_000,
        authTimeoutMs: Int = 30_000,
    ): Session {
        socket.soTimeout = handshakeTimeoutMs
        val helloFrame = Protocol.read(input, Protocol.HANDSHAKE_MAX_PAYLOAD)
            ?: throw IOException("connection closed before HELLO")
        if (helloFrame.type != Protocol.Type.HELLO) {
            throw Handshake.HandshakeException("expected HELLO, got ${helloFrame.type}")
        }
        val hello = Handshake.Hello.decode(helloFrame.payload)
        if (codes.isLocked()) {
            send(Protocol.Frame(Protocol.Type.ERROR, payload = "locked".toByteArray(Charsets.UTF_8)))
            throw Handshake.HandshakeException("pairing locked after repeated failures")
        }
        val accepted = try {
            Handshake.accept(hello, deviceName, supportedCapabilities)
        } catch (e: Handshake.HandshakeException) {
            send(
                Protocol.Frame(
                    Protocol.Type.ERROR,
                    payload = e.message.orEmpty().toByteArray(Charsets.UTF_8),
                )
            )
            throw e
        }
        val credentials = codes.candidates()
        val matched = matchedCredential(hello, credentials, codes)
        val myKey = KeyExchange.generate()
        val peerKeyShare = hello.keyShare
        val ack = Handshake.HelloAck(
            accepted.chosenVersion,
            accepted.capabilities,
            deviceName,
            if (peerKeyShare != null) myKey.publicSpki else null,
            if (matched != null && peerKeyShare != null) {
                CodeAnchor.serverProof(matched, peerKeyShare, myKey.publicSpki)
            } else {
                null
            },
            // 与 Android StreamConnection.acceptAsServer 同口径：携带服务端完整能力位（不与 HELLO 求交）。
            supportedCapabilities,
        )
        send(Protocol.Frame(Protocol.Type.HELLO_ACK, payload = ack.encode()))
        if (peerKeyShare != null && ack.keyShare != null) {
            enableEncryption(
                myPrivate = myKey.privateKey,
                peerPublicSpki = peerKeyShare,
                clientPublicSpki = peerKeyShare,
                serverPublicSpki = myKey.publicSpki,
                protocolVersion = ack.chosenVersion,
                anchor = matched,
            )
        }

        socket.soTimeout = authTimeoutMs
        val auth = readAuthRequest()
        if (auth.resume) {
            reject("resume_unsupported")
            throw Handshake.HandshakeException("resume not supported by PC receiver")
        }
        when (codes.submit(auth.credential)) {
            PcPairingCode.Outcome.ACCEPTED -> Unit
            PcPairingCode.Outcome.LOCKED -> {
                reject("locked")
                throw Handshake.HandshakeException("pairing attempts exhausted")
            }
            else -> {
                reject("bad_code")
                throw Handshake.HandshakeException("pairing code refused")
            }
        }
        send(Protocol.Frame(Protocol.Type.AUTH_RESULT, payload = Auth.result(true, "")))
        socket.soTimeout = 0
        return Session(hello.deviceName, auth.deviceId, ack.capabilities, ack.chosenVersion, secure, hello.capabilities)
    }

    /** AUTH 之前可能先来 PING（Android 端 keepalive 已启动），忽略它继续等；其余帧按协议错误处理。 */
    private fun readAuthRequest(): Auth.Request {
        while (true) {
            val frame = receive() ?: throw IOException("connection closed during auth")
            when (frame.type) {
                Protocol.Type.AUTH -> return Auth.parseRequest(frame.payload)
                Protocol.Type.PING -> send(Protocol.Frame(Protocol.Type.PONG, payload = frame.payload))
                Protocol.Type.ERROR -> throw Handshake.HandshakeException(String(frame.payload, Charsets.UTF_8))
                else -> Unit
            }
        }
    }

    private fun reject(reason: String) {
        runCatching { send(Protocol.Frame(Protocol.Type.AUTH_RESULT, payload = Auth.result(false, reason))) }
        runCatching { output.flush() }
    }

    @Synchronized
    fun send(frame: Protocol.Frame) {
        val cipher = writeCipher
        if (cipher == null || frame.type in PLAIN_TYPES) {
            Protocol.write(output, frame)
            return
        }
        require(frame.payload.size + cipher.overhead <= Protocol.MAX_PAYLOAD) {
            "payload too large: ${frame.payload.size}"
        }
        Protocol.write(
            output,
            frame.copy(flags = frame.flags or Protocol.Flags.ENCRYPTED, payload = cipher.seal(frame)),
        )
    }

    fun receive(): Protocol.Frame? {
        val frame = Protocol.read(input) ?: return null
        val cipher = readCipher
        if (frame.flags and Protocol.Flags.ENCRYPTED != 0) {
            if (cipher == null) throw Protocol.ProtocolException("encrypted frame on an unencrypted session")
            return frame.copy(flags = frame.flags and Protocol.Flags.ENCRYPTED.inv(), payload = cipher.open(frame))
        }
        // 已加密会话里出现明文媒体/控制帧 = 链路被插帧，直接判协议错误而不是照单全收
        if (cipher != null && frame.type !in PLAIN_TYPES) {
            throw Protocol.ProtocolException("plain ${frame.type} on an encrypted session")
        }
        return frame
    }

    fun setReadTimeout(timeoutMs: Int) {
        socket.soTimeout = timeoutMs
    }

    override fun close() {
        runCatching { output.flush() }
        runCatching { socket.close() }
    }

    private fun enableEncryption(
        myPrivate: java.security.PrivateKey,
        peerPublicSpki: ByteArray,
        clientPublicSpki: ByteArray,
        serverPublicSpki: ByteArray,
        protocolVersion: Int,
        anchor: String?,
    ) {
        val secret = KeyExchange.sharedSecret(myPrivate, KeyExchange.decodePublic(peerPublicSpki))
        val keys = KeyExchange.sessionKeys(
            secret,
            clientPublicSpki,
            serverPublicSpki,
            protocolVersion,
            anchor?.let(CodeAnchor::anchorTag),
        )
        secret.fill(0)
        val fromClient = MediaCipher(keys.clientToServer)
        val fromServer = MediaCipher(keys.serverToClient)
        keys.clientToServer.fill(0)
        keys.serverToClient.fill(0)
        writeCipher = fromServer
        readCipher = fromClient
    }

    /** 服务端视角的身份锚校验，语义与 Android 侧一致。 */
    private fun matchedCredential(
        hello: Handshake.Hello,
        credentials: List<String>,
        codes: PcPairingCode,
    ): String? {
        val proof = hello.proof ?: return null
        val peerKey = hello.keyShare ?: return null
        if (credentials.isEmpty()) return null
        val matched = credentials.firstOrNull { CodeAnchor.matches(CodeAnchor.clientProof(it, peerKey), proof) }
        if (matched == null) {
            codes.noteFailure()
            send(
                Protocol.Frame(Protocol.Type.ERROR, payload = CodeAnchor.REFUSED.toByteArray(Charsets.UTF_8)),
            )
            throw Handshake.HandshakeException(CodeAnchor.REFUSED)
        }
        return matched
    }

    private companion object {
        val PLAIN_TYPES = setOf(Protocol.Type.HELLO, Protocol.Type.HELLO_ACK, Protocol.Type.ERROR)
    }
}
