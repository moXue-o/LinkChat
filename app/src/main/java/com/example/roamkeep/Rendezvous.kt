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
    val name: String
) {
    @Volatile var lastSeen = 0L
    @Volatile var lastAddrs: List<String> = emptyList()
    @Volatile var lastError = ""
    @Volatile var etag: String? = null
    @Volatile var appliedKey = ""

    fun toJson(): JSONObject = JSONObject().apply {
        put("service", service)
        put("repo", repo)
        put("secret", secret)
        put("deviceId", deviceId)
        put("name", name)
    }

    companion object {
        fun fromJson(o: JSONObject): Peer = Peer(
            o.optString("service"),
            o.optString("repo"),
            o.optString("secret"),
            o.optString("deviceId"),
            o.optString("name")
        )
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

    @Volatile private var running = false
    @Volatile private var woke = false
    @Volatile private var forceSync = false
    @Volatile private var publishedKey = ""
    @Volatile private var lastPublishAt = 0L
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
     * 切换到某个好友：连接目标和会话密钥都换成他的。
     * 新好友还没有已知地址时，先清掉上一位好友的地址，避免消息发错人。
     */
    fun activate(deviceId: String) {
        val p = peers.firstOrNull { it.deviceId == deviceId } ?: return
        if (Core.activePeerId == p.deviceId && p.appliedKey.isNotEmpty()) return
        Core.saveActivePeer(p.deviceId)
        p.appliedKey = ""
        refreshChatKeys()
        val addrs = p.lastAddrs
        if (addrs.isEmpty()) {
            Core.engine?.resetPeers()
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
        publishedKey = ""
        wake()
    }

    /** 修改昵称：别人扫码时看到的名字。 */
    fun saveDeviceName(raw: String) {
        val v = raw.trim().replace("|", " ").take(18)
        if (v.isEmpty() || v == deviceName) return
        deviceName = v
        prefs?.edit()?.putString("deviceName", v)?.apply()
        publishedKey = ""
        wake()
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
        }
        peers.add(Peer(svc, repoIn, secretIn, devIn, nameIn))
        persistPeers()
        val first = Core.activePeerId.isEmpty()
        ensureActivePeer()
        if (first) {
            Chat.touch()
            Core.engine?.resetPeers()
        }
        refreshChatKeys()
        Core.log("已配对「$nameIn」：$svc / $repoIn")
        wake()
        return "已添加「$nameIn」。请让对方也扫你一次，两边都扫完才能聊天。"
    }

    fun removePeer(deviceId: String): Boolean {
        val p = peers.firstOrNull { it.deviceId == deviceId } ?: return false
        peers.remove(p)
        persistPeers()
        val wasActive = Core.activePeerId == deviceId
        ensureActivePeer()
        refreshChatKeys()
        if (wasActive) {
            Core.engine?.resetPeers()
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
        publishedKey = ""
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
                publishedKey = ""
                forceSync = true
                for (p in peers) {
                    p.etag = null
                    p.appliedKey = ""
                }
                Core.log("网络已变化，重新上报本机地址并强制重读对方仓库")
            }

            if (forceSync) {
                forceSync = false
                rounds = 0
            }

            val linked = Core.tcpOk || Core.stateOk
            // 刚断开这一下必须完整重读一次，不能吃旧缓存
            if (wasLinked && !linked) {
                for (p in peers) p.etag = null
                Core.log("连接已断开，强制重读对方仓库")
            }
            wasLinked = linked
            // 链路确实还在收包就不用读；只是「标志还亮着」但已经 15 秒没收到东西，
            // 才每 30 秒去仓库确认一次，避免僵死连接把地址刷新堵死。
            val heardRecently = Core.lastHeardAt > 0 &&
                System.currentTimeMillis() - Core.lastHeardAt < 15_000L
            if (linked && !netChanged && (heardRecently ||
                    System.currentTimeMillis() - lastReadAt < LINKED_READ_MS)
            ) {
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
                } else {
                    fails++
                    lastResult = "写入失败：$err"
                }
            }

            // 未连接时必须自己查：入站连接会被动态防火墙丢掉，
            // 指望对方连进来是走不通的，只有先读到新地址、自己发包才有回包。
            val readErr = readAllPeers()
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
        if (addrs.isEmpty()) return "本机没有全局 IPv6 地址（当前网络不支持 IPv6）"
        val json = JSONObject().apply {
            put("v", 2)
            put("dev", deviceId)
            put("name", deviceName)
            put("port", Core.PORT)
            put("addrs", JSONArray(addrs))
            put("ts", System.currentTimeMillis())
        }.toString()
        val bytes = Secure.sealFile(secret, json) ?: return "加密失败"
        val path = "rk/$deviceId.json"

        val head = httpGet(api, path, null)
        if (head.error != null && !head.notFound) return head.error
        val err = httpPut(api, path, bytes, head.sha)
        if (err != null) return err
        if (publishedKey != Core.localKey()) {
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
            val f = httpGet(api, "rk/${p.deviceId}.json", p.etag)
            if (f.notModified) {
                p.lastSeen = System.currentTimeMillis()
                p.lastError = ""
                continue
            }
            if (f.notFound) {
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
            val bytes = f.bytes
            if (bytes == null || bytes.isEmpty()) {
                p.lastError = "对方文件是空的"
                continue
            }
            // ETag 必须等「解密 + 解析」都成功后再记，否则一次失败会把错误内容永久缓存住
            val plain = Secure.openFile(p.secret, bytes)
            if (plain == null) {
                // 解不开就清掉缓存标记：否则下一轮带旧 ETag 拿到 304，
                // 永远不再重新取文件，对方换了地址也读不到（表现为一直连旧地址）。
                p.etag = null
                p.lastError = "解密失败（两边配对码不一致，请重新互扫）"
                Core.log("「${p.name}」的会合文件解不开，已清掉缓存，稍后重新完整读取")
                continue
            }
            val obj = try {
                JSONObject(plain)
            } catch (_: Exception) {
                p.etag = null
                p.lastError = "对方文件内容损坏"
                continue
            }
            val arr = obj.optJSONArray("addrs")
            val addrs = ArrayList<String>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val a = arr.optString(i, "").trim()
                    if (a.isNotEmpty()) addrs.add(a)
                }
            }
            p.lastAddrs = addrs
            f.etag?.let { p.etag = it }
            p.lastSeen = System.currentTimeMillis()
            p.lastError = if (addrs.isEmpty()) "对方当前没有可用地址" else ""
            if (addrs.isNotEmpty()) applyAddrs(p, addrs)
        }
        return lastErr
    }

    /** 读到新地址：只有在聊这位好友时才切连接，别的人只记下来备用。 */
    private fun applyAddrs(p: Peer, addrs: List<String>, force: Boolean = false) {
        if (addrs.isEmpty()) return
        if (p.deviceId != Core.activePeerId) return
        val key = addrs.joinToString(",")
        if (!force && key == p.appliedKey) return
        val engine = Core.engine ?: return
        p.appliedKey = key
        p.lastError = ""
        Core.log("会合读到「${p.name}」的新地址：" + addrs.joinToString(", "))
        // 用新地址整组替换旧候选，避免继续朝历史旧地址连
        engine.setPeers(addrs)
        Core.tcpChat?.reconnectIfStale(addrs)
        Core.tcpChat?.retryNow()
        refreshChatKeys()
    }

    // ---------------- 会话密钥 ----------------

    @Synchronized
    private fun refreshChatKeys() {
        val list = peers.toList()
        val all = list.map { Secure.chatSecret(secret, it.secret) }
        // 当前和谁聊，就先用谁的密钥；切换好友后必须立刻生效
        val active = list.firstOrNull { it.deviceId == Core.activePeerId }
        val preferred = active?.let { Secure.chatSecret(secret, it.secret) }
            ?: all.firstOrNull()
        Secure.updateChatKeys(all, preferred)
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
        val error: String?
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
            return Fetched(bytes, sha, conn.getHeaderField("ETag"), false, false, null)
        } catch (e: Exception) {
            return Fetched(null, null, null, false, false, "网络问题：${e.message ?: e.javaClass.simpleName}")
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