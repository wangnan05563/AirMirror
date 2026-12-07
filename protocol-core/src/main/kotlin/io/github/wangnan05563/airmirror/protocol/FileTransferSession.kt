package io.github.wangnan05563.airmirror.protocol

import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * 文件任务会话（T08576 / PRD v1.3 FR-16）。
 *
 * 设计要点：
 * - 独立对象：不继承、不写入 ControlPacketCodec 的点击事件状态机，文件授权与控制授权互不隐含。
 * - 授权实时判定：每次目录请求、上传 offer 与块写入都重新问 [authorized]，
 *   因此会话中途关闭「允许文件访问」会立即拒绝后续请求，而不是等下一次握手。
 * - 取消立即生效：取消时同步关闭流并删除 `.part`，不把清理留给 GC 或下次会话。
 * - 失败只传枚举码：异常消息可能带完整路径，协议层不把它发给对端。
 *
 * 本类不创建线程：所有回调都在调用 [onPayload] / [upload] 的线程上执行，
 * 由两端各自决定网络读线程或 UI 线程；测试可注入 [dispatch] 做确定性回环。
 */
class FileTransferSession(
    /** 对端可访问的根目录；null 表示本端不开放文件访问（PC 默认如此）。 */
    private val shareRoot: File?,
    /** 本端主动下载的保存根；与共享授权无关，因为这是本机用户自己的选择。 */
    private val downloadRoot: File,
    /** 对端访问本端文件是否已授权；每次请求都实时读取。 */
    private val authorized: () -> Boolean,
    /** 发送一帧；返回 false 表示连接已不可用。 */
    private val send: (ByteArray) -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
    private val chunkSize: Int = DEFAULT_CHUNK_SIZE,
    /** 所有帧处理都经这里分派；生产直接执行，测试用队列避免递归调用栈。 */
    private val dispatch: ((() -> Unit) -> Unit) = { it() },
) {

    enum class Direction { SEND, RECEIVE }

    enum class Status { WAITING, RUNNING, COMPLETED, FAILED, CANCELLED }

    data class Task(
        val id: String,
        val name: String,
        val direction: Direction,
        val totalBytes: Long,
        val transferredBytes: Long,
        val status: Status,
        val errorCode: String = "",
    ) {
        val errorText: String get() = if (errorCode.isEmpty()) "" else FileErrorCode.readable(errorCode)
        val progressPercent: Int
            get() = when {
                totalBytes <= 0L -> if (status == Status.COMPLETED) 100 else 0
                else -> ((transferredBytes * 100) / totalBytes).toInt().coerceIn(0, 100)
            }
    }

    internal class TaskState(
        val id: String,
        val direction: Direction,
        @Volatile var name: String,
        @Volatile var totalBytes: Long,
        @Volatile var transferredBytes: Long = 0L,
        @Volatile var status: Status = Status.WAITING,
        @Volatile var errorCode: String = "",
        @Volatile var cancelled: Boolean = false,
        @Volatile var lastActivityMs: Long,
        val createdAtMs: Long,
    ) {
        /** 主动下载的远端相对路径；非空表示该接收任务不要求本端文件访问授权。 */
        @Volatile var pendingDownloadPath: String = ""
        @Volatile var file: File? = null
        @Volatile var receiveRoot: File? = null
        @Volatile var targetDir: File? = null
        @Volatile var tempFile: File? = null
        @Volatile var targetFile: File? = null
        @Volatile var expectedSha256: String = ""
        /** 发送端：已确认的块序号 + 1，用于校验 ACK 不倒退。 */
        @Volatile var ackedSeq: Long = -1L
        /** 接收端：期望的下一块序号。 */
        @Volatile var nextSeq: Long = 0L
        var readHandle: RandomAccessFile? = null
        var writeHandle: OutputStream? = null
        val digest: MessageDigest = MessageDigest.getInstance("SHA-256")
    }

    @Volatile var onTasksChanged: ((List<Task>) -> Unit)? = null
    @Volatile var onListResult: ((path: String, entries: List<FilePacketCodec.Entry>, errorCode: String) -> Unit)? = null
    @Volatile var onNotice: ((String) -> Unit)? = null

    private val tasks = ConcurrentHashMap<String, TaskState>()
    @Volatile private var activeTaskId: String? = null
    @Volatile private var closed = false
    private val notifyLock = Any()
    private var lastNotifyAtMs = 0L

    /** 当前活动任务；没有则返回 null。 */
    fun activeTaskId(): String? = activeTaskId

    /** 供 UI 定时刷新；顺带在这里判定超时，避免另建定时器。 */
    fun tasksSnapshot(): List<Task> {
        sweepTimeouts()
        return snapshotInternal()
    }

    /**
     * 发起上传：先发 offer，等对端 accept 后由 ACK 驱动逐块发送。
     * 返回任务 id；本地校验失败（文件不存在/过大/已有任务）返回 null，原因经 [onNotice] 给出。
     */
    fun upload(file: File, remoteDir: String): String? {
        if (closed) return null
        if (!file.isFile) {
            notice(FileErrorCode.readable(FileErrorCode.NOT_FOUND))
            return null
        }
        if (file.length() > FilePacketCodec.MAX_FILE_BYTES) {
            notice(FileErrorCode.readable(FileErrorCode.TOO_LARGE))
            return null
        }
        if (!claimActive()) {
            notice(FileErrorCode.readable(FileErrorCode.BUSY))
            return null
        }
        val task = TaskState(
            id = FilePacketCodec.newTaskId(),
            direction = Direction.SEND,
            name = file.name,
            totalBytes = file.length(),
            status = Status.WAITING,
            lastActivityMs = now(),
            createdAtMs = now(),
        )
        task.file = file
        tasks[task.id] = task
        activeTaskId = task.id
        val sent = sendPacket(
            FilePacketCodec.Packet(
                op = FilePacketCodec.OP_OFFER,
                taskId = task.id,
                name = file.name,
                dir = remoteDir,
                size = file.length(),
            ),
        )
        if (!sent) {
            finish(task, Status.FAILED, FileErrorCode.SESSION_CLOSED)
            return null
        }
        notifyTasks(force = true)
        return task.id
    }

    /** 请求下载远端文件；等待对端以同一 taskId 回 offer。 */
    fun requestDownload(remotePath: String): String? {
        if (closed) return null
        if (!claimActive()) {
            notice(FileErrorCode.readable(FileErrorCode.BUSY))
            return null
        }
        val name = remotePath.substringAfterLast('/').ifEmpty { "文件" }
        val task = TaskState(
            id = FilePacketCodec.newTaskId(),
            direction = Direction.RECEIVE,
            name = name,
            totalBytes = 0L,
            status = Status.WAITING,
            lastActivityMs = now(),
            createdAtMs = now(),
        )
        task.pendingDownloadPath = remotePath
        tasks[task.id] = task
        activeTaskId = task.id
        val sent = sendPacket(
            FilePacketCodec.Packet(
                op = FilePacketCodec.OP_GET,
                taskId = task.id,
                path = remotePath,
            ),
        )
        if (!sent) {
            finish(task, Status.FAILED, FileErrorCode.SESSION_CLOSED)
            return null
        }
        notifyTasks(force = true)
        return task.id
    }

    /** 请求远端目录列表；结果经 [onListResult] 返回。 */
    fun requestList(path: String) {
        if (closed) return
        sendPacket(FilePacketCodec.Packet(op = FilePacketCodec.OP_LIST, path = path))
    }

    /** 取消任务：同步关闭句柄、删除临时文件，再通知对端停止。 */
    fun cancel(taskId: String) {
        val task = tasks[taskId] ?: return
        markCancelled(task)
        sendPacket(FilePacketCodec.Packet(op = FilePacketCodec.OP_CANCEL, taskId = taskId, code = FileErrorCode.CANCELLED))
        notifyTasks(force = true)
    }

    /** 会话收尾：所有任务一律取消并清理，禁止残留句柄或 `.part`。 */
    fun close() {
        if (closed) return
        closed = true
        for (task in tasks.values) {
            if (task.status == Status.WAITING || task.status == Status.RUNNING) {
                markCancelled(task)
            } else {
                releaseResources(task)
            }
        }
        activeTaskId = null
        notifyTasks(force = true)
    }

    /** 网络读线程入口；未知 op 静默忽略，非法载荷只提示不抛到会话循环。 */
    fun onPayload(payload: ByteArray) {
        if (closed) return
        val packet = try {
            FilePacketCodec.decode(payload)
        } catch (_: FilePacketCodec.FilePacketException) {
            notice(FileErrorCode.readable(FileErrorCode.BAD_PAYLOAD))
            return
        }
        if (packet == null) return
        dispatch {
            runCatching { handle(packet) }
                .onFailure { notice(FileErrorCode.readable(FileErrorCode.IO_ERROR)) }
        }
    }

    private fun handle(packet: FilePacketCodec.Packet) {
        if (closed) return
        when (packet.op) {
            FilePacketCodec.OP_LIST -> handleListRequest(packet)
            FilePacketCodec.OP_LIST_RESULT -> handleListResult(packet)
            FilePacketCodec.OP_GET -> handleGetRequest(packet)
            FilePacketCodec.OP_OFFER -> handleOffer(packet)
            FilePacketCodec.OP_ACCEPT -> handleAccept(packet)
            FilePacketCodec.OP_REJECT -> handleReject(packet)
            FilePacketCodec.OP_CHUNK -> handleChunk(packet)
            FilePacketCodec.OP_ACK -> handleAck(packet)
            FilePacketCodec.OP_DONE -> handleDone(packet)
            FilePacketCodec.OP_COMPLETE -> handleComplete(packet)
            FilePacketCodec.OP_CANCEL -> handleCancel(packet)
            FilePacketCodec.OP_ERROR -> handleError(packet)
        }
    }

    // ---------------- 目录浏览 ----------------

    private fun handleListRequest(packet: FilePacketCodec.Packet) {
        val root = shareRoot
        if (!authorized() || root == null) {
            replyList(packet.path, emptyList(), FileErrorCode.NOT_AUTHORIZED)
            return
        }
        val dir = resolveUnderRoot(root, packet.path)
        if (dir == null || !dir.isDirectory) {
            replyList(packet.path, emptyList(), FileErrorCode.NOT_FOUND)
            return
        }
        val entries = dir.listFiles()
            ?.asSequence()
            ?.filter { it.name != TEMP_DIR }
            ?.mapNotNull { file ->
                val isDir = file.isDirectory
                if (!isDir && !file.isFile) return@mapNotNull null
                FilePacketCodec.Entry(file.name, isDir, if (isDir) 0L else file.length())
            }
            ?.sortedWith(compareByDescending<FilePacketCodec.Entry> { it.dir }.thenBy { it.name.lowercase() })
            ?.take(FilePacketCodec.MAX_ENTRIES)
            ?.toList()
            .orEmpty()
        replyList(packet.path, entries, "")
    }

    private fun handleListResult(packet: FilePacketCodec.Packet) {
        onListResult?.let { callback ->
            runCatching { callback(packet.path, packet.entries, packet.code) }
        }
    }

    private fun replyList(path: String, entries: List<FilePacketCodec.Entry>, code: String) {
        sendPacket(
            FilePacketCodec.Packet(
                op = FilePacketCodec.OP_LIST_RESULT,
                path = path,
                count = entries.size,
                code = code,
                entries = entries,
            ),
        )
    }

    // ---------------- 下载：对端请求本端文件 ----------------

    private fun handleGetRequest(packet: FilePacketCodec.Packet) {
        val root = shareRoot
        if (!authorized() || root == null) {
            sendError(packet.taskId, FileErrorCode.NOT_AUTHORIZED)
            return
        }
        if (!claimActive()) {
            sendError(packet.taskId, FileErrorCode.BUSY)
            return
        }
        val file = resolveUnderRoot(root, packet.path)
        if (file == null || !file.isFile) {
            clearActive()
            sendError(packet.taskId, FileErrorCode.NOT_FOUND)
            return
        }
        if (file.length() > FilePacketCodec.MAX_FILE_BYTES) {
            clearActive()
            sendError(packet.taskId, FileErrorCode.TOO_LARGE)
            return
        }
        if (tasks.containsKey(packet.taskId)) {
            clearActive()
            sendError(packet.taskId, FileErrorCode.BUSY)
            return
        }
        val task = TaskState(
            id = packet.taskId,
            direction = Direction.SEND,
            name = file.name,
            totalBytes = file.length(),
            status = Status.WAITING,
            lastActivityMs = now(),
            createdAtMs = now(),
        )
        task.file = file
        tasks[task.id] = task
        activeTaskId = task.id
        val sent = sendPacket(
            FilePacketCodec.Packet(
                op = FilePacketCodec.OP_OFFER,
                taskId = task.id,
                name = file.name,
                size = file.length(),
            ),
        )
        if (!sent) finish(task, Status.FAILED, FileErrorCode.SESSION_CLOSED)
        pruneHistory()
        notifyTasks(force = true)
    }

    // ---------------- 接收：上传与下载共用 offer/chunk/done ----------------

    private fun handleOffer(packet: FilePacketCodec.Packet) {
        val existing = tasks[packet.taskId]
        val isDownloadReply = existing != null &&
            existing.direction == Direction.RECEIVE &&
            existing.status == Status.WAITING &&
            existing.pendingDownloadPath.isNotEmpty()
        if (!isDownloadReply && !claimActive()) {
            reject(packet.taskId, FileErrorCode.BUSY)
            return
        }
        if (!isDownloadReply && existing != null) {
            reject(packet.taskId, FileErrorCode.BUSY)
            return
        }
        // 下载应答失败必须把本地等待中的任务收口，否则 active 会一直占着。
        fun rejectAndFinish(code: String) {
            if (isDownloadReply) {
                finish(existing!!, Status.FAILED, code)
                notifyTasks(force = true)
            } else {
                clearActive()
            }
            reject(packet.taskId, code)
        }
        val name = sanitizeName(packet.name)
        if (name == null) {
            rejectAndFinish(FileErrorCode.BAD_NAME)
            return
        }
        val total = packet.size ?: -1L
        if (total < 0L) {
            rejectAndFinish(FileErrorCode.BAD_PAYLOAD)
            return
        }
        if (total > FilePacketCodec.MAX_FILE_BYTES) {
            rejectAndFinish(FileErrorCode.TOO_LARGE)
            return
        }

        val task: TaskState
        val root: File
        val targetDir: File
        if (isDownloadReply) {
            task = existing!!
            root = downloadRoot
            targetDir = downloadRoot
        } else {
            val share = shareRoot
            if (!authorized() || share == null) {
                rejectAndFinish(FileErrorCode.NOT_AUTHORIZED)
                return
            }
            val dir = resolveUnderRoot(share, packet.dir)
            if (dir == null || !dir.isDirectory) {
                rejectAndFinish(FileErrorCode.BAD_PATH)
                return
            }
            task = TaskState(
                id = packet.taskId,
                direction = Direction.RECEIVE,
                name = name,
                totalBytes = total,
                status = Status.RUNNING,
                lastActivityMs = now(),
                createdAtMs = now(),
            )
            tasks[task.id] = task
            activeTaskId = task.id
            root = share
            targetDir = dir
        }

        var opened = false
        synchronized(task) {
            task.name = name
            task.totalBytes = total
            task.transferredBytes = 0L
            task.nextSeq = 0L
            task.expectedSha256 = packet.sha256
            task.receiveRoot = root
            task.targetDir = targetDir
            task.status = Status.RUNNING
            task.lastActivityMs = now()
            opened = openReceiver(task, root)
            if (!opened) finishLocked(task, Status.FAILED, FileErrorCode.IO_ERROR)
        }
        if (!opened) {
            reject(packet.taskId, FileErrorCode.IO_ERROR)
            notifyTasks(force = true)
            return
        }
        sendPacket(FilePacketCodec.Packet(op = FilePacketCodec.OP_ACCEPT, taskId = packet.taskId, offset = 0L))
        pruneHistory()
        notifyTasks(force = true)
    }

    private fun openReceiver(task: TaskState, root: File): Boolean {
        val tempDir = File(root, TEMP_DIR)
        if (!tempDir.exists() && !tempDir.mkdirs()) return false
        val temp = File(tempDir, "${task.id}.part")
        return runCatching {
            // 覆盖写：同一 taskId 重试时旧的半文件不能续进来（首版不做断点续传）。
            val stream = FileOutputStream(temp, false)
            task.writeHandle = stream
            task.tempFile = temp
            true
        }.getOrDefault(false)
    }

    private fun handleChunk(packet: FilePacketCodec.Packet) {
        val task = tasks[packet.taskId]
        if (task == null || task.direction != Direction.RECEIVE) {
            sendError(packet.taskId, FileErrorCode.UNKNOWN_TASK)
            return
        }
        // 主动下载不检查本端文件访问授权；被动接收必须每个块都重新确认授权，
        // 这样中途关闭开关能立即生效，而不是让已开始的传输继续写盘。
        if (task.pendingDownloadPath.isEmpty() && !authorized()) {
            failReceive(task, FileErrorCode.NOT_AUTHORIZED)
            return
        }
        var failure = ""
        synchronized(task) {
            if (task.status != Status.RUNNING || task.cancelled) return
            val seq = packet.seq ?: 0L
            val offset = packet.offset ?: -1L
            if (seq != task.nextSeq || offset != task.transferredBytes) {
                failure = FileErrorCode.BAD_PAYLOAD
            } else if (packet.body.size > MAX_CHUNK_BYTES) {
                failure = FileErrorCode.TOO_LARGE
            } else if (task.transferredBytes + packet.body.size > task.totalBytes) {
                failure = FileErrorCode.BAD_PAYLOAD
            } else {
                val handle = task.writeHandle
                if (handle == null) {
                    failure = FileErrorCode.IO_ERROR
                } else {
                    val written = runCatching { handle.write(packet.body) }.isSuccess
                    if (!written) {
                        failure = FileErrorCode.IO_ERROR
                    } else {
                        task.transferredBytes += packet.body.size
                        task.nextSeq = seq + 1
                        task.lastActivityMs = now()
                    }
                }
            }
            if (failure.isNotEmpty()) finishLocked(task, Status.FAILED, failure)
        }
        if (failure.isNotEmpty()) {
            sendError(task.id, failure)
            notifyTasks(force = true)
            return
        }
        sendPacket(
            FilePacketCodec.Packet(
                op = FilePacketCodec.OP_ACK,
                taskId = task.id,
                seq = packet.seq ?: 0L,
                offset = task.transferredBytes,
            ),
        )
        notifyTasks()
    }

    private fun handleDone(packet: FilePacketCodec.Packet) {
        val task = tasks[packet.taskId]
        if (task == null || task.direction != Direction.RECEIVE) {
            sendError(packet.taskId, FileErrorCode.UNKNOWN_TASK)
            return
        }
        val size = packet.size ?: -1L
        var failure = ""
        synchronized(task) {
            if (task.status != Status.RUNNING || task.cancelled) return
            if (size != task.totalBytes || task.transferredBytes != task.totalBytes) {
                failure = FileErrorCode.BAD_PAYLOAD
            } else {
                runCatching { task.writeHandle?.flush() }
                runCatching { task.writeHandle?.close() }
                task.writeHandle = null
                val temp = task.tempFile
                val targetDir = task.targetDir
                if (temp == null || targetDir == null) {
                    failure = FileErrorCode.IO_ERROR
                } else {
                    val actual = sha256Of(temp)
                    if (packet.sha256.isNotEmpty() && actual != packet.sha256.lowercase()) {
                        failure = FileErrorCode.HASH_MISMATCH
                    } else {
                        val target = uniqueTarget(targetDir, task.name)
                        val moved = runCatching {
                            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
                        }.recoverCatching {
                            Files.move(temp.toPath(), target.toPath())
                        }.isSuccess
                        if (!moved) {
                            failure = FileErrorCode.IO_ERROR
                        } else {
                            task.tempFile = null
                            task.targetFile = target
                        }
                    }
                }
            }
            if (failure.isNotEmpty()) {
                finishLocked(task, Status.FAILED, failure)
            } else {
                task.transferredBytes = task.totalBytes
                finishLocked(task, Status.COMPLETED, "")
            }
        }
        sendPacket(
            FilePacketCodec.Packet(
                op = FilePacketCodec.OP_COMPLETE,
                taskId = task.id,
                ok = failure.isEmpty(),
                code = failure,
            ),
        )
        notifyTasks(force = true)
    }

    // ---------------- 发送：offer → accept → chunk/ack → done/complete ----------------

    private fun handleAccept(packet: FilePacketCodec.Packet) {
        val task = tasks[packet.taskId] ?: return
        if (task.direction != Direction.SEND || task.status != Status.WAITING) return
        val file = task.file ?: return
        val handle = runCatching { RandomAccessFile(file, "r") }.getOrNull()
        if (handle == null) {
            failSend(task, FileErrorCode.IO_ERROR)
            return
        }
        synchronized(task) {
            task.readHandle = handle
            task.status = Status.RUNNING
            task.transferredBytes = (packet.offset ?: 0L).coerceIn(0L, task.totalBytes)
            task.ackedSeq = -1L
            task.nextSeq = 0L
            task.digest.reset()
            task.lastActivityMs = now()
        }
        sendNextChunk(task)
        notifyTasks(force = true)
    }

    private fun handleAck(packet: FilePacketCodec.Packet) {
        val task = tasks[packet.taskId] ?: return
        if (task.direction != Direction.SEND) return
        val seq = packet.seq ?: return
        val offset = packet.offset ?: return
        synchronized(task) {
            if (task.status != Status.RUNNING || task.cancelled) return
            // ACK 只认前进：重复或倒退的确认不得把进度拉回去，也不能让发送端重发已确认块。
            if (seq <= task.ackedSeq || offset <= task.transferredBytes || offset > task.totalBytes) return
            task.ackedSeq = seq
            task.transferredBytes = offset
            task.lastActivityMs = now()
        }
        if (task.transferredBytes >= task.totalBytes) {
            sendDone(task)
        } else {
            sendNextChunk(task)
        }
        notifyTasks()
    }

    private fun sendNextChunk(task: TaskState) {
        val handle = task.readHandle ?: run {
            failSend(task, FileErrorCode.IO_ERROR)
            return
        }
        val offset = task.transferredBytes
        if (offset >= task.totalBytes) {
            sendDone(task)
            return
        }
        val length = minOf(chunkSize.toLong(), task.totalBytes - offset).toInt()
        val buffer = ByteArray(length)
        val read = runCatching {
            handle.seek(offset)
            handle.readFully(buffer)
        }.isSuccess
        if (!read) {
            failSend(task, FileErrorCode.IO_ERROR)
            return
        }
        val seq = synchronized(task) {
            task.digest.update(buffer)
            task.nextSeq
        }
        val sent = sendPacket(
            FilePacketCodec.Packet(
                op = FilePacketCodec.OP_CHUNK,
                taskId = task.id,
                seq = seq,
                offset = offset,
                body = buffer,
            ),
        )
        if (!sent) {
            failSend(task, FileErrorCode.SESSION_CLOSED)
            return
        }
        synchronized(task) {
            // 收到 ACK 前不推进 transferred；seq 前进一位，用于校验下一块序号。
            task.nextSeq = seq + 1
            task.lastActivityMs = now()
        }
    }

    private fun sendDone(task: TaskState) {
        val digest = synchronized(task) { task.digest.digest() }
        val sha = digest.joinToString("") { "%02x".format(it) }
        val sent = sendPacket(
            FilePacketCodec.Packet(
                op = FilePacketCodec.OP_DONE,
                taskId = task.id,
                size = task.totalBytes,
                sha256 = sha,
            ),
        )
        if (!sent) {
            failSend(task, FileErrorCode.SESSION_CLOSED)
            return
        }
        synchronized(task) { task.lastActivityMs = now() }
        notifyTasks(force = true)
    }

    private fun handleComplete(packet: FilePacketCodec.Packet) {
        val task = tasks[packet.taskId] ?: return
        if (task.direction != Direction.SEND) return
        if (packet.ok) {
            finish(task, Status.COMPLETED, "")
        } else {
            finish(task, Status.FAILED, packet.code.ifEmpty { FileErrorCode.IO_ERROR })
        }
        notifyTasks(force = true)
    }

    private fun handleReject(packet: FilePacketCodec.Packet) {
        val task = tasks[packet.taskId] ?: return
        finish(task, Status.FAILED, packet.code.ifEmpty { FileErrorCode.IO_ERROR })
        notifyTasks(force = true)
    }

    private fun handleCancel(packet: FilePacketCodec.Packet) {
        val task = tasks[packet.taskId] ?: return
        markCancelled(task)
        notifyTasks(force = true)
    }

    private fun handleError(packet: FilePacketCodec.Packet) {
        val task = tasks[packet.taskId] ?: return
        finish(task, Status.FAILED, packet.code.ifEmpty { FileErrorCode.IO_ERROR })
        notifyTasks(force = true)
    }

    // ---------------- 状态与资源 ----------------

    private fun claimActive(): Boolean = synchronized(tasks) {
        val current = activeTaskId
        if (current == null) {
            true
        } else {
            val task = tasks[current]
            if (task == null || task.status == Status.COMPLETED ||
                task.status == Status.FAILED || task.status == Status.CANCELLED
            ) {
                true
            } else {
                false
            }
        }
    }

    private fun clearActive() {
        activeTaskId = null
    }

    private fun failSend(task: TaskState, code: String) {
        finish(task, Status.FAILED, code)
        // 发送端失败时对端仍持有接收任务与 `.part`；必须把原因发过去让它立即清理。
        sendError(task.id, code)
        notifyTasks(force = true)
    }

    private fun failReceive(task: TaskState, code: String) {
        synchronized(task) { failReceiveLocked(task, code) }
        sendError(task.id, code)
        notifyTasks(force = true)
    }

    /** 已持有 task 锁时使用，避免同一把锁重入两次。 */
    private fun failReceiveLocked(task: TaskState, code: String) {
        finishLocked(task, Status.FAILED, code)
    }

    private fun finish(task: TaskState, status: Status, code: String) {
        synchronized(task) { finishLocked(task, status, code) }
    }

    private fun finishLocked(task: TaskState, status: Status, code: String) {
        if (task.status == Status.CANCELLED || task.status == Status.COMPLETED) return
        task.status = status
        task.errorCode = code
        releaseResourcesLocked(task)
        if (activeTaskId == task.id) activeTaskId = null
    }

    private fun markCancelled(task: TaskState) {
        synchronized(task) {
            if (task.status == Status.COMPLETED || task.status == Status.CANCELLED) return
            task.cancelled = true
            task.status = Status.CANCELLED
            task.errorCode = FileErrorCode.CANCELLED
            releaseResourcesLocked(task)
            if (activeTaskId == task.id) activeTaskId = null
        }
    }

    private fun releaseResources(task: TaskState) {
        synchronized(task) { releaseResourcesLocked(task) }
    }

    /** 关闭句柄并删除临时文件；调用方必须持有 task 锁。 */
    private fun releaseResourcesLocked(task: TaskState) {
        runCatching { task.writeHandle?.close() }
        task.writeHandle = null
        runCatching { task.readHandle?.close() }
        task.readHandle = null
        val temp = task.tempFile
        if (temp != null) {
            runCatching { temp.delete() }
            task.tempFile = null
        }
    }

    private fun reject(taskId: String, code: String) {
        sendPacket(FilePacketCodec.Packet(op = FilePacketCodec.OP_REJECT, taskId = taskId, code = code))
    }

    private fun sendError(taskId: String, code: String) {
        sendPacket(FilePacketCodec.Packet(op = FilePacketCodec.OP_ERROR, taskId = taskId, code = code))
    }

    private fun sendPacket(packet: FilePacketCodec.Packet): Boolean {
        val payload = runCatching { packet.encode() }.getOrNull() ?: return false
        return runCatching { send(payload) }.getOrDefault(false)
    }

    private fun notice(message: String) {
        onNotice?.let { callback -> runCatching { callback(message) } }
    }

    private fun sweepTimeouts() {
        val at = now()
        for (task in tasks.values) {
            if (task.status != Status.WAITING && task.status != Status.RUNNING) continue
            if (at - task.lastActivityMs <= TASK_TIMEOUT_MS) continue
            finish(task, Status.FAILED, FileErrorCode.TIMEOUT)
            sendError(task.id, FileErrorCode.TIMEOUT)
        }
    }

    private fun notifyTasks(force: Boolean = false) {
        val callback = onTasksChanged ?: return
        if (!force) {
            synchronized(notifyLock) {
                val at = now()
                if (at - lastNotifyAtMs < NOTIFY_INTERVAL_MS) return
                lastNotifyAtMs = at
            }
        } else {
            synchronized(notifyLock) { lastNotifyAtMs = now() }
        }
        val snapshot = snapshotInternal()
        runCatching { callback(snapshot) }
    }

    private fun snapshotInternal(): List<Task> = tasks.values
        .sortedByDescending { it.createdAtMs }
        .map {
            Task(
                id = it.id,
                name = it.name,
                direction = it.direction,
                totalBytes = it.totalBytes,
                transferredBytes = it.transferredBytes,
                status = it.status,
                errorCode = it.errorCode,
            )
        }

    /** 历史只留最近 30 条，避免长时间会话里任务列表无限增长。 */
    private fun pruneHistory() {
        if (tasks.size <= MAX_HISTORY) return
        val removable = tasks.values
            .filter { it.status == Status.COMPLETED || it.status == Status.FAILED || it.status == Status.CANCELLED }
            .sortedBy { it.createdAtMs }
        for (task in removable) {
            if (tasks.size <= MAX_HISTORY) break
            tasks.remove(task.id)
            releaseResources(task)
        }
    }

    // ---------------- 路径与文件工具 ----------------

    /** 相对路径必须落在根目录内，且不接受绝对路径、`..`、控制字符。 */
    internal fun resolveUnderRoot(root: File, relative: String): File? {
        if (relative.any { it.code < 0x20 }) return null
        if (relative.startsWith("/") || relative.startsWith("\\")) return null
        val parts = relative.split('/', '\\')
        if (parts.any { it == ".." || it == "." }) return null
        return runCatching {
            val canonicalRoot = root.canonicalFile
            val candidate = if (relative.isEmpty()) canonicalRoot else File(canonicalRoot, relative).canonicalFile
            val rootPath = canonicalRoot.path
            val candidatePath = candidate.path
            if (candidatePath == rootPath || candidatePath.startsWith(rootPath + File.separator)) {
                candidate
            } else {
                null
            }
        }.getOrNull()
    }

    /** 文件名只取最后一段，拒绝路径分隔符、Windows 非法字符与隐藏名。 */
    internal fun sanitizeName(raw: String): String? {
        val name = raw.substringAfterLast('/').substringAfterLast('\\').trim()
        if (name.isEmpty() || name == "." || name == "..") return null
        if (name.startsWith(".")) return null
        if (name.length > FilePacketCodec.MAX_NAME_BYTES) return null
        if (name.any { it.code < 0x20 || it in "/\\:*?\"<>|" }) return null
        return name
    }

    private fun uniqueTarget(dir: File, rawName: String): File {
        val name = rawName.take(MAX_TARGET_NAME)
        val candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        for (index in 1..99) {
            val next = File(dir, "$base ($index)$ext")
            if (!next.exists()) return next
        }
        return File(dir, "$base-${FilePacketCodec.newTaskId().take(6)}$ext")
    }

    private fun sha256Of(file: File): String = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }.getOrDefault("")

    companion object {
        const val DEFAULT_CHUNK_SIZE = 64 * 1024
        /** 接收端可接受的单块上限：给未来更大的块留余量，同时防止对端用巨块撑爆内存。 */
        const val MAX_CHUNK_BYTES = 256 * 1024
        const val TASK_TIMEOUT_MS = 30_000L
        const val NOTIFY_INTERVAL_MS = 200L
        const val MAX_HISTORY = 30
        const val TEMP_DIR = ".airmirror-tmp"
        private const val MAX_TARGET_NAME = 100
    }
}
