package com.example.roamkeep

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 开机或升级后自动恢复保活，避免重启手机就必须手动打开。 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON" -> {
                Core.init(context)
                Core.log("开机/升级事件，自动启动保活服务")
                RoamService.startFromBackground(context)
                EnsureAliveJobService.ensureScheduled(context)
                WatchdogReceiver.schedule(context)
            }
        }
    }
}