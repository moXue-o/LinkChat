package com.example.roamkeep

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 闹钟看门狗：
 *  - 平时每 10 分钟自检一次；
 *  - 任务被划掉时由 RoamService 安排 1 秒后立即自启。
 * 进程被杀后，这个闹钟是「把 App 拉回来」的最后一道保险。
 */
class WatchdogReceiver : BroadcastReceiver() {

    companion object {
        private const val INTERVAL_MS = 10 * 60 * 1000L
        private const val REQ = 3001

        fun schedule(ctx: Context) = arm(ctx, INTERVAL_MS)

        fun arm(ctx: Context, delayMs: Long) {
            try {
                val am = ctx.getSystemService(AlarmManager::class.java) ?: return
                val pi = PendingIntent.getBroadcast(
                    ctx, REQ, Intent(ctx, WatchdogReceiver::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                // 用非精确闹钟，避免申请 SCHEDULE_EXACT_ALARM 权限
                am.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    System.currentTimeMillis() + delayMs,
                    pi
                )
            } catch (_: Exception) {
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        Core.init(context)
        Core.log("看门狗唤醒：确认服务存活")
        RoamService.startFromBackground(context)
        EnsureAliveJobService.ensureScheduled(context)
        schedule(context)
    }
}