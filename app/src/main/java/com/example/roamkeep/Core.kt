package com.example.roamkeep

import android.content.Context
import android.content.SharedPreferences
import java.net.Inet6Address
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * 全局共享状态：Service 写，Activity 只读并定时刷新。
 * 用轮询而不是回调，避免跨线程和生命周期带来的时序问题。
 */
object Core {

    const val PORT = 9000
    const val MODE_BASIC = "basic"
    const val MODE_SHIZUKU = "shizuku"

    /** 主题模式：跟随系统 / 始终浅色 / 始终深色。 */
    const val THEME_SYSTEM = "system"
    const val THEME_LIGHT = "light"
    const val THEME_DARK = "dark"

    private const val MAX_LOG = 400
    private const val PREFS = "roam"

    private var prefs: SharedPreferences? = null

    private val logs = ArrayDeque<String>()
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    @Volatile var stateText = "未开始"
    @Volatile var stateOk = false
    @Volatile var localText = "正在读取…"
    @Volatile var peerText = "-"
    @Volatile var heartbeat = 0
    @Volatile var localChanges = 0
    @Volatile var peerChanges = 0
    @Volatile var recoverOk = 0
    @Volatile var lastGapMs = 0L
    @Volatile var serviceStartedAt = 0L
    @Volatile var lastHeardAt = 0L
    @Volatile var keepDetail = "—"
    @Volatile var mode = MODE_BASIC
    @Volatile var engine: RoamEngine? = null
    @Volatile var tcpChat: TcpChat? = null
    @Volatile var tcpState = "未开始"
    @Volatile var tcpOk = false
    /** 是否显示常驻通知。默认关闭：通知会占用下拉栏，用户更在意观感。 */
    @Volatile var showNotification = false
    /** 双进程守护 + Shizuku 守护，用于「划掉后台后自动拉起」。 */
    @Volatile var guardEnabled = true
    /** 是否从最近任务列表里隐藏自己。 */
    @Volatile var hideFromRecents = false
    /** 界面主题偏好，取值 THEME_SYSTEM / THEME_LIGHT / THEME_DARK。 */
    @Volatile var themeMode = THEME_SYSTEM
    @Volatile var serviceAlive = false
    /** 主界面是否在前台：不在前台时收到消息才发通知。 */
    @Volatile var appForeground = false
    /** 界面进程最近一次心跳上报“我在前台”的时间；心跳断了就当前台已不在。 */
    @Volatile var uiForegroundAt = 0L
    @Volatile var appContext: Context? = null
    /** 当前正在聊的好友（Peer.deviceId）。切换好友时所有收发都以它为准。 */
    @Volatile var activePeerId = ""
        private set

    fun init(ctx: Context) {
        appContext = ctx.applicationContext
        if (prefs == null) {
            val p = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            prefs = p
            mode = p.getString("mode", MODE_BASIC) ?: MODE_BASIC
            showNotification = p.getBoolean("notify", false)
            guardEnabled = p.getBoolean("guard", true)
            hideFromRecents = p.getBoolean("hide_task", false)
            themeMode = p.getString("theme_mode", THEME_SYSTEM) ?: THEME_SYSTEM
            activePeerId = p.getString("active_peer", "") ?: ""
        }
        Chat.restore()
    }

    /** 切换当前聊天对象。空字符串表示暂时没有好友。 */
    fun saveActivePeer(id: String) {
        activePeerId = id
        prefs?.edit()?.putString("active_peer", id)?.apply()
    }

    fun saveShowNotification(v: Boolean) {
        showNotification = v
        prefs?.edit()?.putBoolean("notify", v)?.apply()
    }

    fun saveGuardEnabled(v: Boolean) {
        guardEnabled = v
        prefs?.edit()?.putBoolean("guard", v)?.apply()
    }

    fun saveHideFromRecents(v: Boolean) {
        hideFromRecents = v
        prefs?.edit()?.putBoolean("hide_task", v)?.apply()
    }

    /** 保存主题偏好（跟随系统 / 浅色 / 深色）。 */
    fun saveThemeMode(m: String) {
        val v = when (m) {
            THEME_LIGHT, THEME_DARK -> m
            else -> THEME_SYSTEM
        }
        themeMode = v
        prefs?.edit()?.putString("theme_mode", v)?.apply()
    }

    fun savedPeers(): List<String> =
        prefs?.getString("peers", "").orEmpty()
            .split("\n").map { it.trim() }.filter { it.isNotEmpty() }

    fun savePeers(list: List<String>) {
        prefs?.edit()?.putString("peers", list.distinct().joinToString("\n"))?.apply()
    }

    fun saveMode(m: String) {
        mode = m
        prefs?.edit()?.putString("mode", m)?.apply()
    }

    fun updateTcp(state: String, ok: Boolean) {
        tcpState = state
        tcpOk = ok
    }

    fun log(line: String) {
        val stamped = timeFmt.format(Date()) + "  " + line
        synchronized(logs) {
            logs.addLast(stamped)
            while (logs.size > MAX_LOG) logs.removeFirst()
        }
        // 同时打到系统日志，方便在电脑上用 adb 查看完整历史
        android.util.Log.i("RoamKeep", line)
    }

    fun logSnapshot(): String = synchronized(logs) { logs.joinToString("\n") }

    fun clearLog() = synchronized(logs) { logs.clear() }

    /** 当前默认网络的网卡名（Wi-Fi 是 wlan0，蜂窝是 ccmni0 / rmnet_data0 之类）。 */
    private fun activeInterface(): String? {
        val ctx = appContext ?: return null
        return try {
            val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java) ?: return null
            val net = cm.activeNetwork ?: return null
            cm.getLinkProperties(net)?.interfaceName
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 只取「当前默认网络」上的全局 IPv6。
     *
     * 蜂窝关掉以后 ccmni0 上的地址经常还留着，直接上报会让对方一直去连一个
     * 根本不通的地址，所以这里按活动网络过滤，顺便把多地址的顺序问题也解决掉。
     */
    fun localAddrs(): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        val active = activeInterface()
        try {
            for (nif in NetworkInterface.getNetworkInterfaces()) {
                if (!nif.isUp || nif.isLoopback) continue
                if (active != null && nif.name != active) continue
                for (a in nif.inetAddresses) {
                    if (a !is Inet6Address) continue
                    if (a.isLoopbackAddress || a.isLinkLocalAddress || a.isMulticastAddress) continue
                    val h = a.hostAddress?.substringBefore('%') ?: continue
                    if (h.startsWith("fe80") || h.startsWith("fc") || h.startsWith("fd")) continue
                    out.add(h to nif.name)
                }
            }
        } catch (_: Exception) {
        }
        return out.sortedBy { it.first }
    }

    /** 地址集合的指纹：只要变了就说明换了网或地址轮换。 */
    fun localKey(): String = localAddrs().joinToString(",") { it.first }

    fun uptimeText(now: Long = System.currentTimeMillis()): String {
        if (serviceStartedAt == 0L) return "00:00:00"
        val sec = (now - serviceStartedAt) / 1000
        return String.format(Locale.US, "%02d:%02d:%02d", sec / 3600, (sec % 3600) / 60, sec % 60)
    }
}