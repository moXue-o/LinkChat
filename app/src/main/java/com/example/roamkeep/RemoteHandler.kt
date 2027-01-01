package com.example.roamkeep

import android.content.Context
import android.net.Uri
import com.example.roamkeep.ui.state.FriendUi
import com.example.roamkeep.ui.state.SettingsPeerData
import com.example.roamkeep.ui.state.SettingsUiData
import com.example.roamkeep.ui.state.buildActiveChatUi
import com.example.roamkeep.ui.state.buildDiagnosticsUi
import com.example.roamkeep.ui.state.buildDrawerUi
import com.example.roamkeep.ui.state.buildProfileUi
import com.example.roamkeep.ui.state.toWire
import com.example.roamkeep.ui.util.agoText
import org.json.JSONArray
import org.json.JSONObject

/**
 * 后台 :net 进程里处理 UI 发来的所有查询与命令。
 * 真正的网络、会合、聊天、通知状态都只存在于这个进程。
 */
object RemoteHandler {

    private val secondsAgoRegex = Regex("（\\d+ 秒前成功）")

    fun handle(ctx: Context, service: RoamService, method: String, argsRaw: String): String {
        val args = try {
            JSONObject(argsRaw.ifBlank { "{}" })
        } catch (_: Exception) {
            JSONObject()
        }
        return try {
            when (method) {
                "chat" -> buildActiveChatUi().toWire()
                "drawer" -> buildDrawerUi().toWire()
                "profile" -> buildProfileUi().toWire()
                "diagnostics" -> buildDiagnosticsUi().toWire()
                "settings" -> settingsSnapshot().toWire()
                "friends" -> friendsSnapshot().toString()
                "pairInfo" -> com.example.roamkeep.ui.state.PairInfo(
                    deviceId = Rendezvous.deviceId,
                    deviceName = Rendezvous.deviceName,
                    serviceTag = Rendezvous.selfServiceTag(),
                    repo = Rendezvous.repo,
                    secret = Rendezvous.secret,
                    configProblem = Rendezvous.configProblem().orEmpty()
                ).toWire()

                "pairProblem" -> errJson(
                    Rendezvous.pairProblem(
                        args.optString("svc"),
                        args.optString("repo"),
                        args.optString("secret"),
                        args.optString("deviceId")
                    )
                )

                "chatSend" -> errJson(Chat.send(args.optString("text")))
                "sendFile" -> errJson(sendFile(ctx, args.optString("uri")))
                "activatePeer" -> {
                    Rendezvous.activate(args.optString("id"))
                    "{}"
                }

                "removePeer" -> JSONObject().put("ok", Rendezvous.removePeer(args.optString("id"))).toString()
                "clearPeers" -> {
                    Rendezvous.clearPeers()
                    "{}"
                }

                "syncNow" -> {
                    Rendezvous.syncNow()
                    "{}"
                }

                "saveThemeMode" -> {
                    Core.saveThemeMode(args.optString("mode"))
                    "{}"
                }

                "setForeground" -> {
                    val fg = args.optBoolean("foreground")
                    Core.appForeground = fg
                    Core.uiForegroundAt = if (fg) System.currentTimeMillis() else 0L
                    "{}"
                }

                "refreshAvatar" -> {
                    Rendezvous.refreshAvatar()
                    "{}"
                }

                "addPairedPeer" -> errJson(
                    Rendezvous.addPairedPeer(
                        args.optString("svc"),
                        args.optString("repo"),
                        args.optString("secret"),
                        args.optString("deviceId"),
                        args.optString("name")
                    )
                )

                "saveDeviceName" -> {
                    Rendezvous.saveDeviceName(args.optString("name"))
                    "{}"
                }

                "saveConfig" -> errJson(saveConfig(args))
                "manualLink" -> errJson(manualLink(args.optString("addrs")))
                "applyKeepAlive" -> {
                    applyKeepAlive(ctx, service, args)
                    "{}"
                }

                "clearLog" -> {
                    Core.clearLog()
                    "{}"
                }

                "logs" -> sanitizedLogs()
                else -> ""
            }
        } catch (e: Throwable) {
            errJson("操作失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun errJson(msg: String?): String = JSONObject().put("err", msg ?: "").toString()

    private fun sanitizedLogs(): String {
        val text = Core.logSnapshot()
        val token = Rendezvous.token
        return if (token.isNotBlank()) text.replace(token, "***") else text
    }

    private fun sendFile(ctx: Context, uriString: String): String? {
        if (Core.activePeerId.isEmpty()) return "先添加好友，再发图片或文件"
        val tcp = Core.tcpChat?.connected == true
        val udp = Core.engine?.hasPeer() == true
        if (!tcp && !udp) {
            Core.tcpChat?.retryNow()
            return "还没连上对方，等连接建立后再发"
        }
        val uri = try {
            Uri.parse(uriString)
        } catch (_: Throwable) {
            return "选中的文件地址不对"
        }
        FileTransfer.sendAsync(ctx.applicationContext, uri)
        return null
    }

    private fun saveConfig(args: JSONObject): String? {
        Rendezvous.save(
            args.optString("service"),
            args.optString("repo"),
            args.optString("token"),
            args.optString("apiBase")
        )
        val problem = Rendezvous.configProblem()
        if (problem == null) Rendezvous.syncNow()
        return problem
    }

    private fun manualLink(raw: String): String? {
        val hosts = raw.split(Regex("[\\s,;]+"))
            .map { it.trim().removeSurrounding("[", "]").trim() }
            .filter { it.isNotEmpty() }
        if (hosts.isEmpty()) return "先填对方地址"
        return Rendezvous.setManualAddrs(hosts)
    }

    /**
     * 保存开关、应用最近任务隐藏、刷新常驻通知模式。
     * 注意：Shizuku / Stellar 的命令与 shell 守护在界面主进程执行（ShizukuProvider 在主进程），
     * 这里只接收它执行成功后的模式标记用于保活详情显示。
     */
    private fun applyKeepAlive(ctx: Context, service: RoamService, args: JSONObject) {
        Core.saveShowNotification(args.optBoolean("notify"))
        Core.saveGuardEnabled(args.optBoolean("guard"))
        Core.saveHideFromRecents(args.optBoolean("hideTask"))
        Core.saveMode(if (args.optBoolean("shizuku")) Core.MODE_SHIZUKU else Core.MODE_BASIC)
        BackgroundVisibility.apply(ctx, Core.hideFromRecents)
        service.refreshNotificationMode()
    }

    // ---------------- 设置页快照 ----------------

    private fun peerStateText(p: Peer): String {
        if (p.deviceId == Core.activePeerId && (Core.tcpOk || Core.stateOk)) return "已连接"
        if (p.lastError.isNotEmpty()) return p.lastError
        if (p.lastSeen == 0L) return "还没读到对方的地址"
        val min = (System.currentTimeMillis() - p.lastSeen) / 60000
        val whenText = if (min < 1) "不到 1 分钟前更新" else "$min 分钟前更新"
        val where = if (p.lastAddrs.isEmpty()) "" else " · ${p.lastAddrs.first()}"
        return whenText + where
    }

    private fun shizukuText(): String = when {
        !ShizukuManager.available -> "Shizuku / Stellar：未安装或未启动。装好后可以让后台更不容易被系统清理。"
        ShizukuManager.granted -> "Shizuku / Stellar：已授权，后台更稳。"
        else -> "Shizuku / Stellar：已连接，等待授权。"
    }

    private fun settingsSnapshot(): SettingsUiData {
        val peers = Rendezvous.peersSnapshot().map {
            SettingsPeerData(it.deviceId, it.name, it.repo, peerStateText(it))
        }
        val heard = if (Core.lastHeardAt == 0L) "暂无" else agoText(Core.lastHeardAt).ifEmpty { "暂无" }
        return SettingsUiData(
            ready = true,
            deviceName = Rendezvous.deviceName,
            repo = Rendezvous.repo,
            token = Rendezvous.token,
            apiBase = Rendezvous.apiBase,
            service = Rendezvous.service,
            peers = peers,
            configProblem = Rendezvous.configProblem().orEmpty(),
            rdvStatus = Rendezvous.statusText().replace(secondsAgoRegex, ""),
            shizukuText = shizukuText(),
            notifyOn = Core.showNotification,
            guardOn = Core.guardEnabled,
            hideTaskOn = Core.hideFromRecents,
            keepDetail = Core.keepDetail,
            serviceAlive = Core.serviceAlive,
            lastHeardAgo = heard,
            activePeerId = Core.activePeerId
        )
    }

    // ---------------- 交友页好友列表 ----------------

    private fun friendsSnapshot(): JSONArray {
        val arr = JSONArray()
        val engine = Core.engine
        for (p in Rendezvous.peersSnapshot()) {
            // 多对端：按每位好友自己的 UDP 链路判断在线；当前会话若 TCP 直连也算在线
            val online = (engine != null && engine.isOnline(p.deviceId)) ||
                (p.deviceId == Core.activePeerId && Core.tcpOk)
            val status = when {
                online -> "在线"
                p.lastError.isNotEmpty() -> p.lastError
                p.lastSeen > 0L -> "离线"
                else -> "离线，等待下一次同步"
            }
            val heardAt = engine?.lastHeard(p.deviceId) ?: 0L
            val addr = p.lastAddrs.firstOrNull().orEmpty()
                .ifEmpty { engine?.peerCandidates(p.deviceId)?.firstOrNull().orEmpty() }
            arr.put(
                FriendUi(
                    deviceId = p.deviceId,
                    name = p.name,
                    repo = p.repo,
                    status = status,
                    bad = p.lastError.isNotEmpty() && !online,
                    avatar = p.avatarB64,
                    online = online,
                    service = p.service,
                    addr = addr,
                    lastHeardAgo = if (heardAt > 0L) agoText(heardAt) else ""
                ).toWire()
            )
        }
        return arr
    }
}
