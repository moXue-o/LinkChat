package com.example.roamkeep

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context

/**
 * 参考 Stellar 的 WorkManager 保活思路（不引入 WorkManager 依赖，直接用系统 JobScheduler）：
 *  - 持久化周期任务（15 分钟一次，重启后仍有效）；
 *  - 要求有网络时才执行；
 *  - 执行时检查后台服务是否存活，不在就拉起来，并补一次看门狗。
 *
 * 和 RoamService 一起跑在独立的 :net 进程里，所以能直接看到 Core.serviceAlive。
 */
class EnsureAliveJobService : JobService() {

    companion object {
        private const val JOB_ID = 4101
        private const val PERIOD_MS = 15 * 60 * 1000L

        fun ensureScheduled(ctx: Context) {
            try {
                val js = ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
                if (js.getPendingJob(JOB_ID) != null) return
                val job = JobInfo.Builder(JOB_ID, ComponentName(ctx, EnsureAliveJobService::class.java))
                    .setPeriodic(PERIOD_MS)
                    .setPersisted(true)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .build()
                js.schedule(job)
            } catch (_: Throwable) {
            }
        }
    }

    override fun onStartJob(params: JobParameters?): Boolean {
        try {
            Core.init(this)
            if (!Core.serviceAlive) {
                // 被系统清掉后由周期任务尝试拉起（Android 12+ 后台启动前台服务可能被拦，成功与否交给系统决定）
                RoamService.startFromBackground(this)
            }
            WatchdogReceiver.schedule(this)
            EnsureAliveJobService.ensureScheduled(this)
        } catch (_: Throwable) {
        }
        // 给服务一点启动时间再收尾（同一 :net 进程里启动后 Core.serviceAlive 会变 true）
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            jobFinished(params, false)
        }, 1200L)
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean = true
}
