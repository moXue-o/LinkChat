package com.example.roamkeep

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * 图片 / 文件的收发，TCP 和 UDP 两条通道都能走。
 *
 * TCP（直连可用时优先，速度快）：一行一帧
 *   ##F##<tid>|<文件名base64>|<字节数>|<image|file>
 *   ##D##<tid>|<加密后的分块base64>
 *   ##E##<tid>
 *
 * UDP（很多网络里 TCP 建不起来，只能靠它）：每包控制在 1100 字节以内
 *   RK1|FM|<tid>|<文件名base64>|<字节数>|<image|file>|<分块大小>|<总块数>
 *   RK1|FD|<tid>|<块号>|<加密后的分块base64>
 *   RK1|FE|<tid>                                  主动方发完
 *   RK1|FN|<tid>|<缺的块号,逗号分隔>              接收方要求补发
 *   RK1|FO|<tid>                                  接收方确认收全
 *
 * UDP 不逐包等回执（那样太慢）：先整份发完，再由接收方报缺块、主动方补发，
 * 最多补 4 轮；一直补不齐就算失败，不会永远卡在「接收中」。
 */
object FileTransfer {

    private const val TAG_FILE = "##F##"
    private const val TAG_DATA = "##D##"
    private const val TAG_END = "##E##"

    private const val U_META = "RK1|FM|"
    private const val U_DATA = "RK1|FD|"
    private const val U_END = "RK1|FE|"
    private const val U_NACK = "RK1|FN|"
    private const val U_OK = "RK1|FO|"

    private const val CHUNK = 32 * 1024
    private const val UDP_CHUNK = 740
    private const val MAX_BYTES = 100L * 1024 * 1024
    private const val UDP_MAX = 10L * 1024 * 1024
    private const val MAX_NAME = 60
    private const val UDP_SEND_GAP_MS = 3L
    private const val UDP_WAIT_MS = 30_000L
    private const val UDP_STALE_MS = 25_000L
    private const val UDP_MAX_ROUNDS = 4

    // ---------------- 传输状态 ----------------

    private class TcpRx(
        val msgId: Long,
        val size: Long,
        val file: File,
        val out: FileOutputStream
    ) {
        var received = 0L
        var lastPct = -1
    }

    private class UdpRx(
        val tid: String,
        val msgId: Long,
        val size: Long,
        val chunk: Int,
        val total: Int,
        val file: File,
        val raf: RandomAccessFile,
        val peerId: String
    ) {
        val got = HashSet<Int>()
        var lastPct = -1
        var nackRounds = 0
        var lastAt = System.currentTimeMillis()
    }

    private class UdpTx(
        val tid: String,
        val msgId: Long,
        val file: File,
        val chunk: Int,
        val total: Int,
        val peerId: String
    ) {
        var rounds = 0
        @Volatile var done = false
        @Volatile var failed = false
        @Volatile var busy = false
    }

    private val tcpRx = ConcurrentHashMap<String, TcpRx>()
    private val udpRx = ConcurrentHashMap<String, UdpRx>()
    private val udpTx = ConcurrentHashMap<String, UdpTx>()

    @Volatile private var watchdog: Thread? = null

    // ---------------- 目录与工具 ----------------

    fun mediaDir(ctx: Context): File = File(ctx.filesDir, "media").also { it.mkdirs() }

    fun humanSize(bytes: Long): String = when {
        bytes <= 0 -> ""
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    }

    /** 打开文件时用的 MIME，按扩展名推断，认不出来就当二进制。 */
    fun mimeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "bmp" -> "image/bmp"
        "heic" -> "image/heic"
        "mp4" -> "video/mp4"
        "mp3" -> "audio/mpeg"
        "wav" -> "audio/wav"
        "pdf" -> "application/pdf"
        "txt", "md", "log" -> "text/plain"
        "apk" -> "application/vnd.android.package-archive"
        "zip" -> "application/zip"
        else -> "application/octet-stream"
    }

    private fun safeName(raw: String): String {
        var s = raw.replace('/', '_').replace('\\', '_')
            .replace(':', '_').replace('*', '_').replace('?', '_')
            .replace('"', '_').replace('<', '_').replace('>', '_')
            .replace('|', '_').trim()
        if (s.isEmpty()) s = "file"
        return s.take(MAX_NAME)
    }

    private fun displayName(ctx: Context, uri: Uri): String {
        try {
            ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && c.moveToFirst()) {
                    val v = c.getString(idx)
                    if (!v.isNullOrBlank()) return v
                }
            }
        } catch (_: Exception) {
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "file"
    }

    private fun extOf(name: String): String {
        val e = name.substringAfterLast('.', "")
        if (e.isEmpty() || e.length > 8) return ""
        return "." + e
    }

    private fun newTid(): String =
        System.currentTimeMillis().toString(36) +
            Integer.toHexString((Math.random() * 0xFFFF).toInt())

    private class Prepared(
        val tid: String,
        val display: String,
        val kind: String,
        val file: File,
        val size: Long
    )

    /** 把选中的内容复制到私有目录，后面两条通道都用这份。 */
    private fun prepare(ctx: Context, uri: Uri): Prepared? {
        val original = displayName(ctx, uri)
        val mime = try {
            ctx.contentResolver.getType(uri).orEmpty()
        } catch (_: Exception) {
            ""
        }
        val kind = if (mime.startsWith("image/")) KIND_IMAGE else KIND_FILE
        val display = safeName(original)
        val tid = newTid()
        val dst = File(mediaDir(ctx), "out_$tid${extOf(display)}")
        val size = try {
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(dst).use { output -> input.copyTo(output) }
            }
            dst.length()
        } catch (e: Exception) {
            Core.log("复制文件失败：${e.message}")
            -1L
        }
        if (size <= 0L) {
            dst.delete()
            return null
        }
        return Prepared(tid, display, kind, dst, size)
    }

    // ---------------- 发送入口 ----------------

    /** 选完图片/文件后调用：优先 TCP，建不起来就走 UDP（发送目标在开始时固定为当前聊天好友）。 */
    fun sendAsync(ctx: Context, uri: Uri) {
        val peerId = Core.activePeerId
        if (peerId.isEmpty()) {
            Core.log("文件没发出去：先添加好友并打开他的会话")
            return
        }
        Thread({
            val tcp = Core.tcpChat
            if (tcp != null && tcp.connected) {
                sendTcp(ctx.applicationContext, uri, tcp, peerId)
                return@Thread
            }
            val engine = Core.engine
            if (engine == null || !engine.hasPeer(peerId)) {
                Core.log("文件没发出去：当前没有可用的连接")
                return@Thread
            }
            sendUdp(ctx.applicationContext, uri, peerId)
        }, "file-send").start()
    }

    // ---------------- TCP 发送 ----------------

    private fun sendTcp(ctx: Context, uri: Uri, link: TcpChat, peerId: String) {
        if (!Secure.hasKeyFor(peerId)) {
            Core.log("文件没发出去：还没有会话密钥")
            return
        }
        val p = prepare(ctx, uri) ?: return
        if (p.size > MAX_BYTES) {
            val id = Chat.addFile(
                true, p.kind, p.display, "", p.size,
                state = "超过 100MB，没有发出", peerId = peerId
            )
            Chat.setFileState(id, "超过 100MB，没有发出", ok = false)
            p.file.delete()
            return
        }

        val msgId = Chat.addFile(
            true, p.kind, p.display, p.file.absolutePath, p.size, "发送中 0%",
            peerId = peerId
        )
        Core.log("开始发送「${p.display}」（${humanSize(p.size)}）")
        val nameB64 = Base64.encodeToString(p.display.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        if (!link.sendRaw("$TAG_FILE${p.tid}|$nameB64|${p.size}|${p.kind}")) {
            failTcp(msgId, "连接断了，没发出去")
            return
        }
        try {
            p.file.inputStream().use { input ->
                val buf = ByteArray(CHUNK)
                var sent = 0L
                var pct = -1
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    val enc = Secure.encryptBytes(buf.copyOf(n)) ?: run {
                        failTcp(msgId, "加密失败，没发出去")
                        return
                    }
                    if (!link.sendRaw("$TAG_DATA${p.tid}|$enc")) {
                        failTcp(msgId, "连接断了，发送中断")
                        return
                    }
                    sent += n
                    val now = ((sent * 100) / p.size).toInt()
                    if (now != pct) {
                        pct = now
                        Chat.setFileState(msgId, "发送中 $now%", save = false)
                    }
                }
            }
        } catch (e: Exception) {
            failTcp(msgId, "发送出错：${e.message}")
            return
        }
        if (!link.sendRaw("$TAG_END${p.tid}")) {
            failTcp(msgId, "连接断了，对方可能只收到一半")
            return
        }
        Chat.setFileState(msgId, "")
        Core.log("已发出「${p.display}」")
    }

    private fun failTcp(msgId: Long, why: String) {
        Chat.setFileState(msgId, why, ok = false)
        Core.log("文件传输失败：$why")
    }

    // ---------------- UDP 发送 ----------------

    private fun sendUdp(ctx: Context, uri: Uri, peerId: String) {
        val engine = Core.engine
        if (engine == null || !engine.hasPeer(peerId)) {
            Core.log("文件没发出去：还没连上对方")
            return
        }
        if (!Secure.hasKeyFor(peerId)) {
            Core.log("文件没发出去：还没有会话密钥")
            return
        }
        val p = prepare(ctx, uri) ?: return
        if (p.size > UDP_MAX) {
            val id = Chat.addFile(
                true, p.kind, p.display, p.file.absolutePath, p.size,
                state = "文件太大，单个最多 10MB", via = "UDP", peerId = peerId
            )
            Chat.setFileState(id, "文件太大，单个最多 10MB", ok = false)
            return
        }

        val total = ((p.size + UDP_CHUNK - 1) / UDP_CHUNK).toInt()
        val msgId = Chat.addFile(
            true, p.kind, p.display, p.file.absolutePath, p.size,
            state = "发送中 0%", via = "UDP", peerId = peerId
        )
        val nameB64 = Base64.encodeToString(p.display.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val meta = "$U_META${p.tid}|$nameB64|${p.size}|${p.kind}|$UDP_CHUNK|$total"
        if (!engine.sendPacket(meta, peerId)) {
            failTcp(msgId, "还没连上对方，没发出去")
            return
        }
        val tx = UdpTx(p.tid, msgId, p.file, UDP_CHUNK, total, peerId)
        udpTx[p.tid] = tx
        Core.log("开始用 UDP 发送「${p.display}」（${humanSize(p.size)}，$total 块）")

        try {
            p.file.inputStream().use { input ->
                val buf = ByteArray(UDP_CHUNK)
                var idx = 0
                while (idx < total) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    val enc = Secure.encryptBytesForPeer(peerId, buf.copyOf(n)) ?: break
                    if (!engine.sendPacket("$U_DATA${p.tid}|$idx|$enc", peerId)) {
                        failUdpTx(tx, "连接断了，发送中断")
                        return
                    }
                    idx++
                    val pct = idx * 100 / total
                    Chat.setFileState(msgId, "发送中 $pct%", save = false)
                    Thread.sleep(UDP_SEND_GAP_MS)
                }
            }
        } catch (e: Exception) {
            failUdpTx(tx, "发送出错：${e.message}")
            return
        }

        engine.sendPacket("$U_END${p.tid}", peerId)
        Chat.setFileState(msgId, "等待对方确认…", save = false)
        val deadline = System.currentTimeMillis() + UDP_WAIT_MS
        while (!tx.done && !tx.failed && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(300)
            } catch (_: InterruptedException) {
            }
        }
        when {
            tx.done -> udpTx.remove(p.tid)
            // 别的地方已经标过失败了（比如补包轮次用尽），这里不用再报一次
            tx.failed -> Unit
            else -> failUdpTx(tx, "对方没收全，传输失败")
        }
    }

    private fun failUdpTx(tx: UdpTx, why: String) {
        tx.failed = true
        udpTx.remove(tx.tid)
        Chat.setFileState(tx.msgId, why, ok = false)
        Core.log("UDP 文件发送失败：$why")
    }

    // ---------------- TCP 接收 ----------------

    /** TcpChat 读到文件帧时转进来；返回 true 表示这行已被消费。 */
    fun onLine(line: String): Boolean = when {
        line.startsWith(TAG_FILE) -> {
            onTcpHeader(line.removePrefix(TAG_FILE))
            true
        }
        line.startsWith(TAG_DATA) -> {
            onTcpChunk(line.removePrefix(TAG_DATA))
            true
        }
        line.startsWith(TAG_END) -> {
            onTcpEnd(line.removePrefix(TAG_END))
            true
        }
        else -> false
    }

    private fun onTcpHeader(body: String) {
        val ctx = Core.appContext
        if (ctx == null) {
            Core.log("收到文件，但应用上下文还没准备好")
            return
        }
        val p = body.split("|", limit = 4)
        if (p.size < 4) return
        val tid = p[0]
        val name = try {
            String(Base64.decode(p[1], Base64.NO_WRAP), Charsets.UTF_8)
        } catch (_: Exception) {
            "file"
        }
        val size = p[2].toLongOrNull() ?: 0L
        val kind = if (p[3] == KIND_IMAGE) KIND_IMAGE else KIND_FILE
        if (size <= 0L || size > MAX_BYTES) {
            Core.log("对方发来的文件大小不对劲（$size），已拒绝")
            return
        }
        val display = safeName(name)
        val dst = File(mediaDir(ctx), "in_$tid${extOf(display)}")
        try {
            val out = FileOutputStream(dst)
            val msgId = Chat.addFile(false, kind, display, dst.absolutePath, size, state = "接收中 0%")
            tcpRx[tid] = TcpRx(msgId, size, dst, out)
            Core.log("对方开始发「$display」（${humanSize(size)}）")
        } catch (e: Exception) {
            Core.log("准备接收文件失败：${e.message}")
        }
    }

    private fun onTcpChunk(body: String) {
        val idx = body.indexOf('|')
        if (idx <= 0) return
        val tid = body.substring(0, idx)
        val rec = tcpRx[tid] ?: return
        val bytes = Secure.decryptBytes(body.substring(idx + 1)) ?: run {
            abortTcp(tid, "解密失败（两边配对码不一致）")
            return
        }
        try {
            rec.out.write(bytes)
            rec.received += bytes.size
        } catch (e: Exception) {
            abortTcp(tid, "写文件失败：${e.message}")
            return
        }
        val pct = ((rec.received * 100) / rec.size).toInt()
        if (pct != rec.lastPct) {
            rec.lastPct = pct
            Chat.setFileState(rec.msgId, "接收中 $pct%", save = false)
        }
        if (rec.received > rec.size) abortTcp(tid, "收到的比说好的多，已中止")
    }

    private fun onTcpEnd(body: String) {
        val tid = body.trim()
        val rec = tcpRx.remove(tid) ?: return
        try {
            rec.out.close()
        } catch (_: Exception) {
        }
        if (rec.received != rec.size) {
            Chat.setFileState(rec.msgId, "只收到 ${humanSize(rec.received)}，可能不完整", ok = false)
            Core.log("文件接收不完整：${rec.received}/${rec.size}")
            return
        }
        Chat.setFileState(rec.msgId, "")
        Core.log("已收到文件「${rec.file.name}」")
    }

    private fun abortTcp(tid: String, why: String) {
        val rec = tcpRx.remove(tid) ?: return
        try {
            rec.out.close()
        } catch (_: Exception) {
        }
        Chat.setFileState(rec.msgId, why, ok = false)
        Core.log("接收文件失败：$why")
    }

    /** TCP 断开时调用：正在传的一半标记为失败，避免永远停在「接收中」。 */
    fun abortAll() {
        for (tid in tcpRx.keys.toList()) abortTcp(tid, "连接断了，文件没收完")
    }

    // ---------------- UDP 接收 ----------------

    /** RoamEngine 收到 FM/FD/FE/FN/FO 帧时转进来；fromPeerId 是按来源地址识别出的好友。 */
    fun onUdp(text: String, fromPeerId: String = "") {
        when {
            text.startsWith(U_META) -> onUdpMeta(text.removePrefix(U_META), fromPeerId)
            text.startsWith(U_DATA) -> onUdpData(text.removePrefix(U_DATA))
            text.startsWith(U_END) -> onUdpEnd(text.removePrefix(U_END).trim())
            text.startsWith(U_NACK) -> onUdpNack(text.removePrefix(U_NACK), fromPeerId)
            text.startsWith(U_OK) -> onUdpOk(text.removePrefix(U_OK).trim(), fromPeerId)
        }
    }

    private fun onUdpMeta(body: String, fromPeerId: String) {
        val ctx = Core.appContext ?: return
        if (fromPeerId.isEmpty()) {
            Core.log("收到未知来源的 UDP 文件，已忽略")
            return
        }
        if (udpRx.size >= 8) {
            Core.log("同时接收的 UDP 文件太多，已拒绝新文件")
            return
        }
        val p = body.split("|", limit = 6)
        if (p.size < 6) return
        val tid = p[0]
        if (udpRx.containsKey(tid)) return
        val name = try {
            String(Base64.decode(p[1], Base64.NO_WRAP), Charsets.UTF_8)
        } catch (_: Exception) {
            "file"
        }
        val size = p[2].toLongOrNull() ?: return
        val kind = if (p[3] == KIND_IMAGE) KIND_IMAGE else KIND_FILE
        val chunk = p[4].toIntOrNull() ?: return
        val total = p[5].toIntOrNull() ?: return
        if (size <= 0L || size > UDP_MAX) {
            Core.log("对方发来的文件太大或大小不对（$size），已拒绝")
            return
        }
        if (chunk <= 0 || total <= 0 || total > 64_000) return
        ensureWatchdog()

        val display = safeName(name)
        val dst = File(mediaDir(ctx), "in_$tid${extOf(display)}")
        val raf = try {
            RandomAccessFile(dst, "rw")
        } catch (e: Exception) {
            Core.log("准备接收文件失败：${e.message}")
            return
        }
        val msgId = Chat.addFile(
            false, kind, display, dst.absolutePath, size,
            state = "接收中 0%", via = "UDP", peerId = fromPeerId
        )
        udpRx[tid] = UdpRx(tid, msgId, size, chunk, total, dst, raf, fromPeerId)
        Core.log("对方开始用 UDP 发「$display」（${humanSize(size)}，$total 块）")
    }

    private fun onUdpData(body: String) {
        val p = body.split("|", limit = 3)
        if (p.size < 3) return
        val rec = udpRx[p[0]] ?: return
        rec.lastAt = System.currentTimeMillis()
        val idx = p[1].toIntOrNull() ?: return
        if (idx < 0 || idx >= rec.total) return
        if (rec.got.contains(idx)) return
        // 用每位好友各自的密钥尝试解密；解出的好友必须和该文件头登记的一致
        val dec = Secure.decryptBytesForPeer(p[2]) ?: return
        val (keyPeer, bytes) = dec
        if (keyPeer != rec.peerId) return
        try {
            rec.raf.seek(idx.toLong() * rec.chunk)
            rec.raf.write(bytes)
        } catch (e: Exception) {
            failUdpRx(rec, "写文件失败：${e.message}")
            return
        }
        rec.got.add(idx)
        val pct = rec.got.size * 100 / rec.total
        if (pct != rec.lastPct) {
            rec.lastPct = pct
            Chat.setFileState(rec.msgId, "接收中 $pct%", save = false)
        }
        // 全部到齐就直接收尾：万一「发完了」那一包丢了，也不用干等
        if (rec.got.size >= rec.total) finishUdpRx(rec)
    }

    private fun onUdpEnd(tid: String) {
        val rec = udpRx[tid] ?: return
        rec.lastAt = System.currentTimeMillis()
        if (rec.got.size >= rec.total) {
            finishUdpRx(rec)
            return
        }
        rec.nackRounds++
        if (rec.nackRounds > UDP_MAX_ROUNDS) {
            failUdpRx(rec, "丢包太多，只收到 ${rec.got.size}/${rec.total} 块")
            return
        }
        val missing = ArrayList<Int>()
        for (i in 0 until rec.total) {
            if (!rec.got.contains(i)) missing.add(i)
            // 一包别塞太多：IPv6 上超过 MTU 会被分片，容易整包丢掉
            if (missing.size >= 120) break
        }
        Core.engine?.sendPacket("$U_NACK$tid|" + missing.joinToString(","), rec.peerId)
        Chat.setFileState(
            rec.msgId,
            "接收中 ${rec.got.size * 100 / rec.total}%",
            save = false
        )
        Core.log("文件缺 ${missing.size} 块，已请对方补发（第 ${rec.nackRounds} 次）")
    }

    private fun finishUdpRx(rec: UdpRx) {
        udpRx.remove(rec.tid)
        try {
            rec.raf.close()
        } catch (_: Exception) {
        }
        Chat.setFileState(rec.msgId, "")
        Core.engine?.sendPacket("$U_OK${rec.tid}", rec.peerId)
        Core.log("已收到文件「${rec.file.name}」")
    }

    private fun failUdpRx(rec: UdpRx, why: String) {
        udpRx.remove(rec.tid)
        try {
            rec.raf.close()
        } catch (_: Exception) {
        }
        rec.file.delete()
        Chat.setFileState(rec.msgId, why, ok = false)
        Core.log("UDP 接收文件失败：$why")
    }

    // ---------------- 补包与确认（发送方） ----------------

    private fun onUdpNack(body: String, fromPeerId: String) {
        val p = body.split("|", limit = 2)
        if (p.size < 2) return
        val tx = udpTx[p[0]] ?: return
        if (fromPeerId.isNotEmpty() && tx.peerId != fromPeerId) return
        if (tx.done || tx.failed || tx.busy) return
        tx.rounds++
        if (tx.rounds > UDP_MAX_ROUNDS) {
            failUdpTx(tx, "对方一直没收全，放弃了")
            return
        }
        val idxs = p[1].split(",").mapNotNull { it.trim().toIntOrNull() }
        // 补包会读文件、逐包发送，放到单独线程，别把收包线程堵住
        tx.busy = true
        Thread({ resendMissing(tx, idxs) }, "file-resend").start()
    }

    private fun resendMissing(tx: UdpTx, idxs: List<Int>) {
        try {
            val engine = Core.engine ?: return
            Core.log("对方缺 ${idxs.size} 块，补发第 ${tx.rounds} 轮")
            RandomAccessFile(tx.file, "r").use { raf ->
                val len = raf.length()
                for (i in idxs) {
                    if (i < 0 || i >= tx.total) continue
                    val offset = i.toLong() * tx.chunk
                    val n = minOf(tx.chunk.toLong(), len - offset).toInt()
                    if (n <= 0) continue
                    val buf = ByteArray(n)
                    raf.seek(offset)
                    raf.readFully(buf)
                    val enc = Secure.encryptBytesForPeer(tx.peerId, buf) ?: return
                    if (!engine.sendPacket("$U_DATA${tx.tid}|$i|$enc", tx.peerId)) return
                    Thread.sleep(UDP_SEND_GAP_MS)
                }
            }
            engine.sendPacket("$U_END${tx.tid}", tx.peerId)
        } catch (e: Exception) {
            Core.log("补发失败：${e.message}")
        } finally {
            tx.busy = false
        }
    }

    private fun onUdpOk(tid: String, fromPeerId: String) {
        val tx = udpTx[tid] ?: return
        if (fromPeerId.isNotEmpty() && tx.peerId != fromPeerId) return
        udpTx.remove(tid)
        tx.done = true
        Chat.setFileState(tx.msgId, "")
        Core.log("对方已收全「${tx.file.name}」")
    }

    // ---------------- 兜底 ----------------

    /** 长时间没有新包就判失败，避免对方掉线后一直停在「接收中」。 */
    @Synchronized
    private fun ensureWatchdog() {
        if (watchdog != null) return
        watchdog = Thread({
            while (true) {
                try {
                    Thread.sleep(5_000)
                } catch (_: InterruptedException) {
                }
                val now = System.currentTimeMillis()
                for (tid in udpRx.keys.toList()) {
                    val rec = udpRx[tid] ?: continue
                    if (now - rec.lastAt > UDP_STALE_MS) {
                        failUdpRx(rec, "太久没收到数据，传输中断")
                    }
                }
            }
        }, "file-udp-watch").apply {
            isDaemon = true
            start()
        }
    }
}