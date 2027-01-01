package com.example.roamkeep

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.CopyOnWriteArrayList

/** 一个配对对象：对方自己仓库的位置，加上解开它文件用的配对码。 */
class Peer(
    val service: String,
    val repo: String,
    val secret: String,
    val deviceId: String,
    @Volatile var name: String
) {
    @Volatile var lastSeen = 0L
    @Volatile var lastAddrs: List<String> = emptyList()
    @Volatile var lastError = ""
    /**
     * 本地已处理过的「对方会合文件最新一次提交」的 commit 哈希。
     * 每轮先查最新 commit 哈希：相同就直接跳过（不下载文件、不解密）；
     * 变了才下载完整文件并解密。commit 接口不可用时退回文件 sha / 本地 SHA-256。
     */
    @Volatile var lastCommit: String? = null
    /** 对方会合文件里带来的头像（base64 JPEG，内存里缓存一份用于显示）。 */
    @Volatile var avatarB64: String = ""
    @Volatile var appliedKey = ""

    fun toJson(): JSONObject = JSONObject().apply {
        put("service", service)
        put("repo", repo)
        put("secret", secret)
        put("deviceId", deviceId)
        put("name", name)
        put("addrs", JSONArray(lastAddrs))
        // 缓存对方头像，冷启动/后台进程重启后可以直接显示，不用等会合仓库读回来
        if (avatarB64.isNotEmpty()) put("avatar", avatarB64)
    }

    companion object {
        fun fromJson(o: JSONObject): Peer {
            val p = Peer(
                o.optString("service"),
                o.optString("repo"),
                o.optString("secret"),
                o.optString("deviceId"),
                o.optString("name")
            )
            p.avatarB64 = o.optString("avatar", "")
            // 多对端：把上次知道的地址一起恢复，重启后不用等会合就能探测
            val arr = o.optJSONArray("addrs")
            if (arr != null) {
                val list = ArrayList<String>()
                for (i in 0 until arr.length()) {
                    val a = arr.optString(i, "").trim()
                    if (a.isNotEmpty()) list.add(a)
                }
                p.lastAddrs = list
            }
            return p
        }
    }
}

/**
 * 会合通道：用 Git 仓库当「公告板」。
 *
 * 每台手机有自己的一个公开仓库，只往里面写一个小文件 rk/<设备号>.json，
 * 内容是「我现在有哪些 IPv6 地址」，整份文件用配对码加密。
 * 想看对方在哪，就去读对方仓库里的那个文件，读到新地址立刻去连。
 *
 * 于是「谁换网了」这件事不再需要两边同时在线：
 * 换网的一方把新地址写进仓库，另一方下次轮询就能拿到。
 */
object Rendezvous {

    const val SERVICE_GITEE = "gitee"
    const val SERVICE_GITHUB = "github"
    const val SERVICE_CUSTOM = "custom"

    private const val PREFS = "roam_rdv"
    private const val WAIT_IDLE_MS = 5_000L
    /** 哨兵值：强制下一轮重写自己的地址文件（即使本机暂时没有 IPv6 地址）。 */
    private const val FORCE_PUBLISH = "__force_publish__"
    /** 未连接时的查询节奏：刚断开查得勤，久等之后放慢。 */
    private const val IDLE_FAST_MS = 5_000L
    private const val IDLE_SLOW_MS = 30_000L
    private const val FAST_ROUNDS = 4
    private const val WAIT_LINKED_MS = 60_000L
    /** 已连接时只看本地连接状态，不发请求。 */
    private const val LINK_CHECK_MS = 1_000L
    /** 即便显示「已连接」，也定期读一次对方仓库，防止连接状态僵死导致拿不到新地址。 */
    private const val LINKED_READ_MS = 30_000L
    private const val MAX_BACKOFF_MS = 60_000L

    private var prefs: SharedPreferences? = null

    @Volatile private var loaded = false

    @Volatile var service = SERVICE_GITEE
        private set
    @Volatile var repo = ""
        private set
    @Volatile var token = ""
        private set
    @Volatile var apiBase = ""
        private set
    @Volatile var secret = ""
        private set
    @Volatile var deviceId = ""
        private set
    @Volatile var deviceName = ""
        private set
    /** 本机头像（base64 JPEG），随会合文件同步给好友；更换后调用 refreshAvatar()。 */
    @Volatile var avatarB64 = ""
        private set

    @Volatile private var running = false
    @Volatile private var woke = false
    @Volatile private var forceSync = false
    @Volatile private var publishedKey = FORCE_PUBLISH
    @Volatile private var lastPublishAt = 0L
    /** 昵称/头像刚改过：发布成功后要主动通知在线好友，并等对方确认。 */
    @Volatile private var pendingProfileNotify = false
    /** 本机发出资料更新通知后，等待对方确认的随机编号。 */
    @Volatile private var awaitingAckNonce: String? = null
    /** 收到对方的资料更新通知后，待核对并确认的资料指纹（按好友分别记录）。 */
    private class IncomingProfile(val nonce: String, val name: String, val av: String) {
        val at: Long = System.currentTimeMillis()
    }
    private val incomingProfiles = java.util.concurrent.ConcurrentHashMap<String, IncomingProfile>()
    @Volatile private var lastResult = ""
    @Volatile private var lastOkAt = 0L
    /** 上一次看到的「本机地址指纹」，用来发现换网。 */
    @Volatile private var lastLocalKey = ""

    private val peers = CopyOnWriteArrayList<Peer>()
    private val gate = Object()
    private var thread: Thread? = null

    // ---------------- 初始化与配置 ----------------

    @Synchronized
    fun init(ctx: Context) {
        if (loaded) return
        loaded = true
        val p = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        service = p.getString("service", SERVICE_GITEE) ?: SERVICE_GITEE
        repo = p.getString("repo", "") ?: ""
        token = p.getString("token", "") ?: ""
        apiBase = p.getString("apiBase", "") ?: ""
        secret = p.getString("secret", "") ?: ""
        deviceId = p.getString("deviceId", "") ?: ""
        deviceName = p.getString("deviceName", "") ?: ""
        if (secret.isEmpty()) {
            secret = Secure.newSecret()
            p.edit().putString("secret", secret).apply()
        }
        if (deviceId.isEmpty()) {
            deviceId = Secure.newDeviceId()
            p.edit().putString("deviceId", deviceId).apply()
        }
        if (deviceName.isEmpty()) {
            deviceName = (Build.MODEL ?: "Android").replace("|", " ").take(18)
            p.edit().putString("deviceName", deviceName).apply()
        }
        avatarB64 = AvatarStore.publishB64(ctx)
        loadPeers()
        ensureActivePeer()
        // 旧版本的消息没有好友归属，归给当前好友，升级后历史记录还在
        if (Core.activePeerId.isNotEmpty()) Chat.adoptOrphans(Core.activePeerId)
        // 启动时就把会话密钥算好：否则刚连上那几秒会把正常消息误报成「解密失败」
        refreshChatKeys()
    }

    /** 保证「当前好友」指向一个真实存在的好友。 */
    private fun ensureActivePeer() {
        val list = peers.toList()
        if (list.isEmpty()) {
            if (Core.activePeerId.isNotEmpty()) Core.saveActivePeer("")
            return
        }
        if (list.none { it.deviceId == Core.activePeerId }) {
            Core.saveActivePeer(list.first().deviceId)
            Core.log("当前聊天对象：${list.first().name}")
        }
    }

    /**
     * 切换到某个好友：只切换当前聊天对象、首选会话密钥和默认发送目标；
     * 其他好友的 UDP 链路保持在线，继续接收他们的消息。
     */
    fun activate(deviceId: String) {
        val p = peers.firstOrNull { it.deviceId == deviceId } ?: return
        if (Core.activePeerId == p.deviceId && p.appliedKey.isNotEmpty()) return
        Core.saveActivePeer(p.deviceId)
        p.appliedKey = ""
        refreshChatKeys()
        Core.engine?.syncPeers()
        Core.engine?.setActivePeer(p.deviceId)
        val addrs = p.lastAddrs
        if (addrs.isEmpty()) {
            // 只有这位好友还没有已知地址：清空他的候选，别的好友链路不受影响
            Core.engine?.clearPeerAddrs(p.deviceId)
            Core.tcpChat?.dropBroken()
            Core.tcpChat?.retryNow()
        } else {
            applyAddrs(p, addrs, force = true)
        }
        Chat.touch()
        Core.log("切换到好友「${p.name}」")
        wake()
    }

    fun save(newService: String, newRepo: String, newToken: String, newApiBase: String) {
        service = newService
        repo = newRepo.trim()
        token = newToken.trim()
        apiBase = newApiBase.trim()
        prefs?.edit()
            ?.putString("service", service)
            ?.putString("repo", repo)
            ?.putString("token", token)
            ?.putString("apiBase", apiBase)
            ?.apply()
        publishedKey = FORCE_PUBLISH
        forceSync = true
        wake()
    }

    /** 修改昵称：立刻重写自己的会合文件，好友那头读到后会自动更新显示。 */
    fun saveDeviceName(raw: String) {
        val v = raw.trim().replace("|", " ").take(18)
        if (v.isEmpty() || v == deviceName) return
        deviceName = v
        prefs?.edit()?.putString("deviceName", v)?.apply()
        pendingProfileNotify = true
        publishedKey = FORCE_PUBLISH
        forceSync = true
        wake()
    }

    /** 头像更新：重新读取发布用的头像数据，并立即重新同步给所有好友。 */
    fun refreshAvatar() {
        val ctx = Core.appContext ?: return
        avatarB64 = AvatarStore.publishB64(ctx)
        pendingProfileNotify = true
        publishedKey = FORCE_PUBLISH
        forceSync = true
        wake()
    }

    // ---------------- 资料更新通知 / 对方确认（在线时走 P2P 控制帧） ----------------
    // 控制帧明文以 \u0001 开头，加密后和普通聊天消息一样在 TCP / UDP 上传输；
    // 对方收到后立即拉一次仓库，确认昵称/头像已与通知一致才回 ACK。

    private fun avatarSig(b64: String): String =
        if (b64.isEmpty()) "none"
        else sha256Hex(b64.toByteArray(Charsets.UTF_8)).take(12)

    private fun sendControl(frame: String, peerId: String = Core.activePeerId): Boolean {
        val pid = peerId.ifEmpty { Core.activePeerId }
        // TCP 只连当前聊天好友；给其他好友发控制帧走 UDP 多对端
        val tcp = Core.tcpChat
        if (pid == Core.activePeerId && tcp != null && tcp.send(frame)) return true
        val eng = Core.engine
        if (eng != null && eng.sendControl(frame, pid)) return true
        return false
    }

    private fun peerLabel(peerId: String): String =
        peers.firstOrNull { it.deviceId == peerId }?.name?.ifEmpty { null } ?: peerId.take(8)

    /** 资料发布成功后：把新昵称/头像指纹通知所有在线好友。 */
    private fun notifyProfileNow() {
        val nonce = Secure.newDeviceId()
        val json = JSONObject()
            .put("nonce", nonce)
            .put("name", deviceName)
            .put("av", avatarSig(avatarB64))
        val frame = "\u0001PROFILE|$json"
        var sent = 0
        for (p in peers) {
            if (sendControl(frame, p.deviceId)) sent++
        }
        if (sent > 0) {
            awaitingAckNonce = nonce
            Core.log("已把新的昵称/头像通知 $sent 位在线好友，等待对方确认")
        } else {
            awaitingAckNonce = null
        }
    }

    /**
     * 处理 TCP / UDP 收到的资料控制帧（已解密明文）。返回 true 表示这是控制帧、不应显示成聊天消息。
     */
    fun onProfileControl(plain: String, peerId: String = Core.activePeerId): Boolean {
        if (plain.startsWith("\u0001PROFILE_ACK|")) {
            val nonce = plain.removePrefix("\u0001PROFILE_ACK|").trim()
            if (nonce.isNotEmpty() && nonce == awaitingAckNonce) {
                awaitingAckNonce = null
                Core.log("对方已确认收到新的昵称/头像")
            }
            return true
        }
        if (!plain.startsWith("\u0001PROFILE|")) return false
        val json = try {
            JSONObject(plain.removePrefix("\u0001PROFILE|"))
        } catch (_: Exception) {
            return true
        }
        val nonce = json.optString("nonce").trim()
        val name = json.optString("name").trim().replace("|", " ").take(18)
        val av = json.optString("av").trim().ifEmpty { "none" }
        if (nonce.isEmpty()) return true
        incomingProfiles[peerId] = IncomingProfile(nonce, name, av)
        Core.log("「${peerLabel(peerId)}」更新了昵称/头像，正在读取并确认…")
        syncNow()
        return true
    }

    /** 收到好友资料通知后：读出该好友文件并核对昵称/头像，一致才回 ACK；超时放弃（后续自然同步）。 */
    private fun confirmIncomingProfileIfReady() {
        if (incomingProfiles.isEmpty()) return
        val now = System.currentTimeMillis()
        for (peerId in incomingProfiles.keys.toList()) {
            val want = incomingProfiles[peerId] ?: continue
            val p = peers.firstOrNull { it.deviceId == peerId }
            if (p == null) {
                incomingProfiles.remove(peerId)
                continue
            }
            val match = p.name == want.name && avatarSig(p.avatarB64) == want.av
            if (match) {
                incomingProfiles.remove(peerId)
                if (sendControl("\u0001PROFILE_ACK|${want.nonce}", peerId)) {
                    Core.log("已读取并确认「${p.name}」的新昵称/头像")
                }
            } else if (now - want.at > 8000L) {
                incomingProfiles.remove(peerId)
                Core.log("「${p.name}」资料更新读取超时，稍后会自然同步")
            }
        }
    }

    /** 返回给用户看的配置问题，没问题返回 null。 */
    fun configProblem(): String? {
        if (repo.isBlank()) return "还没填仓库"
        if (!repo.contains("/")) return "仓库要写成「用户名/仓库名」"
        if (token.isBlank()) return "还没填访问令牌"
        if (service == SERVICE_CUSTOM && apiBase.isBlank()) return "选了「自建」但没填服务器地址"
        return null
    }

    // ---------------- 二维码 ----------------

    /** 我的会合码：service|仓库|配对码|设备号|设备名。 */
    fun qrPayload(): String? {
        if (configProblem() != null) return null
        val svc = if (service == SERVICE_CUSTOM) apiBase.trimEnd('/') else service
        val name = try {
            URLEncoder.encode(deviceName, "UTF-8")
        } catch (_: Exception) {
            "phone"
        }
        return "RK2|$svc|$repo|$secret|$deviceId|$name"
    }

    /** 扫到对方会合码：把对方加进列表。返回给用户看的提示。 */
    fun addPeerFromQr(raw: String): String {
        val text = raw.trim()
        if (!text.startsWith("RK2|")) return "这不是本 App 的会合码"
        val p = text.split("|", limit = 6)
        if (p.size < 5) return "会合码不完整，请让对方刷新后再扫"
        val svc = p[1].trim()
        val repoIn = p[2].trim()
        val secretIn = p[3].trim()
        val devIn = p[4].trim()
        val nameIn = try {
            if (p.size > 5 && p[5].isNotEmpty()) URLDecoder.decode(p[5], "UTF-8") else "对方手机"
        } catch (_: Exception) {
            "对方手机"
        }
        if (devIn.isEmpty()) return "会合码缺少设备号"
        if (devIn == deviceId) return "这是你自己的会合码，不用扫"
        if (!repoIn.contains("/")) return "会合码里的仓库地址不对"
        if (secretIn.length < 8) return "会合码里的配对码不对"

        val old = peers.firstOrNull { it.deviceId == devIn }
        if (old != null) {
            if (old.secret == secretIn && old.repo == repoIn) {
                return "已经和「${old.name}」配对了"
            }
            peers.remove(old)
            Core.engine?.removePeer(devIn)
        }
        peers.add(Peer(svc, repoIn, secretIn, devIn, nameIn))
        persistPeers()
        val first = Core.activePeerId.isEmpty()
        ensureActivePeer()
        Core.engine?.syncPeers()
        if (first) {
            Chat.touch()
            Core.engine?.setActivePeer(Core.activePeerId)
        }
        refreshChatKeys()
        Core.log("已配对「$nameIn」：$svc / $repoIn")
        wake()
        return "已添加「$nameIn」。请让对方也扫你一次，两边都扫完才能聊天。"
    }

    // ---------------- 蓝牙面对面配对（LC3） ----------------

    /** 自己的平台标识：自定义平台用 API 地址，其余用 gitee / github。 */
    fun selfServiceTag(): String =
        if (service == SERVICE_CUSTOM) apiBase.trimEnd('/') else service

    private fun platformName(svc: String): String = when {
        svc == SERVICE_GITHUB -> "GitHub"
        svc == SERVICE_GITEE -> "Gitee"
        svc == SERVICE_CUSTOM || svc.startsWith("http") -> "自建 Gitea"
        else -> svc.ifBlank { "未知平台" }
    }

    /**
     * 配对前检查对方资料和自己的同步配置是否可用；可用返回 null，否则返回给用户看的原因。
     * 规则与读仓库时一致：两端必须选同一个同步平台，且自己有可用的仓库 / 令牌。
     */
    fun pairProblem(peerSvc: String, peerRepo: String, peerSecret: String, peerDev: String): String? {
        val ownProblem = configProblem()
        if (ownProblem != null) return "请先在设置里完成同步服务：$ownProblem"
        if (token.isBlank()) return "请先在设置里填写访问令牌"
        if (peerDev.isEmpty()) return "对方的配对资料不完整"
        if (peerDev == deviceId) return "不能和自己的设备配对"
        if (!peerRepo.contains("/")) return "对方的仓库地址不对"
        if (peerSecret.length < 8) return "对方的配对码不完整"
        val svc = peerSvc.trim()
        val peerCustom = svc == SERVICE_CUSTOM || svc.startsWith("http")
        if (peerCustom) {
            if (service != SERVICE_CUSTOM) {
                return "同步平台不一致：你用的是 ${platformName(service)}，对方是自建 Gitea，请两边先选同一个平台"
            }
            if (svc.startsWith("http") && svc.trimEnd('/') != apiBase.trimEnd('/')) {
                return "同步平台不一致：你们用的自建 Gitea 服务器地址不同，请两边填同一个"
            }
        } else if (svc != service) {
            return "同步平台不一致：你用的是 ${platformName(service)}，对方是 ${platformName(svc)}，请两边先选同一个平台"
        }
        return null
    }

    /**
     * 蓝牙配对成功后写入好友：以刚刚握手得到的对方“当前最新资料”为准，
     * 替换同设备号的旧记录（修复旧配对码不一致），刷新会话密钥并立即重新同步。
     */
    @Synchronized
    fun addPairedPeer(
        peerSvc: String,
        peerRepo: String,
        peerSecret: String,
        peerDev: String,
        peerName: String
    ): String? {
        val problem = pairProblem(peerSvc, peerRepo, peerSecret, peerDev)
        if (problem != null) return problem
        val svc = peerSvc.trim()
        val repoClean = peerRepo.trim()
        val secretClean = peerSecret.trim()
        val nameClean = peerName.trim().ifEmpty { "对方手机" }
        val old = peers.firstOrNull { it.deviceId == peerDev }
        if (old != null) {
            peers.remove(old)
            Core.engine?.removePeer(peerDev)
        }
        peers.add(Peer(svc, repoClean, secretClean, peerDev, nameClean))
        persistPeers()
        ensureActivePeer()
        Core.engine?.syncPeers()
        refreshChatKeys()
        // 让本机地址文件和对方仓库的缓存都重新读一遍
        publishedKey = FORCE_PUBLISH
        forceSync = true
        if (Core.activePeerId == peerDev) {
            // 重新配对后旧地址/旧密钥不再可信：只清这一位好友的链路，等会合读到新地址
            Core.engine?.clearPeerAddrs(peerDev)
            Core.engine?.setActivePeer(peerDev)
            Core.tcpChat?.dropBroken()
            Core.tcpChat?.retryNow()
            Chat.touch()
        }
        Core.log("已配对「$nameClean」：$svc / $repoClean")
        wake()
        return null
    }

    fun removePeer(deviceId: String): Boolean {
        val p = peers.firstOrNull { it.deviceId == deviceId } ?: return false
        peers.remove(p)
        persistPeers()
        val wasActive = Core.activePeerId == deviceId
        ensureActivePeer()
        Core.engine?.removePeer(deviceId)
        Core.engine?.syncPeers()
        Core.engine?.setActivePeer(Core.activePeerId)
        refreshChatKeys()
        if (wasActive) {
            Core.tcpChat?.dropBroken()
            Core.tcpChat?.retryNow()
            if (Core.activePeerId.isNotEmpty()) activate(Core.activePeerId)
            Chat.touch()
        }
        Core.log("已删除好友「${p.name}」")
        wake()
        return true
    }

    fun clearPeers() {
        peers.clear()
        persistPeers()
        Core.saveActivePeer("")
        Core.engine?.resetPeers()
        Core.engine?.syncPeers()
        Core.engine?.setActivePeer("")
        Core.tcpChat?.dropBroken()
        refreshChatKeys()
        Chat.touch()
        wake()
    }

    fun peersSnapshot(): List<Peer> = peers.toList()

    fun hasPeers(): Boolean = peers.isNotEmpty()

    // ---------------- 给界面看的文字 ----------------

    fun statusText(): String {
        val problem = configProblem()
        if (problem != null) return "未配置：$problem"
        val svcName = when (service) {
            SERVICE_GITHUB -> "GitHub"
            SERVICE_CUSTOM -> "自建 Gitea"
            else -> "Gitee"
        }
        val sb = StringBuilder()
        sb.append("平台：").append(svcName).append("　仓库：").append(repo).append('\n')
        sb.append("会合：").append(lastResult.ifEmpty { "还没开始" })
        if (lastOkAt > 0) {
            sb.append("（").append((System.currentTimeMillis() - lastOkAt) / 1000).append(" 秒前成功）")
        }
        sb.append('\n')
        sb.append("我的设备号：").append(deviceId)
        return sb.toString()
    }

    // ---------------- 后台轮询 ----------------

    fun start(ctx: Context) {
        init(ctx)
        if (running) return
        running = true
        thread = Thread({ loop() }, "rdv").also {
            it.isDaemon = true
            it.start()
        }
        Core.log("会合通道已启动：每 ${WAIT_IDLE_MS / 1000} 秒看一次仓库")
    }

    fun stop() {
        running = false
        wake()
    }

    /** 用户点了「立即同步」：不用等下一轮，且重新读一次。 */
    fun syncNow() {
        publishedKey = FORCE_PUBLISH
        forceSync = true
        wake()
    }

    private fun wake() {
        synchronized(gate) {
            woke = true
            gate.notifyAll()
        }
    }

    private fun loop() {
        var fails = 0
        // 连续查询轮数：刚断开时查得勤，久等没连上就放慢
        var rounds = 0
        var lastReadAt = 0L
        var wasLinked = false
        while (running) {
            val problem = configProblem()
            if (problem != null) {
                lastResult = "未配置：$problem"
                waitFor(WAIT_IDLE_MS * 2)
                continue
            }

            // 换网检测：本机地址一变，必须马上重新上报，并强制重读对方仓库。
            // 少了这段，对方会一直连我们的旧地址，而我们还以为自己「已连接」不去读。
            val keyNow = Core.localKey()
            val netChanged = keyNow != lastLocalKey
            if (netChanged) {
                lastLocalKey = keyNow
                publishedKey = FORCE_PUBLISH
                forceSync = true
                for (p in peers) {
                    p.lastCommit = null
                    p.appliedKey = ""
                }
                Core.log("网络已变化，重新上报本机地址并强制重读对方仓库")
            }

            val forcedSync = forceSync
            if (forceSync) {
                forceSync = false
                rounds = 0
            }

            val linked = Core.tcpOk || Core.stateOk
            // 刚断开这一下必须完整重读一次，不能吃旧缓存
            if (wasLinked && !linked) {
                for (p in peers) p.lastCommit = null
                Core.log("连接已断开，强制重读对方仓库")
            }
            wasLinked = linked
            // 多对端：不能再因为“当前好友有包”就完全不读仓库，否则其他好友换网后永远拿不到新地址。
            // 已连接时每 30 秒刷新一次所有好友；有好友静默超过 9 秒时 3 秒后立刻重读，尽快自愈。
            // 用户主动点了同步（换昵称/头像等）时即使已连接也马上同步一次。
            val nowLoop = System.currentTimeMillis()
            val anyStale = peers.any { p ->
                val h = Core.engine?.lastHeard(p.deviceId) ?: 0L
                h > 0L && nowLoop - h > 9_000L
            }
            val needRead = netChanged || forcedSync || incomingProfiles.isNotEmpty() ||
                lastReadAt == 0L || nowLoop - lastReadAt >= LINKED_READ_MS ||
                (linked && anyStale && nowLoop - lastReadAt >= 3_000L)
            if (linked && !needRead) {
                rounds = 0
                lastResult = "已连接，暂停同步"
                waitFor(LINK_CHECK_MS)
                continue
            }

            // 地址变了才写一次；连接中也允许写，否则换网后对方永远不知道我们的新地址
            val key = Core.localKey()
            if (key != publishedKey) {
                val err = publishSelf()
                if (err == null) {
                    publishedKey = key
                    lastPublishAt = System.currentTimeMillis()
                    if (pendingProfileNotify) {
                        pendingProfileNotify = false
                        notifyProfileNow()
                    }
                } else {
                    fails++
                    lastResult = "写入失败：$err"
                }
            }

            // 未连接时必须自己查：入站连接会被动态防火墙丢掉，
            // 指望对方连进来是走不通的，只有先读到新地址、自己发包才有回包。
            val readErr = readAllPeers()
            confirmIncomingProfileIfReady()
            lastReadAt = System.currentTimeMillis()
            if (readErr == null) {
                fails = 0
                lastOkAt = System.currentTimeMillis()
                lastResult = if (peers.isEmpty()) "正常（还没有配对对象）" else "正常"
            } else {
                fails++
                lastResult = "读取失败：$readErr"
            }

            // 连接中只是顺手刷新一次，不进入快速轮询节奏
            if (linked) {
                waitFor(LINK_CHECK_MS)
                continue
            }

            rounds++
            val waitMs = when {
                fails > 0 -> minOf(MAX_BACKOFF_MS, WAIT_IDLE_MS * (1 shl minOf(fails, 3)))
                rounds <= FAST_ROUNDS -> IDLE_FAST_MS
                else -> IDLE_SLOW_MS
            }
            waitFor(waitMs)
        }
    }

    /** 分段等待：期间地址一变或用户点了同步就提前醒。 */
    private fun waitFor(totalMs: Long) {
        val until = System.currentTimeMillis() + totalMs
        val startKey = Core.localKey()
        while (running) {
            if (woke) {
                woke = false
                return
            }
            val left = until - System.currentTimeMillis()
            if (left <= 0) return
            synchronized(gate) {
                try {
                    gate.wait(minOf(left, 500L))
                } catch (_: InterruptedException) {
                }
            }
            if (Core.localKey() != startKey) return
        }
    }

    // ---------------- 写自己的地址 ----------------

    private fun publishSelf(): String? {
        val api = gitFor(ownServiceTag(), repo) ?: return "平台设置不完整"
        val addrs = Core.localAddrs().map { it.first }
        // 即使当前没有全局 IPv6 地址也要写一份（addrs 为空）：
        // 否则仓库里会一直是旧配对码加密的旧文件，对方重新配对后仍然解不开，表现为“配对码不一致”。
        val json = JSONObject().apply {
            put("v", 2)
            put("dev", deviceId)
            put("name", deviceName)
            put("port", Core.PORT)
            put("addrs", JSONArray(addrs))
            put("ts", System.currentTimeMillis())
            if (avatarB64.isNotEmpty()) put("avatar", avatarB64)
        }.toString()
        val bytes = Secure.sealFile(secret, json) ?: return "加密失败"
        val path = "rk/$deviceId.json"

        val head = httpGet(api, path, null)
        if (head.error != null && !head.notFound) return head.error
        val err = httpPut(api, path, bytes, head.sha)
        if (err != null) return err
        if (publishedKey != Core.localKey() && addrs.isNotEmpty()) {
            Core.log("已把本机地址写进仓库：" + addrs.first())
        }
        return null
    }

    private fun ownServiceTag(): String =
        if (service == SERVICE_CUSTOM) apiBase.trimEnd('/') else service

    // ---------------- 读对方的地址 ----------------

    private fun readAllPeers(): String? {
        var lastErr: String? = null
        for (p in peers) {
            if (!running) break
            val api = gitFor(p.service, p.repo)
            if (api == null) {
                p.lastError = "平台和你不一样（${p.service}），请两边选同一个"
                continue
            }
            val path = "rk/${p.deviceId}.json"
            // 先查对方文件最新一次提交的 commit 哈希：与本地记录相同 → 文件没变，什么都不用下载
            val commit = httpLatestCommit(api, path)
            if (commit.sha != null && commit.sha == p.lastCommit) {
                p.lastSeen = System.currentTimeMillis()
                continue
            }
            val f = httpGet(api, path, null)
            if (f.notModified) {
                p.lastSeen = System.currentTimeMillis()
                continue
            }
            if (f.notFound) {
                p.lastCommit = null
                val msg = "对方还没保存设置（仓库里没有对方的地址文件）"
                if (p.lastError != msg) Core.log("「${p.name}」：$msg")
                p.lastError = msg
                continue
            }
            if (f.error != null) {
                p.lastError = f.error
                lastErr = p.lastError
                continue
            }
            // commit 接口不可用（或该路径还没有提交）时，用 contents 返回的文件 sha 兜底判断
            if (commit.sha == null && commit.error == null) {
                val fileSha = f.sha.orEmpty()
                if (fileSha.isNotEmpty() && fileSha == p.lastCommit) {
                    p.lastSeen = System.currentTimeMillis()
                    continue
                }
            }
            // commit 哈希变了（或接口不可用）：此时才下载完整文件并解密
            val bytes = fetchFull(api, f)
            if (bytes == null || bytes.isEmpty()) {
                p.lastError = "读取对方文件失败，稍后重试"
                lastErr = p.lastError
                continue
            }
            // 本地记录：优先用 commit 哈希；接口不可用时退回文件 sha / 本地 SHA-256
            val digest = commit.sha ?: f.sha ?: sha256Hex(bytes)
            val plain = Secure.openFile(p.secret, bytes)
            if (plain == null) {
                p.lastCommit = null
                p.lastError = "配对资料不一致，点「重新配对」修复"
                Core.log("「${p.name}」的会合文件解不开（配对资料不一致），已清掉缓存，稍后重新完整读取")
                continue
            }
            val obj = try {
                JSONObject(plain)
            } catch (_: Exception) {
                p.lastCommit = null
                p.lastError = "对方文件内容损坏"
                continue
            }
            p.lastCommit = digest
            // 对方改了昵称：跟着更新本地记录，抽屉 / 聊天标题 / 好友列表自动刷新
            var persistNeeded = false
            val remoteName = obj.optString("name", "").trim().replace("|", " ").take(18)
            if (remoteName.isNotEmpty() && remoteName != p.name) {
                p.name = remoteName
                persistNeeded = true
                Core.log("「$remoteName」更新了昵称")
            }
            // 对方换了头像：更新内存里的头像数据并写入本地缓存，界面轮询到后自动刷新
            val remoteAvatar = obj.optString("avatar", "").trim()
            if (remoteAvatar != p.avatarB64) {
                p.avatarB64 = remoteAvatar
                persistNeeded = true
            }
            if (persistNeeded) persistPeers()
            val arr = obj.optJSONArray("addrs")
            val addrs = ArrayList<String>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val a = arr.optString(i, "").trim()
                    if (a.isNotEmpty()) addrs.add(a)
                }
            }
            p.lastAddrs = addrs
            p.lastSeen = System.currentTimeMillis()
            p.lastError = if (addrs.isEmpty()) "对方当前没有可用地址" else ""
            if (addrs.isNotEmpty()) applyAddrs(p, addrs)
        }
        return lastErr
    }

    /** 读到新地址：给这位好友更新 UDP 候选地址，其他好友的链路不受影响。 */
    private fun applyAddrs(p: Peer, addrs: List<String>, force: Boolean = false) {
        if (addrs.isEmpty()) return
        val key = addrs.joinToString(",")
        if (!force && key == p.appliedKey) return
        p.appliedKey = key
        p.lastError = ""
        persistPeers()
        Core.log("会合读到「${p.name}」的地址：" + addrs.joinToString(", "))
        // 用新地址整组替换这位好友的旧候选，避免继续朝历史旧地址连
        Core.engine?.syncPeers()
        Core.engine?.updatePeerAddrs(p.deviceId, addrs)
        if (p.deviceId == Core.activePeerId) {
            Core.tcpChat?.reconnectIfStale(addrs)
            Core.tcpChat?.retryNow()
        }
    }

    /** 手动粘贴当前聊天好友的地址：更新候选并立刻探测。 */
    fun setManualAddrs(raw: List<String>): String? {
        val p = peers.firstOrNull { it.deviceId == Core.activePeerId }
            ?: return "先添加好友，再填对方地址"
        val addrs = raw.map { it.trim() }.filter { it.isNotEmpty() }
        if (addrs.isEmpty()) return "先填对方地址"
        p.lastAddrs = addrs
        p.appliedKey = addrs.joinToString(",")
        persistPeers()
        Core.engine?.syncPeers()
        Core.engine?.setActivePeer(p.deviceId)
        Core.engine?.updatePeerAddrs(p.deviceId, addrs)
        Core.tcpChat?.reconnectIfStale(addrs)
        Core.tcpChat?.retryNow()
        wake()
        return null
    }

    // ---------------- 会话密钥 ----------------

    @Synchronized
    private fun refreshChatKeys() {
        val list = peers.toList()
        val materials = LinkedHashMap<String, String>()
        for (p in list) materials[p.deviceId] = Secure.chatSecret(secret, p.secret)
        // 多对端：全部好友的密钥都注册进去；当前聊天好友作为首选密钥
        Secure.updatePeerKeys(materials, Core.activePeerId)
    }

    // ---------------- 仓库 API ----------------

    private class GitApi(
        val kind: String,
        val repo: String,
        val token: String,
        val base: String
    ) {
        fun url(path: String): String = "$base/repos/$repo/contents/$path"
    }

    private class Fetched(
        val bytes: ByteArray?,
        val sha: String?,
        val etag: String?,
        val notModified: Boolean,
        val notFound: Boolean,
        val error: String?,
        /** 完整原文件下载地址（contents 接口的 content 可能被截短时用） */
        val downloadUrl: String? = null,
        /** 文件真实大小；-1 表示平台没返回 */
        val size: Long = -1L
    )

    /** 把「服务 + 仓库」变成可用的接口对象；平台不一致返回 null。 */
    private fun gitFor(peerService: String, repoPath: String): GitApi? {
        if (token.isBlank()) return null
        if (repoPath.isBlank() || !repoPath.contains("/")) return null
        val svc = peerService.trim()
        val custom = svc == SERVICE_CUSTOM || svc.startsWith("http")
        if (custom) {
            if (service != SERVICE_CUSTOM) return null
        } else if (service != svc) {
            return null
        }
        val base = when {
            svc == SERVICE_GITEE -> "https://gitee.com/api/v5"
            svc == SERVICE_GITHUB -> "https://api.github.com"
            svc.startsWith("http") -> svc.trimEnd('/') + "/api/v1"
            else -> apiBase.trimEnd('/') + "/api/v1"
        }
        val kind = if (svc == SERVICE_GITEE) "gitee" else "github"
        return GitApi(kind, repoPath, token, base)
    }

    private class CommitInfo(val sha: String?, val error: String?)

    /**
     * 查某个文件最近一次提交（commit）的哈希。
     * 返回 sha=null 且 error=null 表示该路径还没有任何提交（文件不存在）。
     */
    private fun httpLatestCommit(api: GitApi, path: String): CommitInfo {
        var conn: HttpURLConnection? = null
        try {
            val encodedPath = URLEncoder.encode(path, "UTF-8")
            val url = if (api.kind == "gitee") {
                api.base + "/repos/" + api.repo + "/commits?path=" + encodedPath +
                    "&per_page=1&access_token=" + URLEncoder.encode(api.token, "UTF-8")
            } else {
                api.base + "/repos/" + api.repo + "/commits?path=" + encodedPath + "&per_page=1"
            }
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 12000
                requestMethod = "GET"
                setRequestProperty("User-Agent", "RoamKeep-Android")
                setRequestProperty("Accept", "application/json")
            }
            if (api.kind != "gitee") {
                conn.setRequestProperty("Authorization", "Bearer ${api.token}")
                conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            }
            val code = conn.responseCode
            if (code != 200) return CommitInfo(null, "HTTP $code")
            val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val arr = try {
                JSONArray(text)
            } catch (_: Exception) {
                return CommitInfo(null, "commit 列表格式不对")
            }
            if (arr.length() == 0) return CommitInfo(null, null)
            val sha = arr.optJSONObject(0)?.optString("sha", "").orEmpty()
            return CommitInfo(sha.ifEmpty { null }, null)
        } catch (e: Exception) {
            return CommitInfo(null, "网络问题：${e.message ?: e.javaClass.simpleName}")
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    private fun httpGet(api: GitApi, path: String, etag: String?): Fetched {
        var conn: HttpURLConnection? = null
        try {
            val url = if (api.kind == "gitee") {
                api.url(path) + "?access_token=" + URLEncoder.encode(api.token, "UTF-8")
            } else {
                api.url(path)
            }
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 12000
                requestMethod = "GET"
                setRequestProperty("User-Agent", "RoamKeep-Android")
                setRequestProperty("Accept", "application/json")
            }
            if (api.kind != "gitee") {
                conn.setRequestProperty("Authorization", "Bearer ${api.token}")
                conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            }
            if (!etag.isNullOrEmpty()) conn.setRequestProperty("If-None-Match", etag)
            val code = conn.responseCode
            if (code == 304) return Fetched(null, null, etag, true, false, null)
            if (code == 404) return Fetched(null, null, null, false, true, null)
            if (code != 200) {
                return Fetched(null, null, null, false, false, describe(code, conn))
            }
            val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            // Gitee 对「文件还不存在」的路径返回 200 + []（空目录），而不是 404，
            // 这里统一当成不存在处理，否则会被当成文件内容去解析。
            val obj = try {
                JSONObject(text)
            } catch (_: Exception) {
                return Fetched(null, null, null, false, true, null)
            }
            // sha 是 Git 对文件内容算出的哈希：文件一变它就变，用它先判断“要不要重新读”。
            val sha = obj.optString("sha", "").ifEmpty { null }
            val content = obj.optString("content", "")
            val bytes = if (content.isEmpty()) {
                ByteArray(0)
            } else {
                try {
                    Base64.decode(content.replace("\n", "").replace("\r", ""), Base64.DEFAULT)
                } catch (_: Exception) {
                    ByteArray(0)
                }
            }
            // 注意：Gitee 的 contents 接口会把 base64 的 content 截短，这里只把它当“元数据 + 小文件”用；
            // 真要读内容时由 fetchFull() 根据大小决定是否改用 download_url 拉完整原文件。
            val declaredSize = obj.optLong("size", -1L)
            val downloadUrl = obj.optString("download_url", "").ifEmpty { null }
            return Fetched(bytes, sha, conn.getHeaderField("ETag"), false, false, null, downloadUrl, declaredSize)
        } catch (e: Exception) {
            return Fetched(null, null, null, false, false, "网络问题：${e.message ?: e.javaClass.simpleName}")
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    /** 取完整文件：contents 返回的 content 长度和真实大小一致就直接用，否则按 download_url 下原文件。 */
    private fun fetchFull(api: GitApi, f: Fetched): ByteArray? {
        val b = f.bytes
        if (b != null && b.isNotEmpty() && (f.size < 0L || b.size.toLong() == f.size)) return b
        val url = f.downloadUrl ?: return b?.takeIf { it.isNotEmpty() }
        val raw = httpGetRaw(api, url)
        return raw ?: b?.takeIf { it.isNotEmpty() }
    }

    /** 通过 download_url 下载完整原文件（Gitee 的 contents 接口会截断 base64 内容）。 */
    private fun httpGetRaw(api: GitApi, downloadUrl: String): ByteArray? {
        var conn: HttpURLConnection? = null
        try {
            // Gitee 公开仓库的 raw 地址不需要令牌；GitHub 的 raw 地址带上令牌以支持私有仓库
            val url = if (api.kind == "gitee") downloadUrl else downloadUrl
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 12000
                requestMethod = "GET"
                setRequestProperty("User-Agent", "RoamKeep-Android")
                if (api.kind != "gitee") {
                    setRequestProperty("Authorization", "Bearer ${api.token}")
                }
            }
            val code = conn.responseCode
            if (code !in 200..299) return null
            return conn.inputStream.use { it.readBytes() }
        } catch (_: Exception) {
            return null
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    private fun httpPut(api: GitApi, path: String, bytes: ByteArray, sha: String?): String? {
        var conn: HttpURLConnection? = null
        try {
            val body = JSONObject().apply {
                put("message", "roamkeep $deviceName")
                put("content", Base64.encodeToString(bytes, Base64.NO_WRAP))
                if (!sha.isNullOrEmpty()) put("sha", sha)
                if (api.kind == "gitee") put("access_token", api.token)
            }.toString()
            val url = if (api.kind == "gitee") {
                api.url(path) + "?access_token=" + URLEncoder.encode(api.token, "UTF-8")
            } else {
                api.url(path)
            }
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 12000
                // Gitee 新建文件必须用 POST，只有更新已存在的文件才用 PUT；
                // GitHub 两种情况都用 PUT。
                requestMethod = if (api.kind == "gitee" && sha.isNullOrEmpty()) "POST" else "PUT"
                doOutput = true
                setRequestProperty("User-Agent", "RoamKeep-Android")
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
            }
            if (api.kind != "gitee") {
                conn.setRequestProperty("Authorization", "Bearer ${api.token}")
                conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            }
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code in 200..299) return null
            return describe(code, conn)
        } catch (e: Exception) {
            return "网络问题：${e.message ?: e.javaClass.simpleName}"
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    private fun describe(code: Int, conn: HttpURLConnection): String {
        val detail = try {
            conn.errorStream?.bufferedReader()?.use { it.readText() }?.take(120).orEmpty()
        } catch (_: Exception) {
            ""
        }
        val head = when (code) {
            401 -> "令牌无效或已过期"
            403 -> "被拒绝（可能是限额或没有权限）"
            404 -> "仓库不存在或不是公开仓库"
            409 -> "仓库内容冲突，稍后自动重试"
            422 -> "写入被拒绝（仓库可能不是公开的）"
            else -> "HTTP $code"
        }
        return if (detail.isEmpty()) head else "$head $detail"
    }

    /** 文件内容 SHA-256（十六进制），用来检测对方的地址文件是否变化。 */
    private fun sha256Hex(data: ByteArray): String {
        return try {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            val out = md.digest(data)
            val sb = StringBuilder(out.size * 2)
            for (b in out) sb.append("%02x".format(b.toInt() and 0xFF))
            sb.toString()
        } catch (_: Exception) {
            ""
        }
    }

    // ---------------- 本地存储 ----------------

    private fun persistPeers() {
        val arr = JSONArray()
        for (p in peers) arr.put(p.toJson())
        prefs?.edit()?.putString("peers", arr.toString())?.apply()
    }

    private fun loadPeers() {
        val raw = prefs?.getString("peers", "") ?: ""
        if (raw.isBlank()) return
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val p = Peer.fromJson(o)
                if (p.deviceId.isEmpty() || p.repo.isEmpty()) continue
                if (p.deviceId == deviceId) continue
                peers.add(p)
            }
        } catch (_: Exception) {
        }
    }
}