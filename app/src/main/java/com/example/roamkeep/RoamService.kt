package com.example.roamkeep

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * 承载 UDP 引擎的常驻服务。
 *
 * 保活策略（默认不带常驻通知）：
 *   1. 普通后台服务 + START_STICKY
 *   2. CPU 锁 / WiFi 锁，减少休眠断流
 *   3. 双进程互守：:guard 进程与本服务互相绑定，任一方消失就拉起另一方
 *   4. 闹钟看门狗：任务被划掉后 1 秒、平时每 10 分钟自检一次
 *   5. Shizuku 强化：活跃待机桶 + 允许后台运行 + shell 守护循环
 *
 * 通知是可选项：勾选后走前台服务（系统最不容易杀），不勾选则完全不显示通知。
 */
class RoamService : Service() {

    companion object {
        private const val CHANNEL = "roam_keep"
        private const val NOTI_ID = 2001
        private const val EXTRA_PROMOTE = "promote"

        /** 前台（Activity）里启动，可以走普通 startService，不产生通知。 */
        fun start(ctx: Context) {
            try {
                ctx.startService(Intent(ctx, RoamService::class.java))
            } catch (_: Exception) {
            }
        }

        /** 后台（广播 / 闹钟）里启动，必须先声明为前台服务，再按设置决定是否撤回通知。 */
        fun startFromBackground(ctx: Context) {
            try {
                val i = Intent(ctx, RoamService::class.java).putExtra(EXTRA_PROMOTE, true)
                ContextCompat.startForegroundService(ctx, i)
            } catch (_: Exception) {
            }
        }
    }

    private var engine: RoamEngine? = null
    private var tcp: TcpChat? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private val handler = Handler(Looper.getMainLooper())
    private var isForeground = false
    private var guardBound = false

    /** UI 进程通过 Binder 发来的所有查询 / 命令都在这里进 [RemoteHandler]。 */
    private val binder = object : IRemoteService.Stub() {
        override fun request(method: String?, args: String?): String {
            return RemoteHandler.handle(applicationContext, this@RoamService, method ?: "", args ?: "{}")
        }
    }

    private val guardConn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            guardBound = true
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            guardBound = false
            Core.log("守护进程断连，2 秒后重新绑定")
            handler.postDelayed({ bindGuard() }, 2000)
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (isForeground) updateNotification()
            handler.postDelayed(this, 10_000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        Core.init(this)
        Core.serviceStartedAt = System.currentTimeMillis()
        Core.serviceAlive = true

        createChannel()
        // 若用户要求常驻通知，这里直接进入前台，稳定性最高
        if (Core.showNotification) {
            startForeground(NOTI_ID, buildNotification())
            isForeground = true
        }
        acquireLocks()
        // 先把会合与会话密钥准备好，再开网络：否则刚启动收到的前几条消息会被误报成「配对码错误」
        Rendezvous.start(this)
        startEngine()
        startTcp()
        startGuard()

        WatchdogReceiver.schedule(this)
        EnsureAliveJobService.ensureScheduled(this)
        Thread({
            try {
                ShizukuManager.refresh()
            } catch (_: Throwable) {
            }
        }, "shizuku-refresh").start()
        updateKeepDetail()
        handler.post(ticker)
        Core.log(
            "保活服务启动（独立 :net 进程）：后台服务 + 锁 + 双进程守护 + 看门狗 + JobScheduler" +
                if (Core.showNotification) "，常驻通知已开启" else "，无通知模式"
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (engine == null) startEngine()
        if (tcp == null) startTcp()
        val fromBackground = intent?.getBooleanExtra(EXTRA_PROMOTE, false) == true
        syncNotification(fromBackground)
        startGuard()
        WatchdogReceiver.schedule(this)
        EnsureAliveJobService.ensureScheduled(this)
        updateKeepDetail()
        return START_STICKY
    }

    /** 任务被划掉时触发：立刻安排 1 秒后自启，并补一次周期任务。 */
    override fun onTaskRemoved(rootIntent: Intent?) {
        Core.log("检测到任务被划掉，安排自启")
        WatchdogReceiver.arm(this, 1000)
        EnsureAliveJobService.ensureScheduled(this)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        Core.serviceAlive = false
        try {
            engine?.stop()
        } catch (_: Exception) {
        }
        engine = null
        Core.engine = null
        try {
            tcp?.stop()
        } catch (_: Exception) {
        }
        tcp = null
        Core.tcpChat = null
        Rendezvous.stop()
        unbindGuard()
        releaseLocks()
        Core.log("保活服务已停止")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    /** 设置页改了“常驻通知”开关后立刻生效（默认仍然是无通知模式）。 */
    fun refreshNotificationMode() {
        syncNotification(fromBackground = false)
        updateKeepDetail()
    }

    // ---------------- 引擎 ----------------

    private fun startEngine() {
        if (engine != null) return
        try {
            val e = RoamEngine()
            e.start()
            engine = e
            Core.engine = e
        } catch (ex: Exception) {
            Core.log("UDP 端口启动失败：${ex.message}")
        }
    }

    private fun startTcp() {
        if (tcp != null) return
        val c = TcpChat()
        c.start()
        tcp = c
        Core.tcpChat = c
        c.retryNow()
    }

    // ---------------- 双进程守护 ----------------

    private fun startGuard() {
        if (!Core.guardEnabled) return
        try {
            startService(Intent(this, GuardService::class.java))
        } catch (e: Exception) {
            Core.log("守护进程启动失败：${e.message}")
        }
        bindGuard()
    }

    private fun bindGuard() {
        if (!Core.guardEnabled) return
        if (guardBound) return
        try {
            bindService(Intent(this, GuardService::class.java), guardConn, Context.BIND_AUTO_CREATE)
        } catch (_: Exception) {
        }
    }

    private fun unbindGuard() {
        if (!guardBound) return
        try {
            unbindService(guardConn)
        } catch (_: Exception) {
        }
        guardBound = false
    }

    // ---------------- 通知 ----------------

    private fun syncNotification(fromBackground: Boolean) {
        if (Core.showNotification) {
            if (!isForeground) {
                startForeground(NOTI_ID, buildNotification())
                isForeground = true
            }
            return
        }
        if (isForeground) {
            // 用户关掉了通知：撤下通知，服务继续在后台跑
            stopForeground(Service.STOP_FOREGROUND_REMOVE)
            isForeground = false
            return
        }
        if (fromBackground) {
            // 从后台拉起时系统要求先声明前台，1 秒后再悄悄撤掉通知
            startForeground(NOTI_ID, buildNotification())
            isForeground = true
            handler.postDelayed({
                if (!Core.showNotification && isForeground) {
                    stopForeground(Service.STOP_FOREGROUND_REMOVE)
                    isForeground = false
                    Core.log("已撤下拉起时使用的临时通知（服务继续后台运行）")
                }
            }, 1000)
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "漫游保活", NotificationManager.IMPORTANCE_MIN).apply {
                    setShowBadge(false)
                    setSound(null, null)
                    enableVibration(false)
                }
            )
        }
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val heard = if (Core.lastHeardAt == 0L) "尚未收到对端"
        else "最后收到对端 ${(System.currentTimeMillis() - Core.lastHeardAt) / 1000} 秒前"
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("运行中 ${Core.uptimeText()} · 心跳 ${Core.heartbeat}")
            .setContentText(heard)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(open)
            .build()
    }

    private fun updateNotification() {
        try {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTI_ID, buildNotification())
            updateKeepDetail()
        } catch (_: Exception) {
        }
    }

    // ---------------- 状态与锁 ----------------

    private fun updateKeepDetail() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        val whitelisted = pm.isIgnoringBatteryOptimizations(packageName)
        val mode = if (Core.mode == Core.MODE_SHIZUKU) "Shizuku / Stellar 模式" else "基础模式"
        Core.keepDetail = buildString {
            append("模式：").append(mode).append('\n')
            append("常驻通知：").append(if (Core.showNotification) "开启（最稳）" else "关闭（观感优先）")
            append('\n')
            append("双进程守护：").append(if (Core.guardEnabled) "开启" else "关闭").append('\n')
            append("CPU 锁：已持有　WiFi 锁：已持有\n")
            append("电池白名单：").append(if (whitelisted) "已加入" else "未加入（建议点下方按钮）")
        }
    }

    private fun acquireLocks() {
        try {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "roamkeep:cpu").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (e: Exception) {
            Core.log("WakeLock 获取失败：${e.message}")
        }
        try {
            val wm = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "roamkeep:wifi").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (e: Exception) {
            Core.log("WifiLock 获取失败：${e.message}")
        }
    }

    private fun releaseLocks() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Exception) {
        }
        wakeLock = null
        wifiLock = null
    }
}