package com.example.roamkeep

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/** 消息种类：纯文字 / 图片 / 其他文件。 */
const val KIND_TEXT = "text"
const val KIND_IMAGE = "image"
const val KIND_FILE = "file"

/** 一条聊天消息。peerId 指明它属于哪位好友。 */
data class ChatMsg(
    val id: Long,
    val mine: Boolean,
    val text: String,
    val via: String,
    val at: Long,
    val ok: Boolean = true,
    val peerId: String = "",
    val kind: String = KIND_TEXT,
    /** 图片/文件的原始文件名 */
    val name: String = "",
    /** 本机上的实际路径 */
    val path: String = "",
    val size: Long = 0L,
    /** 传输中的状态，例如「发送中 40%」；空表示已完成 */
    val state: String = ""
)

/**
 * 聊天消息的收发与暂存。
 *
 * 发送顺序：TCP 直连在就用 TCP，否则走 UDP 漫游通道；两条通道收到的消息都进同一个列表。
 * 图片和文件只走 TCP（UDP 单包太小），见 FileTransfer。
 * 消息会存到应用私有目录，重启后自动恢复。
 */
object Chat {

    private const val MAX = 300
    private const val FILE = "chat.json"
    private val list = ArrayList<ChatMsg>()
    private val ids = AtomicLong(System.currentTimeMillis())

    /** 每新增一条消息自增，界面据此判断是否需要重绘。 */
    @Volatile var version = 0
        private set

    private var restored = false

    // ---------------- 本地保存 ----------------

    fun restore() {
        if (restored) return
        restored = true
        val ctx = Core.appContext ?: return
        val f = File(ctx.filesDir, FILE)
        if (!f.exists()) return
        try {
            val arr = JSONArray(f.readText())
            synchronized(list) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optLong("id", 0L).takeIf { it > 0L } ?: ids.incrementAndGet()
                    list.add(
                        ChatMsg(
                            id = id,
                            mine = o.optBoolean("mine"),
                            text = o.optString("text"),
                            via = o.optString("via", "TCP"),
                            at = o.optLong("at"),
                            ok = o.optBoolean("ok", true),
                            peerId = o.optString("peer", ""),
                            kind = o.optString("kind", KIND_TEXT),
                            name = o.optString("name", ""),
                            path = o.optString("path", ""),
                            size = o.optLong("size", 0L),
                            state = o.optString("state", "")
                        )
                    )
                }
                while (list.size > MAX) list.removeAt(0)
            }
            version++
        } catch (_: Exception) {
        }
    }

    private fun persist() {
        val ctx = Core.appContext ?: return
        val arr = JSONArray()
        synchronized(list) {
            for (m in list) {
                arr.put(JSONObject().apply {
                    put("id", m.id)
                    put("mine", m.mine)
                    put("text", m.text)
                    put("via", m.via)
                    put("at", m.at)
                    put("ok", m.ok)
                    put("peer", m.peerId)
                    put("kind", m.kind)
                    put("name", m.name)
                    put("path", m.path)
                    put("size", m.size)
                    put("state", m.state)
                })
            }
        }
        val text = arr.toString()
        Thread({
            try {
                File(ctx.filesDir, FILE).writeText(text)
            } catch (_: Exception) {
            }
        }, "chat-save").start()
    }

    // ---------------- 收发 ----------------

    fun add(
        mine: Boolean,
        text: String,
        via: String,
        ok: Boolean = true,
        peerId: String = Core.activePeerId
    ) {
        addMsg(
            ChatMsg(
                id = ids.incrementAndGet(),
                mine = mine,
                text = text,
                via = via,
                at = System.currentTimeMillis(),
                ok = ok,
                peerId = peerId
            )
        )
    }

    /** 图片/文件消息：先落一条「传输中」，进度靠 setFileState 更新。返回消息 id。 */
    fun addFile(
        mine: Boolean,
        kind: String,
        name: String,
        path: String,
        size: Long,
        state: String = "",
        via: String = "TCP",
        peerId: String = Core.activePeerId
    ): Long {
        val label = if (kind == KIND_IMAGE) "图片" else name.ifEmpty { "文件" }
        val m = ChatMsg(
            id = ids.incrementAndGet(),
            mine = mine,
            text = if (mine) "发送了$label" else "收到$label",
            via = via,
            at = System.currentTimeMillis(),
            ok = true,
            peerId = peerId,
            kind = kind,
            name = name,
            path = path,
            size = size,
            state = state
        )
        addMsg(m)
        return m.id
    }

    private fun addMsg(m: ChatMsg) {
        synchronized(list) {
            list.add(m)
            while (list.size > MAX) list.removeAt(0)
        }
        version++
        persist()
        if (!m.mine && shouldNotify()) notifyIncoming(m.text, m.peerId)
    }

    /**
     * 什么时候该发通知：界面在后台，或者虽然停在前台但屏幕已熄灭/已锁屏。
     * 后者以前会漏通知（App 停在聊天页直接按电源键锁屏的情况）。
     */
    private fun shouldNotify(): Boolean {
        // 界面进程每 2 秒上报一次“在前台”心跳；心跳停了（被杀/崩溃）也按不在前台处理
        val uiForeground = Core.appForeground &&
            System.currentTimeMillis() - Core.uiForegroundAt < 6000L
        if (!uiForeground) return true
        return try {
            val ctx = Core.appContext ?: return false
            val km = ctx.getSystemService(android.content.Context.KEYGUARD_SERVICE)
                as? android.app.KeyguardManager
            if (km?.isKeyguardLocked == true) return true
            val pm = ctx.getSystemService(android.content.Context.POWER_SERVICE)
                as? android.os.PowerManager
            pm != null && !pm.isInteractive
        } catch (_: Throwable) {
            false
        }
    }

    /** 更新传输进度或结果；save=false 时只在内存里改，避免频繁写盘。 */
    fun setFileState(id: Long, state: String, ok: Boolean? = null, save: Boolean = true) {
        synchronized(list) {
            val idx = list.indexOfFirst { it.id == id }
            if (idx < 0) return
            val old = list[idx]
            list[idx] = old.copy(state = state, ok = ok ?: old.ok)
        }
        version++
        if (save) persist()
    }

    /** 当前好友的消息。切好友后界面只看得到这一段对话。 */
    fun snapshot(): List<ChatMsg> {
        val peer = Core.activePeerId
        return synchronized(list) { list.filter { it.peerId == peer } }
    }

    /** 某位好友最后一条消息，抽屉里显示预览和用。 */
    fun lastOf(peerId: String): ChatMsg? =
        synchronized(list) { list.lastOrNull { it.peerId == peerId } }

    /** 切换好友后通知界面重绘（消息条数可能一样，但内容全变了）。 */
    fun touch() {
        version++
    }

    /** 旧版本的消息没有所属好友：认领给当前好友，避免升级后历史记录消失。 */
    fun adoptOrphans(peerId: String) {
        if (peerId.isEmpty()) return
        var changed = false
        synchronized(list) {
            for (i in list.indices) {
                val m = list[i]
                if (m.peerId.isEmpty()) {
                    list[i] = m.copy(peerId = peerId)
                    changed = true
                }
            }
        }
        if (changed) {
            version++
            persist()
        }
    }

    /** 后台收到消息：弹一条可回复的通知（按实际发送好友显示名字与快捷回复目标）。 */
    fun notifyIncoming(text: String, peerId: String = Core.activePeerId) {
        val ctx = Core.appContext ?: return
        val peer = Rendezvous.peersSnapshot().firstOrNull { it.deviceId == peerId }
        Notifier.incoming(ctx, peer?.name ?: "好友", text, peerId)
    }

    fun clear() {
        synchronized(list) { list.clear() }
        version++
        persist()
    }

    /** 返回 null 表示已发出，否则返回给用户看的失败原因。peerId 为空时发给当前聊天好友。 */
    fun send(raw: String, peerId: String = Core.activePeerId): String? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val pid = peerId.ifEmpty { Core.activePeerId }
        if (!Secure.hasKeyFor(pid)) {
            return "还没配对：先和对方互扫会合码，消息才会加密发出"
        }

        // TCP 直连只服务当前聊天好友；给其他好友发（比如通知栏快捷回复）走 UDP 多对端
        val link = Core.tcpChat
        if (pid == Core.activePeerId && link != null && link.connected) {
            if (link.send(text)) {
                add(true, text, "TCP", true, pid)
                return null
            }
            // TCP 这条连接其实已经死了：断开它，改走 UDP，别让消息卡死在这里
            link.dropBroken()
            val engine = Core.engine
            if (engine != null && engine.hasPeer(pid)) {
                val ok = engine.sendMessage(text, pid)
                add(true, text, "UDP", ok, pid)
                return if (ok) null else "发送失败：TCP 已断，UDP 也没能发出"
            }
            add(true, text, "TCP", false, pid)
            return "TCP 连接已断开，正在重连，请稍后再发"
        }

        val engine = Core.engine ?: return "服务还没就绪，请稍候再试"
        if (!engine.hasPeer(pid)) return "还没连上对方：先粘贴对方地址，再点「开始连接」"
        val ok = engine.sendMessage(text, pid)
        add(true, text, "UDP", ok, pid)
        return if (ok) null else "发送失败（地址无效或消息过长）"
    }
}