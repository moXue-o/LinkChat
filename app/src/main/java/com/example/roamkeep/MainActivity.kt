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
        Rendezvous.init(this)
        BackgroundVisibility.apply(this, Core.hideFromRecents)

        RoamService.start(this)
        requestNotificationPermissionIfNeeded()

        setContent {
            // 主题由 JetchatApp 统一持有，设置页改主题可立即生效
            JetchatApp()
        }
    }

    override fun onResume() {
        super.onResume()
        Core.appForeground = true
        Notifier.clearAll(this)
    }

    override fun onPause() {
        Core.appForeground = false
        super.onPause()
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