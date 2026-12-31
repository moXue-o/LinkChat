package com.example.roamkeep

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * 透明无界面的「拉起入口」。
 *
 * HyperOS / MIUI 上，shell（Shizuku / Stellar）直接 start-service / start-foreground-service
 * 会被 WakePathChecker（自启动）和 Android 后台启动限制拦住；
 * 但显式启动一个 Activity 是允许的，而 Activity 一起进程就有了前台身份，
 * 在里面 startService 就不会再被拦。
 *
 * 这个 Activity 不设置布局、主题透明、不进最近任务，启动 RoamService 后立刻 finish。
 * 启动逻辑放在 onCreate（而不是 onResume），这样锁屏 / 息屏时也能执行。
 */
class ReviveActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            Core.init(this)
            try {
                startService(Intent(this, RoamService::class.java))
            } catch (_: Throwable) {
                RoamService.startFromBackground(this)
            }
            EnsureAliveJobService.ensureScheduled(this)
            WatchdogReceiver.schedule(this)
        } catch (_: Throwable) {
        }
        // 守护如果意外丢了，借这次拉起顺手补回来（已有存活守护时会直接跳过）
        if (Core.guardEnabled) {
            Thread({
                try {
                    Thread.sleep(600)
                    ShizukuManager.refresh()
                    if (ShizukuManager.available && ShizukuManager.granted) {
                        ShizukuManager.startShellGuard(applicationContext.packageName)
                    }
                } catch (_: Throwable) {
                }
            }, "revive-guard").start()
        }
        finish()
    }

    override fun onResume() {
        super.onResume()
        finish()
        overridePendingTransition(0, 0)
    }
}
