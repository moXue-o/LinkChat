package com.example.roamkeep.ui.state

import com.example.roamkeep.ChatMsg
import com.example.roamkeep.KIND_TEXT
import org.json.JSONArray
import org.json.JSONObject

/*
 * UI 进程 ↔ 后台 :net 进程之间传递的数据结构（JSON 序列化/反序列化）。
 * 现有 UiModels 里的 data class 继续复用，这里只负责转成能在 Binder 上传的 JSON。
 */

/** 设置页从后台拿到的快照（含“保活自检”信息）。 */
data class SettingsUiData(
    val ready: Boolean = false,
    val deviceName: String = "",
    val repo: String = "",
    val token: String = "",
    val apiBase: String = "",
    val service: String = "gitee",
    val peers: List<SettingsPeerData> = emptyList(),
    val configProblem: String = "",
    val rdvStatus: String = "",
    val shizukuText: String = "",
    val notifyOn: Boolean = false,
    val guardOn: Boolean = true,
    val hideTaskOn: Boolean = false,
    val keepDetail: String = "",
    val serviceAlive: Boolean = false,
    val lastHeardAgo: String = "",
    val activePeerId: String = ""
)

data class SettingsPeerData(
    val deviceId: String,
    val name: String,
    val repo: String,
    val stateText: String
)

/** 交友页好友列表的一行（后台计算真实状态）。 */
data class FriendUi(
    val deviceId: String,
    val name: String,
    val repo: String,
    val status: String,
    val bad: Boolean,
    val avatar: String = "",
    /** 多对端：这位好友当前是否在线 */
    val online: Boolean = false,
    /** 对方使用的会合同步平台（gitee / github / custom / 自建 URL） */
    val service: String = "",
    /** 对方最近一次对端地址（带端口或主机名） */
    val addr: String = "",
    /** 最近一次收到该好友的包距今多久（如“5 秒前”） */
    val lastHeardAgo: String = ""
)

/** 交友配对需要的本机当前配置。 */
data class PairInfo(
    val deviceId: String = "",
    val deviceName: String = "",
    val serviceTag: String = "gitee",
    val repo: String = "",
    val secret: String = "",
    val configProblem: String = ""
)

// ---------------- 状态色调 / 消息 ----------------

fun StatusTone.toWire(): String = name

fun toneOf(s: String?): StatusTone = try {
    StatusTone.valueOf(s ?: "")
} catch (_: Exception) {
    StatusTone.IDLE
}

fun ChatMsg.toWire(): JSONObject = JSONObject().apply {
    put("id", id)
    put("mine", mine)
    put("text", text)
    put("via", via)
    put("at", at)
    put("ok", ok)
    put("peer", peerId)
    put("kind", kind)
    put("name", name)
    put("path", path)
    put("size", size)
    put("state", state)
}

fun chatMsgOf(o: JSONObject): ChatMsg = ChatMsg(
    id = o.optLong("id"),
    mine = o.optBoolean("mine"),
    text = o.optString("text"),
    via = o.optString("via"),
    at = o.optLong("at"),
    ok = o.optBoolean("ok", true),
    peerId = o.optString("peer"),
    kind = o.optString("kind", KIND_TEXT),
    name = o.optString("name"),
    path = o.optString("path"),
    size = o.optLong("size"),
    state = o.optString("state")
)

// ---------------- ChatUi ----------------

fun ChatUi.toWire(): String {
    // Binder 单次事务上限约 1MB：消息太多时只传最近的一部分，避免超限崩溃
    var msgs = messages
    while (true) {
        val arr = JSONArray()
        for (m in msgs) arr.put(m.toWire())
        val obj = JSONObject()
            .put("peerId", peerId)
            .put("name", name)
            .put("initial", initial)
            .put("peerExists", peerExists)
            .put("connectionStatus", connectionStatus)
            .put("tone", tone.toWire())
            .put("messages", arr)
            .put("myName", myName)
            .put("myInitial", myInitial)
            .put("myAvatar", myAvatar)
            .put("peerAvatar", peerAvatar)
        val text = obj.toString()
        if (text.length <= 700_000 || msgs.size <= 20) return text
        msgs = msgs.takeLast(maxOf(20, msgs.size / 2))
    }
}

fun chatUiOf(raw: String): ChatUi? {
    if (raw.isBlank()) return null
    return try {
        val o = JSONObject(raw)
        val arr = o.optJSONArray("messages") ?: JSONArray()
        val msgs = ArrayList<ChatMsg>(arr.length())
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { msgs.add(chatMsgOf(it)) }
        }
        ChatUi(
            peerId = o.optString("peerId"),
            name = o.optString("name"),
            initial = o.optString("initial"),
            peerExists = o.optBoolean("peerExists"),
            connectionStatus = o.optString("connectionStatus"),
            tone = toneOf(o.optString("tone")),
            messages = msgs,
            myName = o.optString("myName", "我"),
            myInitial = o.optString("myInitial", "我"),
            myAvatar = o.optString("myAvatar"),
            peerAvatar = o.optString("peerAvatar")
        )
    } catch (_: Throwable) {
        null
    }
}

// ---------------- DrawerUi ----------------

fun ConversationUi.toWire(): JSONObject = JSONObject().apply {
    put("peerId", peerId)
    put("name", name)
    put("initial", initial)
    put("preview", preview)
    put("at", at)
    put("hasMessage", hasMessage)
    put("failed", failed)
    put("avatar", avatar)
    put("online", online)
}

fun DrawerUi.toWire(): String {
    val arr = JSONArray()
    for (c in conversations) arr.put(c.toWire())
    return JSONObject().put("activePeerId", activePeerId).put("conversations", arr).toString()
}

fun drawerUiOf(raw: String): DrawerUi? {
    if (raw.isBlank()) return null
    return try {
        val o = JSONObject(raw)
        val arr = o.optJSONArray("conversations") ?: JSONArray()
        val list = ArrayList<ConversationUi>(arr.length())
        for (i in 0 until arr.length()) {
            val c = arr.optJSONObject(i) ?: continue
            list.add(
                ConversationUi(
                    peerId = c.optString("peerId"),
                    name = c.optString("name"),
                    initial = c.optString("initial"),
                    preview = c.optString("preview"),
                    at = c.optLong("at"),
                    hasMessage = c.optBoolean("hasMessage"),
                    failed = c.optBoolean("failed"),
                    avatar = c.optString("avatar"),
                    online = c.optBoolean("online")
                )
            )
        }
        DrawerUi(activePeerId = o.optString("activePeerId"), conversations = list)
    } catch (_: Throwable) {
        null
    }
}

// ---------------- ProfileUi ----------------

fun ProfileUi.toWire(): String = JSONObject()
    .put("deviceName", deviceName)
    .put("initial", initial)
    .put("statusTitle", statusTitle)
    .put("statusDetail", statusDetail)
    .put("tone", tone.toWire())
    .put("avatar", avatar)
    .toString()

fun profileUiOf(raw: String): ProfileUi? {
    if (raw.isBlank()) return null
    return try {
        val o = JSONObject(raw)
        ProfileUi(
            deviceName = o.optString("deviceName"),
            initial = o.optString("initial"),
            statusTitle = o.optString("statusTitle"),
            statusDetail = o.optString("statusDetail"),
            tone = toneOf(o.optString("tone")),
            avatar = o.optString("avatar")
        )
    } catch (_: Throwable) {
        null
    }
}

// ---------------- DiagnosticsUi ----------------

fun DiagnosticsUi.toWire(): String {
    val groups = JSONArray()
    for (g in this.groups) {
        val rows = JSONArray()
        for (r in g.rows) {
            rows.put(
                JSONObject()
                    .put("label", r.label)
                    .put("value", r.value)
                    .put("tone", r.tone.toWire())
            )
        }
        groups.put(JSONObject().put("title", g.title).put("rows", rows))
    }
    return JSONObject()
        .put("groups", groups)
        .put("logLines", JSONArray(logLines))
        .toString()
}

fun diagnosticsUiOf(raw: String): DiagnosticsUi? {
    if (raw.isBlank()) return null
    return try {
        val o = JSONObject(raw)
        val gArr = o.optJSONArray("groups") ?: JSONArray()
        val groups = ArrayList<DiagGroupUi>(gArr.length())
        for (i in 0 until gArr.length()) {
            val g = gArr.optJSONObject(i) ?: continue
            val rArr = g.optJSONArray("rows") ?: JSONArray()
            val rows = ArrayList<DiagRowUi>(rArr.length())
            for (j in 0 until rArr.length()) {
                val r = rArr.optJSONObject(j) ?: continue
                rows.add(
                    DiagRowUi(
                        label = r.optString("label"),
                        value = r.optString("value"),
                        tone = toneOf(r.optString("tone"))
                    )
                )
            }
            groups.add(DiagGroupUi(title = g.optString("title"), rows = rows))
        }
        val lArr = o.optJSONArray("logLines") ?: JSONArray()
        val logs = ArrayList<String>(lArr.length())
        for (i in 0 until lArr.length()) logs.add(lArr.optString(i))
        DiagnosticsUi(groups = groups, logLines = logs)
    } catch (_: Throwable) {
        null
    }
}

// ---------------- SettingsUiData ----------------

fun SettingsUiData.toWire(): String {
    val peersArr = JSONArray()
    for (p in peers) {
        peersArr.put(
            JSONObject()
                .put("deviceId", p.deviceId)
                .put("name", p.name)
                .put("repo", p.repo)
                .put("stateText", p.stateText)
        )
    }
    return JSONObject()
        .put("ready", ready)
        .put("deviceName", deviceName)
        .put("repo", repo)
        .put("token", token)
        .put("apiBase", apiBase)
        .put("service", service)
        .put("peers", peersArr)
        .put("configProblem", configProblem)
        .put("rdvStatus", rdvStatus)
        .put("shizukuText", shizukuText)
        .put("notifyOn", notifyOn)
        .put("guardOn", guardOn)
        .put("hideTaskOn", hideTaskOn)
        .put("keepDetail", keepDetail)
        .put("serviceAlive", serviceAlive)
        .put("lastHeardAgo", lastHeardAgo)
        .put("activePeerId", activePeerId)
        .toString()
}

fun settingsUiOf(raw: String): SettingsUiData? {
    if (raw.isBlank()) return null
    return try {
        val o = JSONObject(raw)
        val pArr = o.optJSONArray("peers") ?: JSONArray()
        val peers = ArrayList<SettingsPeerData>(pArr.length())
        for (i in 0 until pArr.length()) {
            val p = pArr.optJSONObject(i) ?: continue
            peers.add(
                SettingsPeerData(
                    deviceId = p.optString("deviceId"),
                    name = p.optString("name"),
                    repo = p.optString("repo"),
                    stateText = p.optString("stateText")
                )
            )
        }
        SettingsUiData(
            ready = o.optBoolean("ready"),
            deviceName = o.optString("deviceName"),
            repo = o.optString("repo"),
            token = o.optString("token"),
            apiBase = o.optString("apiBase"),
            service = o.optString("service", "gitee"),
            peers = peers,
            configProblem = o.optString("configProblem"),
            rdvStatus = o.optString("rdvStatus"),
            shizukuText = o.optString("shizukuText"),
            notifyOn = o.optBoolean("notifyOn"),
            guardOn = o.optBoolean("guardOn", true),
            hideTaskOn = o.optBoolean("hideTaskOn"),
            keepDetail = o.optString("keepDetail"),
            serviceAlive = o.optBoolean("serviceAlive"),
            lastHeardAgo = o.optString("lastHeardAgo"),
            activePeerId = o.optString("activePeerId")
        )
    } catch (_: Throwable) {
        null
    }
}

// ---------------- Friends / PairInfo ----------------

fun FriendUi.toWire(): JSONObject = JSONObject().apply {
    put("deviceId", deviceId)
    put("name", name)
    put("repo", repo)
    put("status", status)
    put("bad", bad)
    put("avatar", avatar)
    put("online", online)
    put("service", service)
    put("addr", addr)
    put("lastHeardAgo", lastHeardAgo)
}

fun friendsOf(raw: String): List<FriendUi> {
    if (raw.isBlank()) return emptyList()
    return try {
        val arr = JSONArray(raw)
        val list = ArrayList<FriendUi>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            list.add(
                FriendUi(
                    deviceId = o.optString("deviceId"),
                    name = o.optString("name"),
                    repo = o.optString("repo"),
                    status = o.optString("status"),
                    bad = o.optBoolean("bad"),
                    avatar = o.optString("avatar"),
                    online = o.optBoolean("online"),
                    service = o.optString("service"),
                    addr = o.optString("addr"),
                    lastHeardAgo = o.optString("lastHeardAgo")
                )
            )
        }
        list
    } catch (_: Throwable) {
        emptyList()
    }
}

fun PairInfo.toWire(): String = JSONObject()
    .put("deviceId", deviceId)
    .put("deviceName", deviceName)
    .put("serviceTag", serviceTag)
    .put("repo", repo)
    .put("secret", secret)
    .put("configProblem", configProblem)
    .toString()

fun pairInfoOf(raw: String): PairInfo? {
    if (raw.isBlank()) return null
    return try {
        val o = JSONObject(raw)
        PairInfo(
            deviceId = o.optString("deviceId"),
            deviceName = o.optString("deviceName"),
            serviceTag = o.optString("serviceTag", "gitee"),
            repo = o.optString("repo"),
            secret = o.optString("secret"),
            configProblem = o.optString("configProblem")
        )
    } catch (_: Throwable) {
        null
    }
}
