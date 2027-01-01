package com.example.roamkeep

import android.net.ConnectivityManager
import android.net.Network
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
 * 多对端版：同一个 UDP 端口同时维护多位好友的链路状态（地址、候选历史、重连、重传队列）。
 *  - 加密帧（MSG/CTL）用每位好友各自的会话密钥解密，能解开就确定发送者，天然认证来源；
 *  - HELLO 带发送方设备号 + 会话密钥 HMAC，验签通过才更新该好友地址；旧版无签名 HELLO
 *    只按已知地址匹配，不更新任何状态（兼容旧版对端）；
 *  - 未知来源、验签失败或解不开的包直接忽略，不再顶掉现有连接。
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
        private const val SEEN_MAX = 2000
        // 消息 seq 随机起始：进程重启后不能从 1 重新开始，
        // 否则对端（没重启）的 seenSeq 去重集合会把新进程发来的 seq=1 当成重复消息直接丢掉。
        private val seqRandom = java.security.SecureRandom()
    }

    private class Pending(
        val data: ByteArray,
        var attempts: Int,
        var nextAt: Long
    )

    /** 一位好友的独立 UDP 链路。 */
    private class PeerLink(val peerId: String) {
        @Volatile var peer: InetSocketAddress? = null
        @Volatile var lastInboundAt = 0L
        @Volatile var burstLeft = 0
        @Volatile var reconnecting = false
        @Volatile var lastProbeAt = 0L
        @Volatile var txLogged = false
        val history = ArrayList<InetSocketAddress>()
        val pending = ConcurrentHashMap<Int, Pending>()
        val seenSeq = Collections.synchronizedSet(HashSet<Int>())
        var seqNo = seqRandom.nextInt(1_000_000_000) + 1
    }

    private var socket: DatagramSocket? = null
    private var rxThread: Thread? = null
    private var txThread: Thread? = null
    private var monitorThread: Thread? = null

    @Volatile private var running = false
    @Volatile private var activePeerId = ""
    @Volatile private var localKey = ""
    @Volatile private var lastBadLogAt = 0L
    @Volatile private var lastTxFailLogAt = 0L
    private var cm: ConnectivityManager? = null
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var boundNetwork: Network? = null

    private val links = ConcurrentHashMap<String, PeerLink>()
    private val lock = Any()

    // ---------------- 生命周期 ----------------

    @Synchronized
    fun start() {
        if (running) return
        val s = DatagramSocket(null)
        s.reuseAddress = true
        s.soTimeout = 400
        // 关键：Android 移动网络下（默认数据网络 cmnet + IMS 网络并存），未绑定默认网络的 UDP socket
        // 在 5G 上发送会 ENETUNREACH。socket 必须先绑定默认网络（再 bind 本地地址），
        // 同时把 :net 进程的默认网络也固定到当前默认数据网络，并监听默认网络切换。
        val manager = Core.appContext?.getSystemService(ConnectivityManager::class.java)
        cm = manager
        val net = manager?.activeNetwork
        if (net != null) {
            try {
                net.bindSocket(s)
                boundNetwork = net
                Core.log("UDP socket 已绑定默认数据网络")
            } catch (e: Exception) {
                boundNetwork = null
                Core.log("UDP 绑定默认网络失败：${e.javaClass.simpleName}: ${e.message ?: ""}")
            }
            try {
                manager.bindProcessToNetwork(net)
            } catch (e: Exception) {
                Core.log("进程绑定默认网络失败：${e.javaClass.simpleName}: ${e.message ?: ""}")
            }
        } else {
            Core.log("尚未拿到默认数据网络，UDP 先按系统默认路由发送")
        }
        s.bind(InetSocketAddress(InetAddress.getByName("::"), port))
        socket = s
        if (manager != null) {
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    rebindSocket(network)
                }

                override fun onLost(network: Network) {
                    if (boundNetwork == network) {
                        boundNetwork = null
                        try { cm?.bindProcessToNetwork(null) } catch (_: Exception) {}
                    }
                }
            }
            try {
                manager.registerDefaultNetworkCallback(cb)
                netCallback = cb
            } catch (_: Exception) {
                netCallback = null
            }
        }

        running = true
        localKey = Core.localKey()
        links.clear()
        loadPeersFromRendezvous()
        activePeerId = Core.activePeerId.ifEmpty { links.keys.firstOrNull().orEmpty() }
        refreshActiveStatus()
        Core.log("UDP 端口 $port 已开放，本机地址变化会自动触发重连（多对端模式）")

        rxThread = Thread({ rxLoop() }, "roam-rx").also { it.isDaemon = true; it.start() }
        txThread = Thread({ txLoop() }, "roam-tx").also { it.isDaemon = true; it.start() }
        monitorThread = Thread({ monitorLoop() }, "roam-mon").also { it.isDaemon = true; it.start() }
    }

    @Synchronized
    fun stop() {
        running = false
        try {
            val cb = netCallback
            if (cb != null) cm?.unregisterNetworkCallback(cb)
        } catch (_: Exception) {
        }
        netCallback = null
        cm = null
        boundNetwork = null
        try { socket?.close() } catch (_: Exception) {}
        socket = null
        for (l in links.values) l.pending.clear()
        links.clear()
        Core.engine = null
    }

    /** 默认网络切换（Wi-Fi ↔ 5G 等）后把 UDP socket 重新绑定到新网络，并让所有对端立即重新探测。 */
    @Synchronized
    private fun rebindSocket(network: Network) {
        val s = socket ?: return
        if (s.isClosed) return
        try {
            network.bindSocket(s)
        } catch (e: Exception) {
            Core.log("UDP 重绑默认网络失败：${e.javaClass.simpleName}: ${e.message ?: ""}")
            return
        }
        try {
            cm?.bindProcessToNetwork(network)
        } catch (_: Exception) {
        }
        val changed = boundNetwork != network
        boundNetwork = network
        if (changed) {
            Core.log("默认网络已切换，UDP 已重新绑定并开始重新探测")
            for (link in links.values) {
                link.burstLeft = BURST_COUNT
                link.lastProbeAt = 0L
                link.txLogged = false
            }
        }
    }

    /** 启动时从会合层恢复每位好友上次用过的地址，快速恢复连接。 */
    private fun loadPeersFromRendezvous() {
        val snap = Rendezvous.peersSnapshot()
        for (p in snap) {
            val link = linkFor(p.deviceId)
            val raw = if (p.lastAddrs.isNotEmpty()) p.lastAddrs
            else if (p.deviceId == Core.activePeerId) Core.savedPeers()
            else emptyList()
            if (link.peer == null && raw.isNotEmpty()) {
                val resolved = raw.mapNotNull { toAddress(it) }
                if (resolved.isNotEmpty()) {
                    synchronized(lock) { for (r in resolved) addHistoryLocked(link, r) }
                    link.peer = resolved.first()
                    link.burstLeft = BURST_COUNT
                    if (p.deviceId == Core.activePeerId) {
                        Core.log("沿用上次的对端地址：${display(link.peer!!)}")
                        Core.peerText = display(link.peer!!)
                    }
                }
            }
        }
    }

    // ---------------- 对端管理 ----------------

    private fun linkFor(peerId: String): PeerLink {
        if (peerId.isEmpty()) return PeerLink("")
        links[peerId]?.let { return it }
        val created = PeerLink(peerId)
        return links.putIfAbsent(peerId, created) ?: created
    }

    /** 让引擎里的好友列表与会合层保持一致（配对、删除、切换好友后调用）。 */
    fun syncPeers() {
        val snap = Rendezvous.peersSnapshot()
        val ids = snap.map { it.deviceId }.toSet()
        for (id in ids) linkFor(id)
        for (id in links.keys.toList()) {
            if (id !in ids) links.remove(id)
        }
        if (activePeerId.isEmpty() || activePeerId !in ids) {
            activePeerId = Core.activePeerId.ifEmpty { snap.firstOrNull()?.deviceId.orEmpty() }
        }
        refreshActiveStatus()
    }

    /** 切换当前聊天好友：只换默认发送目标和状态展示，不动其他好友的链路。 */
    fun setActivePeer(peerId: String) {
        activePeerId = peerId
        refreshActiveStatus()
    }

    /** 会合读到 / 手动填入某位好友的候选地址：只重置这一位好友的探测状态。 */
    fun updatePeerAddrs(peerId: String, raw: List<String>) {
        val pid = peerId.ifEmpty { activePeerId }
        if (pid.isEmpty()) return
        val resolved = raw.mapNotNull { toAddress(it) }
        if (resolved.isEmpty()) {
            Core.log("没有可用的对端地址")
            return
        }
        val link = linkFor(pid)
        synchronized(lock) {
            link.history.clear()
            for (r in resolved) addHistoryLocked(link, r)
        }
        link.peer = resolved.first()
        link.lastInboundAt = 0L
        link.reconnecting = false
        link.burstLeft = BURST_COUNT
        link.lastProbeAt = 0L
        if (pid == activePeerId) {
            Core.peerText = display(resolved.first())
            Core.stateText = "探测中…"
            Core.stateOk = false
        }
        Core.log("开始探测「${peerName(pid)}」的 ${resolved.size} 个候选地址：" +
            resolved.joinToString(", ") { display(it) })
    }

    /** 旧接口：给当前好友设置候选地址并立刻探测。 */
    fun setPeers(raw: List<String>) {
        updatePeerAddrs(activePeerId, raw)
    }

    /** 清空某位好友的候选地址和连接状态（该好友还没有已知地址时）。 */
    fun clearPeerAddrs(peerId: String) {
        val link = links[peerId] ?: return
        synchronized(lock) { link.history.clear() }
        link.peer = null
        link.lastInboundAt = 0L
        link.burstLeft = 0
        link.reconnecting = false
        link.lastProbeAt = 0L
        link.pending.clear()
        if (peerId == activePeerId) refreshActiveStatus()
    }

    /** 删除好友：移除他的链路和未发完的队列。 */
    fun removePeer(peerId: String) {
        val link = links.remove(peerId) ?: return
        synchronized(lock) { link.history.clear() }
        link.pending.clear()
        if (activePeerId == peerId) {
            activePeerId = links.keys.firstOrNull().orEmpty()
            refreshActiveStatus()
        }
    }

    /** 清空所有好友的链路状态（清空全部好友时用）。 */
    fun resetPeers() {
        for (link in links.values) {
            synchronized(lock) { link.history.clear() }
            link.peer = null
            link.lastInboundAt = 0L
            link.burstLeft = 0
            link.reconnecting = false
            link.lastProbeAt = 0L
            link.pending.clear()
        }
        refreshActiveStatus()
    }

    /** 是否已经知道某位好友的地址（默认当前好友）。 */
    fun hasPeer(peerId: String = ""): Boolean {
        val pid = peerId.ifEmpty { activePeerId }
        return links[pid]?.peer != null
    }

    /** 某位好友当前是否在线（最近 9 秒内收到过经过验证的包）。 */
    fun isOnline(peerId: String = ""): Boolean {
        val pid = peerId.ifEmpty { activePeerId }
        val link = links[pid] ?: return false
        val at = link.lastInboundAt
        return at > 0L && System.currentTimeMillis() - at <= SILENCE_MS
    }

    fun lastHeard(peerId: String): Long = links[peerId]?.lastInboundAt ?: 0L

    /**
     * 候选对端地址：当前地址优先，其次是最新用过的历史地址。
     * TCP 通道用当前好友的这份列表逐个尝试，换网后也能连到新地址。
     */
    fun peerCandidates(peerId: String = ""): List<String> {
        val pid = peerId.ifEmpty { activePeerId }
        val link = links[pid] ?: return emptyList()
        val out = LinkedHashSet<String>()
        link.peer?.address?.hostAddress?.substringBefore('%')?.let { out.add(it) }
        synchronized(lock) {
            for (a in link.history) a.address?.hostAddress?.substringBefore('%')?.let { out.add(it) }
        }
        return out.take(4)
    }

    // ---------------- 发送 ----------------

    fun sendMessage(text: String, peerId: String = ""): Boolean {
        val pid = peerId.ifEmpty { activePeerId }
        val link = links[pid] ?: run {
            Core.log("尚未连接，无法发送")
            return false
        }
        val target = link.peer ?: run {
            Core.log("尚未连接，无法发送")
            return false
        }
        val enc = Secure.encryptTextForPeer(pid, text) ?: run {
            Core.log("没有会话密钥，这条消息无法加密，已取消发送")
            return false
        }
        val seq = synchronized(link) { link.seqNo++ }
        val payload = "$TAG|MSG|$seq|$enc".toByteArray(StandardCharsets.UTF_8)
        if (payload.size > MAX_DGRAM) {
            Core.log("消息过长（加密后上限约 ${MAX_DGRAM - 60} 字节）")
            return false
        }
        link.pending[seq] = Pending(payload, 1, System.currentTimeMillis() + ACK_WAIT_MS)
        sendTo(target, payload)
        return true
    }

    /**
     * 发一条加密控制帧（昵称/头像更新通知、确认等）。不进重传队列，丢了靠会合仓库兜底。
     */
    fun sendControl(plain: String, peerId: String = ""): Boolean {
        val pid = peerId.ifEmpty { activePeerId }
        val link = links[pid] ?: return false
        val target = link.peer ?: return false
        val enc = Secure.encryptTextForPeer(pid, plain) ?: return false
        val seq = synchronized(link) { link.seqNo++ }
        val payload = "$TAG|CTL|$seq|$enc".toByteArray(StandardCharsets.UTF_8)
        if (payload.size > MAX_DGRAM) return false
        sendTo(target, payload)
        return true
    }

    /**
     * 原样发一个文本包给指定好友（默认当前好友，图片/文件分块用）。
     * 不进聊天重传队列：文件有自己的重传与补包机制，避免和文字消息互相拖慢。
     */
    fun sendPacket(text: String, peerId: String = ""): Boolean {
        val pid = peerId.ifEmpty { activePeerId }
        val target = links[pid]?.peer ?: return false
        sendTo(target, text)
        return true
    }

    // ---------------- 发送循环 ----------------

    private fun txLoop() {
        while (running) {
            val now = System.currentTimeMillis()
            val all = links.values.toList()
            var anyBurst = false
            for (link in all) {
                val current = link.peer
                val silent = current == null || link.lastInboundAt == 0L ||
                    now - link.lastInboundAt > SILENCE_MS
                if (silent && !link.reconnecting && current != null && link.lastInboundAt != 0L) {
                    link.reconnecting = true
                    if (link.peerId == activePeerId) {
                        Core.stateText = "重连中…（对端静默超过 9 秒）"
                        Core.stateOk = false
                    }
                    Core.log("「${peerName(link.peerId)}」静默超过 9 秒，进入重连模式")
                }
                if (!silent) link.reconnecting = false

                if (link.burstLeft > 0) {
                    anyBurst = true
                    val probe = probePayload(link)
                    var sentAny = false
                    for (t in targets(link, current)) if (sendTo(t, probe)) sentAny = true
                    if (sentAny) logFirstProbe(link, current ?: targets(link, current).firstOrNull())
                    link.burstLeft--
                } else {
                    val interval = if (silent) PROBE_RECONNECT_MS else PROBE_ACTIVE_MS
                    if (now - link.lastProbeAt >= interval) {
                        link.lastProbeAt = now
                        val probe = probePayload(link)
                        if (silent) {
                            // 重连：把该好友的当前地址和历史地址全部轮询一遍
                            var sentAny = false
                            for (t in targets(link, current)) if (sendTo(t, probe)) sentAny = true
                            if (sentAny) logFirstProbe(link, current ?: targets(link, current).firstOrNull())
                        } else if (current != null) {
                            if (sendTo(current, probe)) logFirstProbe(link, current)
                            Core.heartbeat++
                        }
                    }
                }

                retransmit(now, link)
            }
            sleepQuiet(if (anyBurst) BURST_GAP_MS else 80L)
        }
    }

    private fun retransmit(now: Long, link: PeerLink) {
        if (link.pending.isEmpty()) return
        val target = link.peer ?: targets(link, null).firstOrNull() ?: return
        val it = link.pending.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            val p = entry.value
            if (now < p.nextAt) continue
            if (p.attempts >= MAX_ATTEMPTS) {
                it.remove()
                Core.log("发给「${peerName(link.peerId)}」的消息发送失败：对端无回执（通道可能已中断）")
                continue
            }
            sendTo(target, p.data)
            p.attempts++
            p.nextAt = now + ACK_WAIT_MS * p.attempts
        }
    }

    private fun targets(link: PeerLink, current: InetSocketAddress?): List<InetSocketAddress> {
        val set = LinkedHashSet<InetSocketAddress>()
        current?.let { set.add(it) }
        synchronized(lock) { set.addAll(link.history) }
        return set.toList()
    }

    /** 每个好友第一次成功发出探测包时记一条日志，便于在诊断页确认发送是否真的执行了。 */
    private fun logFirstProbe(link: PeerLink, to: InetSocketAddress?) {
        if (link.txLogged || to == null) return
        link.txLogged = true
        Core.log("已向「${peerName(link.peerId)}」发出 UDP 探测：${display(to)}")
    }

    private fun sendTo(to: InetSocketAddress, payload: ByteArray): Boolean {
        val s = socket ?: return false
        if (s.isClosed) return false
        return try {
            s.send(DatagramPacket(payload, payload.size, to))
            true
        } catch (e: Exception) {
            // 发送失败不要静默吞掉：诊断页能看到是哪个地址、什么异常，方便区分网络不可达还是入站被拦
            val now = System.currentTimeMillis()
            if (now - lastTxFailLogAt > 5000L) {
                lastTxFailLogAt = now
                Core.log("UDP 发送失败：${e.javaClass.simpleName}: ${e.message ?: ""} → ${display(to)}")
            }
            false
        }
    }

    private fun sendTo(to: InetSocketAddress, text: String): Boolean =
        sendTo(to, text.toByteArray(StandardCharsets.UTF_8))

    /** 新版 HELLO 带发送方设备号 + HMAC；密钥还没准备好时退回旧格式。 */
    private fun probePayload(link: PeerLink): ByteArray {
        val ts = System.currentTimeMillis().toString()
        val dev = Rendezvous.deviceId
        val tag = if (dev.isNotEmpty()) Secure.helloTag(link.peerId, ts, dev) else null
        val text = if (tag != null) "$TAG|HELLO|$ts|$dev|$tag" else "$TAG|HELLO|$ts"
        return text.toByteArray(StandardCharsets.UTF_8)
    }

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
            try {
                when {
                    text.startsWith("$TAG|HELLO|") -> handleHello(text, from, now)
                    text.startsWith("$TAG|ACK|") -> Unit // 心跳回执：收到包本身已由 HELLO 验签确认
                    text.startsWith("$TAG|ACKMSG|") -> handleAckMsg(text, from)
                    text.startsWith("$TAG|MSG|") -> handleIncomingMessage(text, from, now)
                    text.startsWith("$TAG|CTL|") -> handleIncomingControl(text, from, now)
                    text.startsWith("$TAG|FM|") || text.startsWith("$TAG|FD|") ||
                        text.startsWith("$TAG|FE|") || text.startsWith("$TAG|FN|") ||
                        text.startsWith("$TAG|FO|") -> handleFileFrame(text, from, now)
                }
            } catch (e: Exception) {
                Core.log("处理 UDP 包异常：${e.message}")
            }
        }
    }

    private fun handleHello(text: String, from: InetSocketAddress, now: Long) {
        val parts = text.split("|")
        val ts = parts.getOrNull(2).orEmpty()
        val dev = parts.getOrNull(3)?.trim().orEmpty()
        val tag = parts.getOrNull(4)?.trim().orEmpty()
        if (dev.isNotEmpty() && tag.isNotEmpty()) {
            // 新版：必须验签通过才认这个来源
            if (!Secure.verifyHelloTag(dev, ts, dev, tag)) {
                badPacket("HELLO 验签失败")
                return
            }
            val link = links[dev] ?: run {
                badPacket("HELLO 来自未配对的设备")
                return
            }
            markAlive(link, from, now)
            sendTo(from, "$TAG|ACK|$ts")
            return
        }
        // 旧版无签名 HELLO：只按已知地址匹配，不更新地址；回 ACK 帮旧版对端显示已连通
        val link = findByAddress(from)
        if (link != null) {
            markAlive(link, from, now)
            sendTo(from, "$TAG|ACK|$ts")
        } else {
            sendTo(from, "$TAG|ACK|$ts")
            badPacket("未知来源的 HELLO")
        }
    }

    private fun handleAckMsg(text: String, from: InetSocketAddress) {
        val seq = text.substringAfterLast('|').toIntOrNull() ?: return
        val link = findByAddress(from) ?: return
        link.pending.remove(seq)
    }

    private fun handleIncomingMessage(text: String, from: InetSocketAddress, now: Long) {
        val parts = text.split("|", limit = 4)
        if (parts.size < 4) return
        val seq = parts[2].toIntOrNull() ?: return
        val dec = Secure.decryptForPeer(parts[3]) ?: run {
            badPacket("加密消息解不开")
            return
        }
        val (peerId, plain) = dec
        val link = links[peerId] ?: run {
            badPacket("消息来自未配对的设备")
            return
        }
        // 能用这位好友的密钥解开，就证明来源确实是他：可放心用源地址自愈地址变化
        markAlive(link, from, now)
        sendTo(from, "$TAG|ACKMSG|$seq")
        val fresh = link.seenSeq.add(seq)
        if (link.seenSeq.size > SEEN_MAX) link.seenSeq.clear()
        if (!fresh) return
        link.pending.remove(seq)
        // \u0001 开头是控制帧（昵称/头像更新通知与确认），不显示为聊天消息
        if (plain.startsWith("\u0001") && Rendezvous.onProfileControl(plain, peerId)) return
        Chat.add(false, plain, "UDP", peerId = peerId)
        Core.log("[${peerName(peerId)}] $plain")
    }

    private fun handleIncomingControl(text: String, from: InetSocketAddress, now: Long) {
        val parts = text.split("|", limit = 4)
        if (parts.size < 4) return
        val dec = Secure.decryptForPeer(parts[3]) ?: run {
            badPacket("控制帧解不开")
            return
        }
        val (peerId, plain) = dec
        val link = links[peerId] ?: return
        markAlive(link, from, now)
        if (plain.startsWith("\u0001")) {
            Rendezvous.onProfileControl(plain, peerId)
        }
    }

    private fun handleFileFrame(text: String, from: InetSocketAddress, now: Long) {
        val link = findByAddress(from)
        // 文件头帧 FM 本身不加密：只接受来自已知地址的 FM，并标记这位好友活跃；
        // 分块数据 FD 的密钥校验与 peerId 归属在 FileTransfer 里按 tid 做。
        if (link != null && text.startsWith("$TAG|FM|")) {
            markAlive(link, from, now)
        }
        FileTransfer.onUdp(text, link?.peerId.orEmpty())
    }

    /** 证明来自某位好友的包（验签 HELLO 或可解密帧）到达：更新在线时间 / 地址自愈 / 状态文字。 */
    private fun markAlive(link: PeerLink, from: InetSocketAddress, now: Long) {
        val prevPeer = link.peer
        val prevInbound = link.lastInboundAt
        if (prevPeer != from) {
            link.peer = from
            synchronized(lock) { addHistoryLocked(link, from) }
            val gap = if (prevInbound == 0L) 0L else now - prevInbound
            if (prevPeer == null) {
                Core.log("收到「${peerName(link.peerId)}」首包 ${display(from)}，通道已建立")
            } else {
                Core.peerChanges++
                if (gap > 1500) {
                    Core.recoverOk++
                    Core.lastGapMs = gap
                }
                val gapText = String.format(Locale.US, "%.1f", gap / 1000.0)
                Core.log("★ 「${peerName(link.peerId)}」地址变化 ${display(prevPeer)} → ${display(from)}（中断 ${gapText} 秒，已自动恢复）")
            }
        } else if (link.reconnecting) {
            val gap = if (prevInbound == 0L) 0L else now - prevInbound
            Core.recoverOk++
            Core.lastGapMs = gap
            val gapText = String.format(Locale.US, "%.1f", gap / 1000.0)
            Core.log("★ 「${peerName(link.peerId)}」地址未变、链路恢复（中断 ${gapText} 秒）")
        }
        link.reconnecting = false
        link.lastInboundAt = now
        Core.lastHeardAt = now
        if (link.peerId == activePeerId) {
            refreshActiveStatus()
        }
    }

    private fun findByAddress(from: InetSocketAddress): PeerLink? {
        for (link in links.values) {
            if (link.peer == from) return link
            synchronized(lock) {
                if (link.history.any { it == from }) return link
            }
        }
        return null
    }

    private fun refreshActiveStatus() {
        val link = links[activePeerId]
        val peer = link?.peer
        if (link == null || peer == null) {
            // 当前好友还没有地址：必须把状态清掉，不能沿用上一位好友的“已连接/可发送”
            Core.peerText = "-"
            Core.stateOk = false
            Core.stateText = "尚未连接"
            return
        }
        Core.peerText = display(peer)
        val now = System.currentTimeMillis()
        val online = link.lastInboundAt > 0L && now - link.lastInboundAt <= SILENCE_MS
        Core.stateOk = online
        Core.stateText = when {
            online -> "已连接 ${display(peer)}"
            link.reconnecting -> "重连中…（对端静默超过 9 秒）"
            link.lastInboundAt == 0L -> "探测中…"
            else -> "已连接 ${display(peer)}"
        }
    }

    private fun peerName(peerId: String): String {
        val n = Rendezvous.peersSnapshot().firstOrNull { it.deviceId == peerId }?.name.orEmpty()
        return n.ifEmpty { peerId.take(8) }
    }

    /** 未知来源 / 验签失败 / 解不开的包：不改任何状态，日志限速避免被垃圾包刷屏。 */
    private fun badPacket(why: String) {
        val now = System.currentTimeMillis()
        if (now - lastBadLogAt > 5000L) {
            lastBadLogAt = now
            Core.log("忽略无法验证的 UDP 包（$why）")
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
                    for (link in links.values) link.burstLeft = BURST_COUNT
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

    private fun addHistoryLocked(link: PeerLink, addr: InetSocketAddress) {
        link.history.removeAll { it == addr }
        link.history.add(0, addr)
        while (link.history.size > HISTORY_MAX) link.history.removeAt(link.history.size - 1)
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
