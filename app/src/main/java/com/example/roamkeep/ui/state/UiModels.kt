package com.example.roamkeep.ui.state

import com.example.roamkeep.Chat
import com.example.roamkeep.ChatMsg
import com.example.roamkeep.Core
import com.example.roamkeep.KIND_FILE
import com.example.roamkeep.KIND_IMAGE
import com.example.roamkeep.Rendezvous
import com.example.roamkeep.ui.util.agoText

/*
 * 界面状态模型：全部是不可变 data class，只由真实数据映射而来，不含虚构值。
 */

/** 抽屉里的会话一行。 */
data class ConversationUi(
    val peerId: String,
    val name: String,
    val initial: String,
    val preview: String,
    /** 最后一条消息时间，0 表示还没有消息 */
    val at: Long,
    val hasMessage: Boolean,
    val failed: Boolean,
    /** 对方头像（base64 JPEG），空表示用首字母 */
    val avatar: String = "",
    /** 该好友当前是否在线（多对端：每一位好友各自判断，不只看当前会话） */
    val online: Boolean = false
)

/** 抽屉数据：当前好友 + 会话列表（有消息的按时间倒序，其余保持好友原始顺序）。 */
data class DrawerUi(
    val activePeerId: String,
    val conversations: List<ConversationUi>
)

/** 连接状态色调，只用于配色，不参与判断。 */
enum class StatusTone { CONNECTED, PENDING, IDLE, ERROR }

data class ProfileUi(
    val deviceName: String,
    val initial: String,
    val statusTitle: String,
    val statusDetail: String,
    val tone: StatusTone,
    /** 本机头像（base64 JPEG），空表示用首字母 */
    val avatar: String = ""
)

data class ChatUi(
    val peerId: String,
    val name: String,
    val initial: String,
    val peerExists: Boolean,
    val connectionStatus: String,
    val tone: StatusTone,
    val messages: List<ChatMsg>,
    /** 自己的设备名，用于分组头部作者行 */
    val myName: String = "我",
    /** 自己头像上的字母 */
    val myInitial: String = "我",
    /** 本机头像（base64 JPEG）与对方头像，空则显示首字母 */
    val myAvatar: String = "",
    val peerAvatar: String = ""
)

data class DiagRowUi(val label: String, val value: String, val tone: StatusTone = StatusTone.IDLE)

data class DiagGroupUi(val title: String, val rows: List<DiagRowUi>)

data class DiagnosticsUi(
    val groups: List<DiagGroupUi>,
    val logLines: List<String>
)

// ---------------- 映射函数 ----------------

private fun initialOf(name: String, fallback: String): String =
    name.trim().take(1).ifEmpty { fallback }

private fun previewOf(m: ChatMsg?): String {
    if (m == null) return "还没有消息"
    val body = when (m.kind) {
        KIND_IMAGE -> "图片"
        KIND_FILE -> m.name.ifEmpty { "文件" }
        else -> m.text
    }
    return if (m.mine) "你：$body" else body
}

/** 抽屉会话列表：遍历一次完成分组，减少每 tick 的临时集合分配。 */
fun buildDrawerUi(): DrawerUi {
    val peers = Rendezvous.peersSnapshot()
    val withMessage = ArrayList<ConversationUi>(peers.size)
    val withoutMessage = ArrayList<ConversationUi>(peers.size)
    val engine = Core.engine
    for (p in peers) {
        val last = Chat.lastOf(p.deviceId)
        // 多对端：每位好友按自己的 UDP 链路是否在线判断；当前会话若是 TCP 直连也算在线
        val online = (engine != null && engine.isOnline(p.deviceId)) ||
            (p.deviceId == Core.activePeerId && Core.tcpOk)
        val conv = ConversationUi(
            peerId = p.deviceId,
            name = p.name,
            initial = initialOf(p.name, "友"),
            preview = previewOf(last),
            at = last?.at ?: 0L,
            hasMessage = last != null,
            failed = last != null && last.mine && !last.ok,
            avatar = p.avatarB64,
            online = online
        )
        if (last != null) withMessage.add(conv) else withoutMessage.add(conv)
    }
    withMessage.sortByDescending { it.at }
    val conversations = if (withoutMessage.isEmpty()) withMessage
    else withMessage + withoutMessage
    return DrawerUi(
        activePeerId = Core.activePeerId,
        conversations = conversations
    )
}

/** 当前会话的真实连接状态。 */
fun currentConnectionStatus(): Pair<String, StatusTone> {
    val problem = Rendezvous.configProblem()
    val hasPeer = Rendezvous.peersSnapshot().isNotEmpty()
    return when {
        problem != null && !hasPeer -> "同步配置未完成" to StatusTone.ERROR
        Core.tcpOk -> "已直连" to StatusTone.CONNECTED
        Core.stateOk -> "可发送消息 · UDP 通道可用" to StatusTone.CONNECTED
        Core.stateText.contains("重连") -> "正在重连" to StatusTone.PENDING
        Core.tcpState.contains("重连") -> "正在重连" to StatusTone.PENDING
        Core.stateText.contains("探测") -> "正在连接" to StatusTone.PENDING
        else -> "暂未连接" to StatusTone.IDLE
    }
}

// buildChatUi 的会话消息缓存：Chat.version 与 activePeerId 都没变时复用同一个列表引用，
// 避免每次轮询都重新过滤、分配。
private var chatCacheVersion = -1
private var chatCachePeer = ""
private var chatCacheMessages: List<ChatMsg> = emptyList()

fun buildChatUi(peerId: String): ChatUi {
    val myName = Rendezvous.deviceName.ifEmpty { "我" }
    val myInitial = initialOf(myName, "我")
    if (peerId.isEmpty()) {
        val (status, tone) = currentConnectionStatus()
        return ChatUi(
            peerId = "",
            name = "LinkChat",
            initial = "L",
            peerExists = false,
            connectionStatus = status,
            tone = tone,
            messages = emptyList(),
            myName = myName,
            myInitial = myInitial,
            myAvatar = Rendezvous.avatarB64,
            peerAvatar = ""
        )
    }
    val peer = Rendezvous.peersSnapshot().firstOrNull { it.deviceId == peerId }
    val (status, tone) = currentConnectionStatus()
    val messages = if (Core.activePeerId == peerId) {
        val v = Chat.version
        if (v == chatCacheVersion && peerId == chatCachePeer) {
            chatCacheMessages
        } else {
            val snap = Chat.snapshot()
            chatCacheVersion = v
            chatCachePeer = peerId
            chatCacheMessages = snap
            snap
        }
    } else emptyList()
    return ChatUi(
        peerId = peerId,
        name = peer?.name ?: "未知联系人",
        initial = initialOf(peer?.name ?: "", "友"),
        peerExists = peer != null,
        connectionStatus = status,
        tone = tone,
        messages = messages,
        myName = myName,
        myInitial = myInitial,
        myAvatar = Rendezvous.avatarB64,
        peerAvatar = peer?.avatarB64.orEmpty()
    )
}

/** 主页聊天：始终跟随 Core.activePeerId；若当前好友为空但有好友则自动切到第一位。 */
fun buildActiveChatUi(): ChatUi {
    var id = Core.activePeerId
    if (id.isEmpty()) {
        val first = Rendezvous.peersSnapshot().firstOrNull()
        if (first != null) {
            id = first.deviceId
            Rendezvous.activate(id)
        }
    }
    return buildChatUi(id)
}

fun buildProfileUi(): ProfileUi {
    val name = Rendezvous.deviceName.ifEmpty { "我的设备" }
    val problem = Rendezvous.configProblem()
    val hasPeer = Rendezvous.peersSnapshot().isNotEmpty()
    val linked = Core.tcpOk || Core.stateOk
    val (title, detail, tone) = when {
        !Core.serviceAlive -> Triple("后台服务未运行", "通信服务还没启动，打开应用后会自动启动", StatusTone.ERROR)
        problem != null && !hasPeer -> Triple("需要完成同步配置", problem, StatusTone.PENDING)
        hasPeer && linked -> Triple("服务运行中", "已建立可用通道，可以收发消息", StatusTone.CONNECTED)
        hasPeer -> Triple("服务运行中", "正在寻找对方地址，暂时没有可用通道", StatusTone.PENDING)
        else -> Triple("服务运行中", "还没有联系人，扫描二维码添加好友", StatusTone.IDLE)
    }
    return ProfileUi(
        deviceName = name,
        initial = initialOf(name, "我"),
        statusTitle = title,
        statusDetail = detail,
        tone = tone,
        avatar = Rendezvous.avatarB64
    )
}

fun buildDiagnosticsUi(): DiagnosticsUi {
    val addrs = Core.localAddrs()
    val ipv6 = if (addrs.isEmpty()) "暂无数据" else addrs.joinToString("\n") { "${it.first}（${it.second}）" }
    val nics = if (addrs.isEmpty()) "暂无数据" else addrs.map { it.second }.distinct().joinToString("、")

    val rdvPlatform = when (Rendezvous.service) {
        Rendezvous.SERVICE_GITHUB -> "GitHub"
        Rendezvous.SERVICE_CUSTOM -> "自建 Gitea"
        else -> "Gitee"
    }

    val inProgress = Chat.snapshot().count { it.state.isNotEmpty() }

    val groups = listOf(
        DiagGroupUi(
            title = "本机网络",
            rows = listOf(
                DiagRowUi("全局 IPv6 地址", ipv6),
                DiagRowUi("活动网卡", nics)
            )
        ),
        DiagGroupUi(
            title = "会合服务",
            rows = listOf(
                DiagRowUi("平台", rdvPlatform),
                DiagRowUi("仓库", Rendezvous.repo.ifEmpty { "暂无数据" }),
                DiagRowUi(
                    "配置",
                    Rendezvous.configProblem() ?: "配置完整",
                    if (Rendezvous.configProblem() == null) StatusTone.CONNECTED else StatusTone.ERROR
                ),
                DiagRowUi("会合状态", Rendezvous.statusText())
            )
        ),
        DiagGroupUi(
            title = "UDP 漫游通道",
            rows = listOf(
                DiagRowUi(
                    "通道状态",
                    Core.stateText,
                    if (Core.stateOk) StatusTone.CONNECTED else StatusTone.PENDING
                ),
                DiagRowUi("可用", if (Core.stateOk) "是" else "否"),
                DiagRowUi("最后收包", agoText(Core.lastHeardAt).ifEmpty { "暂无数据" }),
                DiagRowUi("本机地址", Core.localText.ifEmpty { "暂无数据" }),
                DiagRowUi("对端地址", Core.peerText.ifEmpty { "暂无数据" })
            )
        ),
        DiagGroupUi(
            title = "TCP 直连",
            rows = listOf(
                DiagRowUi(
                    "连接状态",
                    Core.tcpState,
                    if (Core.tcpOk) StatusTone.CONNECTED else StatusTone.PENDING
                ),
                DiagRowUi("已连接", if (Core.tcpOk) "是" else "否")
            )
        ),
        DiagGroupUi(
            title = "文件传输",
            rows = listOf(
                DiagRowUi(
                    "当前会话进行中",
                    if (inProgress > 0) "$inProgress 个传输任务" else "无进行中的传输"
                )
            )
        )
    )

    val logText = Core.logSnapshot()
    val logLines = if (logText.isBlank()) emptyList() else logText.split("\n")

    return DiagnosticsUi(groups = groups, logLines = logLines)
}
