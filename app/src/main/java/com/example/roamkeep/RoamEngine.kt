package com.example.roamkeep

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * 漫游重连协议（无服务器、纯 UDP）。
 *
 * 核心规则只有两条：
 *  1. 谁换网，谁主动连发探测包；
 *  2. 谁没换网，谁负责「看到新源地址就更新通讯录」。
 *
 * 因此收到合法包时，一定以包的源地址（而不是记录的旧地址）作为新的发送目标。
 */
class RoamEngine(private val port: Int = Core.PORT) {

    companion object {
        private const val TAG = "RK1"
        private const val PROBE_ACTIVE_MS = 2000L   // 已连通时的心跳间隔
        private const val PROBE_RECONNECT_MS = 1000L // 重连模式下的探测间隔
        private const val SILENCE_MS = 9000L        // 超过这个时间没收到包 → 进入重连
        private const val BURST_COUNT = 10          // 本机换网后连发次数
        private const val BURST_GAP_MS = 100L
        private const val HISTORY_MAX = 8
        private const val ACK_WAIT_MS = 500L
        private const val MAX_ATTEMPTS = 5
        private const val MAX_DGRAM = 1100          // 不超过 IPv6 最小 MTU，绕开蜂窝大包黑洞
    }

    private class Pending(
        val data: ByteArray,
        var attempts: Int,
        var nextAt: Long
    )

    private var socket: DatagramSocket? = null
    private var rxThread: Thread? = null
    private var txThread: Thread? = null
    private var monitorThread: Thread? = null

    @Volatile private var running = false
    @Volatile private var peer: InetSocketAddress? = null
    @Volatile private var lastInboundAt = 0L
    @Volatile private var burstLeft = 0
    @Volatile private var reconnecting = false
    @Volatile private var localKey = ""

    private val history = ArrayList<InetSocketAddress>()
    private val lock = Any()
    private val pending = ConcurrentHashMap<Int, Pending>()
    private val seenSeq = Collections.synchronizedSet(HashSet<Int>())
    private var seqNo = 1

    // ---------------- 生命周期 ----------------

    @Synchronized
    fun start() {
        if (running) return
        val s = DatagramSocket(null)
        s.reuseAddress = true
        s.soTimeout = 400
        s.bind(InetSocketAddress(InetAddress.getByName("::"), port))
        socket = s

        running = true
        lastInboundAt = 0L
        localKey = Core.localKey()
        synchronized(lock) {
            history.clear()
            for (saved in Core.savedPeers()) {
                toAddress(saved)?.let {
                    if (history.none { h -> h == it }) history.add(it)
                }
            }
            peer = history.firstOrNull()
        }
        if (peer != null) {
            Core.log("沿用上次的对端地址：${display(peer!!)}")
            Core.peerText = display(peer!!)
            burstLeft = BURST_COUNT
        }
        Core.log("UDP 端口 $port 已开放，本机地址变化会自动触发重连")

        rxThread = Thread({ rxLoop() }, "roam-rx").also { it.isDaemon = true; it.start() }
        txThread = Thread({ txLoop() }, "roam-tx").also { it.isDaemon = true; it.start() }
        monitorThread = Thread({ monitorLoop() }, "roam-mon").also { it.isDaemon = true; it.start() }
    }

    @Synchronized
    fun stop() {
        running = false
        try { socket?.close() } catch (_: Exception) {}
        socket = null
        pending.clear()
        Core.engine = null
    }

    // ---------------- 对外操作 ----------------

    /** 用户点了「开始连接」：设置候选地址并立刻连发探测。 */
    fun setPeers(raw: List<String>) {
        val resolved = raw.mapNotNull { toAddress(it) }
        if (resolved.isEmpty()) {
            Core.log("没有可用的对端地址")
            return
        }
        synchronized(lock) {
            history.clear()
            for (r in resolved) addHistoryLocked(r)
        }
        peer = resolved.first()
        lastInboundAt = 0L
        burstLeft = BURST_COUNT
        Core.peerText = display(resolved.first())
        Core.savePeers(resolved.mapNotNull { it.address?.hostAddress })
        Core.stateText = "探测中…"
        Core.stateOk = false
        Core.log("开始探测 ${resolved.size} 个候选地址：" +
            resolved.joinToString(", ") { display(it) })
    }

    /** 是否已经知道对方地址（说明曾经连通或刚粘贴过地址）。 */
    fun hasPeer(): Boolean = peer != null

    /** 换了聊天对象：清掉上一位好友的地址，别把消息发给错的人。 */
    fun resetPeers() {
        synchronized(lock) { history.clear() }
        peer = null
        lastInboundAt = 0L
        burstLeft = 0
        reconnecting = false
        Core.peerText = "-"
        Core.stateText = "未开始"
        Core.stateOk = false
        Core.savePeers(emptyList())
    }

    /**
     * 候选对端地址：当前地址优先，其次是最新用过的历史地址。
     * TCP 通道用这份列表逐个尝试，换网后也能连到新地址。
     */
    fun peerCandidates(): List<String> {
        val out = LinkedHashSet<String>()
        peer?.address?.hostAddress?.substringBefore('%')?.let { out.add(it) }
        synchronized(lock) {
            for (a in history) a.address?.hostAddress?.substringBefore('%')?.let { out.add(it) }
        }
        return out.take(4)
    }

    fun sendMessage(text: String): Boolean {
        val target = peer ?: run {
            Core.log("尚未连接，无法发送")
            return false
        }
        val enc = Secure.encryptText(text) ?: run {
            Core.log("没有会话密钥，这条消息无法加密，已取消发送")
            return false
        }
        val seq = synchronized(this) { seqNo++ }
        val payload = "$TAG|MSG|$seq|$enc".toByteArray(StandardCharsets.UTF_8)
        if (payload.size > MAX_DGRAM) {
            Core.log("消息过长（加密后上限约 ${MAX_DGRAM - 60} 字节）")
            return false
        }
        pending[seq] = Pending(payload, 1, System.currentTimeMillis() + ACK_WAIT_MS)
        sendTo(target, payload)
        return true
    }

    /**
     * 发一条加密控制帧（昵称/头像更新通知、确认等）。不进重传队列，丢了靠会合仓库兜底。
     */
    fun sendControl(plain: String): Boolean {
        val target = peer ?: return false
        val enc = Secure.encryptText(plain) ?: return false
        val seq = synchronized(this) { seqNo++ }
        val payload = "$TAG|CTL|$seq|$enc".toByteArray(StandardCharsets.UTF_8)
        if (payload.size > MAX_DGRAM) return false
        sendTo(target, payload)
        return true
    }

    /**
     * 原样发一个文本包给当前对端（图片/文件分块用）。
     * 不进聊天重传队列：文件有自己的重传与补包机制，避免和文字消息互相拖慢。
     */
    fun sendPacket(text: String): Boolean {
        val target = peer ?: return false
        sendTo(target, text)
        return true
    }

    // ---------------- 发送 ----------------

    private fun txLoop() {
        var lastTx = 0L
        while (running) {
            val now = System.currentTimeMillis()
            val current = peer

            val silent = current == null || lastInboundAt == 0L ||
                now - lastInboundAt > SILENCE_MS
            if (silent && !reconnecting && current != null && lastInboundAt != 0L) {
                reconnecting = true
                Core.stateText = "重连中…（对端静默超过 9 秒）"
                Core.stateOk = false
                Core.log("对端静默超过 9 秒，进入重连模式")
            }
            if (!silent) reconnecting = false

            if (burstLeft > 0) {
                val probe = probePayload()
                for (t in targets(current)) sendTo(t, probe)
                burstLeft--
                sleepQuiet(BURST_GAP_MS)
                continue
            }

            val interval = if (silent) PROBE_RECONNECT_MS else PROBE_ACTIVE_MS
            if (now - lastTx >= interval) {
                lastTx = now
                val probe = probePayload()
                if (silent) {
                    // 重连：把当前地址和历史地址全部轮询一遍
                    for (t in targets(current)) sendTo(t, probe)
                } else if (current != null) {
                    sendTo(current, probe)
                    Core.heartbeat++
                }
            }

            retransmit(now, current)
            sleepQuiet(80)
        }
    }

    private fun retransmit(now: Long, current: InetSocketAddress?) {
        if (pending.isEmpty()) return
        val target = current ?: targets(null).firstOrNull() ?: return
        val it = pending.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            val p = entry.value
            if (now < p.nextAt) continue
            if (p.attempts >= MAX_ATTEMPTS) {
                it.remove()
                Core.log("消息发送失败：对端无回执（通道可能已中断）")
                continue
            }
            sendTo(target, p.data)
            p.attempts++
            p.nextAt = now + ACK_WAIT_MS * p.attempts
        }
    }

    private fun targets(current: InetSocketAddress?): List<InetSocketAddress> {
        val set = LinkedHashSet<InetSocketAddress>()
        current?.let { set.add(it) }
        synchronized(lock) { set.addAll(history) }
        return set.toList()
    }

    private fun sendTo(to: InetSocketAddress, payload: ByteArray) {
        val s = socket ?: return
        if (s.isClosed) return
        try {
            s.send(DatagramPacket(payload, payload.size, to))
        } catch (_: Exception) {
        }
    }

    private fun sendTo(to: InetSocketAddress, text: String) =
        sendTo(to, text.toByteArray(StandardCharsets.UTF_8))

    private fun probePayload(): ByteArray =
        "$TAG|HELLO|${System.currentTimeMillis()}".toByteArray(StandardCharsets.UTF_8)

    // ---------------- 接收 ----------------

    private fun rxLoop() {
        val buf = ByteArray(2048)
        while (running) {
            val s = socket ?: return
            val packet = DatagramPacket(buf, buf.size)
            try {
                s.receive(packet)
            } catch (_: SocketTimeoutException) {
                continue
            } catch (e: Exception) {
                if (running) {
                    Core.log("接收异常：${e.message}")
                    sleepQuiet(300)
                }
                continue
            }

            val text = String(packet.data, packet.offset, packet.length, StandardCharsets.UTF_8)
            if (!text.startsWith("$TAG|")) continue

            val from = InetSocketAddress(packet.address, packet.port)
            val now = System.currentTimeMillis()
            val prevPeer = peer
            val prevInbound = lastInboundAt
            lastInboundAt = now
            Core.lastHeardAt = now

            // 关键：永远以「包的源地址」为准，这就是漫游能自愈的原因。
            if (from != prevPeer) {
                peer = from
                synchronized(lock) { addHistoryLocked(from) }
                val gap = if (prevInbound == 0L) 0L else now - prevInbound
                if (prevPeer == null) {
                    Core.log("收到对端首包 ${display(from)}，通道已建立")
                    Core.stateText = "已连接 ${display(from)}"
                    Core.stateOk = true
                } else {
                    Core.peerChanges++
                    if (gap > 1500) {
                        Core.recoverOk++
                        Core.lastGapMs = gap
                    }
                    val gapText = String.format(Locale.US, "%.1f", gap / 1000.0)
                    Core.log("★ 对端地址变化 ${display(prevPeer)} → ${display(from)}（中断 ${gapText} 秒，已自动恢复）")
                    Core.stateText = "已连接 ${display(from)}（刚自动恢复）"
                    Core.stateOk = true
                }
                Core.peerText = display(from)
            } else if (reconnecting) {
                reconnecting = false
                val gap = now - prevInbound
                Core.recoverOk++
                Core.lastGapMs = gap
                val gapText = String.format(Locale.US, "%.1f", gap / 1000.0)
                Core.log("★ 地址未变、链路恢复（中断 ${gapText} 秒）")
                Core.stateText = "已连接 ${display(from)}（刚自动恢复）"
                Core.stateOk = true
            } else {
                Core.stateText = "已连接 ${display(from)}"
                Core.stateOk = true
            }

            when {
                text.startsWith("$TAG|HELLO|") ->
                    sendTo(from, "$TAG|ACK|" + text.substringAfterLast('|'))

                text.startsWith("$TAG|ACK|") -> {
                    // 心跳回执，无需处理（收到包本身已证明链路正常）
                }

                text.startsWith("$TAG|ACKMSG|") -> {
                    // 消息回执：清掉待重传队列，避免误报「对端无回执」
                    text.substringAfterLast('|').toIntOrNull()?.let { pending.remove(it) }
                }

                text.startsWith("$TAG|MSG|") -> handleIncomingMessage(text, from)

                // 控制帧（昵称/头像更新通知与确认），解密后交给 Rendezvous 处理
                text.startsWith("$TAG|CTL|") -> handleIncomingControl(text)

                // 图片/文件的 UDP 分块帧（FM 头 / FD 数据 / FE 结束 / FN 补包 / FO 收全）
                text.startsWith("$TAG|FM|") || text.startsWith("$TAG|FD|") ||
                    text.startsWith("$TAG|FE|") || text.startsWith("$TAG|FN|") ||
                    text.startsWith("$TAG|FO|") -> FileTransfer.onUdp(text)
            }
        }
    }

    private fun handleIncomingMessage(text: String, from: InetSocketAddress) {
        val parts = text.split("|", limit = 4)
        if (parts.size < 4) return
        val seq = parts[2].toIntOrNull() ?: return
        sendTo(from, "$TAG|ACKMSG|$seq")
        val fresh = seenSeq.add(seq)
        if (seenSeq.size > 2000) seenSeq.clear()
        if (!fresh) return
        pending.remove(seq)
        val plain = Secure.decryptText(parts[3])
        if (plain == null) {
            Core.log("[对方] 收到一条解密不了的消息（可能两边配对码不一致）")
            Chat.add(false, "（收到一条无法解密的加密消息，请检查两边是否互扫过）", "UDP", false)
            return
        }
        // \u0001 开头是控制帧（昵称/头像更新通知与确认），不显示为聊天消息
        if (plain.startsWith("\u0001") && Rendezvous.onProfileControl(plain)) return
        Chat.add(false, plain, "UDP")
        Core.log("[对方] $plain")
    }

    private fun handleIncomingControl(text: String) {
        val parts = text.split("|", limit = 4)
        if (parts.size < 4) return
        val plain = Secure.decryptText(parts[3]) ?: return
        if (plain.startsWith("\u0001")) {
            Rendezvous.onProfileControl(plain)
        }
    }

    // ---------------- 本机换网检测 ----------------

    private fun monitorLoop() {
        while (running) {
            val key = Core.localKey()
            if (key != localKey) {
                val hadBefore = localKey.isNotEmpty()
                localKey = key
                if (hadBefore) {
                    Core.localChanges++
                    Core.log("★ 本机地址变化（疑似换网），立即连发 ${BURST_COUNT} 次探测")
                    burstLeft = BURST_COUNT
                }
            }
            val addrs = Core.localAddrs()
            Core.localText = if (addrs.isEmpty()) {
                "未发现全局 IPv6 地址（当前网络可能没有 IPv6）"
            } else {
                addrs.joinToString("\n") { "${it.first}   [${it.second}]" }
            }
            sleepQuiet(1500)
        }
    }

    // ---------------- 工具 ----------------

    private fun addHistoryLocked(addr: InetSocketAddress) {
        history.removeAll { it == addr }
        history.add(0, addr)
        while (history.size > HISTORY_MAX) history.removeAt(history.size - 1)
    }

    private fun toAddress(raw: String): InetSocketAddress? {
        try {
            val v = raw.trim()
            if (v.isEmpty()) return null
            if (v.startsWith("[")) {
                val end = v.indexOf(']')
                if (end <= 0) return null
                val host = v.substring(1, end)
                val tail = v.substring(end + 1).trim().removePrefix(":").trim()
                val p = tail.toIntOrNull() ?: port
                return InetSocketAddress(InetAddress.getByName(host), p)
            }
            // 先按「整串就是一个地址」解析：IPv6 末段可能全是数字（如 ::1:1234），
            // 不能一看到末尾是数字就当成端口，否则会解析出错误的地址。
            try {
                return InetSocketAddress(InetAddress.getByName(v), port)
            } catch (_: Exception) {
            }
            // 整串解析失败，再按「地址:端口」拆开重试
            val lastColon = v.lastIndexOf(':')
            if (lastColon > 0) {
                val tail = v.substring(lastColon + 1)
                val p = tail.toIntOrNull()
                if (p != null && p in 1..65535) {
                    return InetSocketAddress(InetAddress.getByName(v.substring(0, lastColon)), p)
                }
            }
            Core.log("地址解析失败：$raw")
            return null
        } catch (e: Exception) {
            Core.log("地址解析失败：$raw")
            return null
        }
    }

    private fun display(a: InetSocketAddress): String {
        val h = a.address?.hostAddress?.substringBefore('%') ?: "?"
        return "[$h]:${a.port}"
    }

    private fun sleepQuiet(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
        }
    }
}