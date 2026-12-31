package com.example.roamkeep

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import com.example.roamkeep.ui.state.ChatUi
import com.example.roamkeep.ui.state.DiagnosticsUi
import com.example.roamkeep.ui.state.DrawerUi
import com.example.roamkeep.ui.state.FriendUi
import com.example.roamkeep.ui.state.PairInfo
import com.example.roamkeep.ui.state.ProfileUi
import com.example.roamkeep.ui.state.SettingsUiData
import com.example.roamkeep.ui.state.StatusTone
import com.example.roamkeep.ui.state.chatUiOf
import com.example.roamkeep.ui.state.diagnosticsUiOf
import com.example.roamkeep.ui.state.drawerUiOf
import com.example.roamkeep.ui.state.friendsOf
import com.example.roamkeep.ui.state.pairInfoOf
import com.example.roamkeep.ui.state.profileUiOf
import com.example.roamkeep.ui.state.settingsUiOf
import org.json.JSONArray
import org.json.JSONObject

/**
 * UI 进程访问后台 :net 进程的唯一入口。
 *
 * 所有网络、会合、聊天存储、通知都在 :net 进程（RoamService）里；
 * UI 进程只通过 Binder 取 JSON 快照、发命令，自己不持有密钥和连接。
 */
object Remote {

    private val lock = Any()

    @Volatile private var binder: IRemoteService? = null
    @Volatile private var appContext: Context? = null
    @Volatile private var connecting = false
    @Volatile private var wantForeground = false

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val b = try {
                IRemoteService.Stub.asInterface(service)
            } catch (_: Throwable) {
                null
            }
            synchronized(lock) {
                binder = b
                connecting = false
            }
            if (b != null) {
                // 补发一次前台状态，避免首帧丢失
                try {
                    b.request("setForeground", JSONObject().put("foreground", wantForeground).toString())
                } catch (_: Throwable) {
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            synchronized(lock) {
                binder = null
                connecting = false
            }
        }

        override fun onBindingDied(name: ComponentName?) {
            synchronized(lock) {
                binder = null
                connecting = false
            }
        }
    }

    fun init(ctx: Context) {
        if (appContext == null) appContext = ctx.applicationContext
        ensureBound()
    }

    fun isBound(): Boolean = binder != null

    private fun ensureBound() {
        val ctx = appContext ?: return
        synchronized(lock) {
            if (binder != null || connecting) return
            connecting = true
            try {
                val ok = ctx.bindService(
                    Intent(ctx, RoamService::class.java),
                    conn,
                    Context.BIND_AUTO_CREATE
                )
                if (!ok) connecting = false
            } catch (_: Throwable) {
                connecting = false
            }
        }
    }

    /** 同步调用后台；服务还没绑定时最多等一小会儿，拿不到返回空串。 */
    fun request(method: String, args: JSONObject? = null): String {
        var b = binder
        if (b == null) {
            ensureBound()
            b = awaitBinder(350)
        }
        if (b == null) return ""
        return try {
            b.request(method, args?.toString() ?: "{}") ?: ""
        } catch (_: Throwable) {
            synchronized(lock) {
                binder = null
                connecting = false
            }
            ""
        }
    }

    private fun awaitBinder(timeoutMs: Long): IRemoteService? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            binder?.let { return it }
            try {
                Thread.sleep(15)
            } catch (_: InterruptedException) {
                break
            }
        }
        return binder
    }

    // ---------------- 轮询快照 ----------------

    fun chatUi(): ChatUi = chatUiOf(request("chat")) ?: ChatUi(
        peerId = "",
        name = "LinkChat",
        initial = "L",
        peerExists = false,
        connectionStatus = "正在启动后台服务…",
        tone = StatusTone.IDLE,
        messages = emptyList()
    )

    fun drawerUi(): DrawerUi = drawerUiOf(request("drawer")) ?: DrawerUi("", emptyList())

    fun profileUi(): ProfileUi = profileUiOf(request("profile")) ?: ProfileUi(
        deviceName = "我的设备",
        initial = "我",
        statusTitle = "后台服务启动中…",
        statusDetail = "正在连接后台网络进程",
        tone = StatusTone.PENDING,
        avatar = ""
    )

    fun diagnosticsUi(): DiagnosticsUi = diagnosticsUiOf(request("diagnostics")) ?: DiagnosticsUi(
        groups = emptyList(),
        logLines = emptyList()
    )

    fun settingsUi(): SettingsUiData = settingsUiOf(request("settings")) ?: SettingsUiData()

    fun friends(): List<FriendUi> = friendsOf(request("friends"))

    fun pairInfo(): PairInfo = pairInfoOf(request("pairInfo")) ?: PairInfo()

    // ---------------- 命令 ----------------

    /** 发送文字消息。返回 null 表示已发出，否则是给用户看的原因。 */
    fun sendText(text: String): String? = errOf(request("chatSend", JSONObject().put("text", text)))

    /** 发送图片/文件（把系统选图返回的 Uri 原样交给后台进程去读）。返回 null 表示已开始处理。 */
    fun sendFile(uriString: String): String? = errOf(request("sendFile", JSONObject().put("uri", uriString)))

    fun activatePeer(peerId: String) {
        request("activatePeer", JSONObject().put("id", peerId))
    }

    fun removePeer(peerId: String): Boolean {
        val raw = request("removePeer", JSONObject().put("id", peerId))
        return try {
            JSONObject(raw).optBoolean("ok")
        } catch (_: Throwable) {
            false
        }
    }

    fun clearPeers() {
        request("clearPeers")
    }

    fun syncNow() {
        request("syncNow")
    }

    fun saveThemeMode(mode: String) {
        request("saveThemeMode", JSONObject().put("mode", mode))
    }

    fun setForeground(foreground: Boolean) {
        wantForeground = foreground
        // 还没绑定时不阻塞界面：连接成功后会补发一次当前状态
        if (binder == null) {
            ensureBound()
            return
        }
        request("setForeground", JSONObject().put("foreground", foreground))
    }

    fun refreshAvatar() {
        request("refreshAvatar")
    }

    fun addPairedPeer(svc: String, repo: String, secret: String, deviceId: String, name: String): String? {
        val args = JSONObject()
            .put("svc", svc)
            .put("repo", repo)
            .put("secret", secret)
            .put("deviceId", deviceId)
            .put("name", name)
        return errOf(request("addPairedPeer", args), defaultError = "后台服务还没准备好，请稍后重试")
    }

    fun pairProblem(svc: String, repo: String, secret: String, deviceId: String): String? {
        val args = JSONObject()
            .put("svc", svc)
            .put("repo", repo)
            .put("secret", secret)
            .put("deviceId", deviceId)
        return errOf(request("pairProblem", args))
    }

    fun saveDeviceName(name: String, onDone: (() -> Unit)? = null) {
        request("saveDeviceName", JSONObject().put("name", name))
        onDone?.invoke()
    }

    fun saveConfig(service: String, repo: String, token: String, apiBase: String): String? {
        val args = JSONObject()
            .put("service", service)
            .put("repo", repo)
            .put("token", token)
            .put("apiBase", apiBase)
        return errOf(request("saveConfig", args), defaultError = "后台服务还没准备好，请稍后重试")
    }

    fun manualLink(addrsText: String): String? {
        return errOf(request("manualLink", JSONObject().put("addrs", addrsText)), defaultError = "后台服务还没准备好，请稍候")
    }

    fun applyKeepAlive(notify: Boolean, guard: Boolean, hideTask: Boolean, shizuku: Boolean) {
        val args = JSONObject()
            .put("notify", notify)
            .put("guard", guard)
            .put("hideTask", hideTask)
            .put("shizuku", shizuku)
        request("applyKeepAlive", args)
    }

    fun clearLog() {
        request("clearLog")
    }

    fun logs(): String = request("logs")

    /** 空串 = 成功；否则是错误信息。 */
    private fun errOf(raw: String, defaultError: String? = null): String? {
        if (raw.isBlank()) return defaultError
        return try {
            val e = JSONObject(raw).optString("err", "")
            if (e.isEmpty()) null else e
        } catch (_: Throwable) {
            defaultError
        }
    }

    @Suppress("unused")
    private fun stringArray(list: List<String>): JSONArray {
        val arr = JSONArray()
        for (s in list) arr.put(s)
        return arr
    }
}
