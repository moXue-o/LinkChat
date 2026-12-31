package com.example.roamkeep

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.example.roamkeep.ui.navigation.JetchatApp

/**
 * 应用入口：Compose 宿主。
 * 通信核心（RoamService / Rendezvous / Chat / TcpChat / FileTransfer 等）保持原样，
 * 这里只负责初始化它们并挂上新的 Compose 界面。
 */
class MainActivity : ComponentActivity() {

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 边到边：内容延伸到状态栏/导航栏下方，由 Compose 的 Insets 负责留白
        enableEdgeToEdge()
        Core.init(this)
        BackgroundVisibility.apply(this, Core.hideFromRecents)

        // 后台网络/会合/聊天全部在独立的 :net 进程（RoamService），界面只通过 Remote 访问它
        RoamService.start(this)
        Remote.init(applicationContext)
        ensureShellGuardIfPossible()
        requestNotificationPermissionIfNeeded()

        setContent {
            // 主题由 JetchatApp 统一持有，设置页改主题可立即生效
            JetchatApp()
        }
    }

    private val uiHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val fgHeartbeat = object : Runnable {
        override fun run() {
            Remote.setForeground(true)
            uiHandler.postDelayed(this, 2000L)
        }
    }

    override fun onResume() {
        super.onResume()
        Core.appForeground = true
        Remote.setForeground(true)
        uiHandler.removeCallbacks(fgHeartbeat)
        uiHandler.postDelayed(fgHeartbeat, 2000L)
        Notifier.clearAll(this)
    }

    override fun onPause() {
        Core.appForeground = false
        uiHandler.removeCallbacks(fgHeartbeat)
        Remote.setForeground(false)
        super.onPause()
    }

    /**
     * 每次打开 App 时确认一次：如果已授权 Shizuku / Stellar 且开启了守护，
     * 就把 shell 侧 5 秒守护循环重新布置好（重启手机后再次打开 App 会自动恢复）。
     */
    private fun ensureShellGuardIfPossible() {
        if (!Core.guardEnabled) return
        Thread({
            try {
                ShizukuManager.refresh()
                if (ShizukuManager.available && ShizukuManager.granted) {
                    ShizukuManager.startShellGuard(applicationContext.packageName)
                    // 让后台 :net 记录“Shizuku / Stellar 模式”，设置页的“模式”一行才与实际一致
                    Remote.applyKeepAlive(
                        Core.showNotification,
                        Core.guardEnabled,
                        Core.hideFromRecents,
                        true
                    )
                }
            } catch (_: Throwable) {
            }
        }, "guard-ensure").start()
    }

    /** 通知权限按系统要求申请；用户拒绝也不影响收发消息。 */
    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}