package com.example.roamkeep

import android.content.pm.PackageManager

/**
 * Shizuku / Stellar 可选强化。
 *
 * Stellar 是 Shizuku 的增强分支，保留了我们需要的 newProcess（直接跑特权进程），
 * 并额外提供「双进程互守」「伴随启动」。它内置 Shizuku 兼容层，
 * 所以下面这套代码在官方 Shizuku 和 Stellar 上都能用。
 *
 * 没有 Shizuku 时一切照常，只是少了这一层强化。
 */
object ShizukuManager {

    private const val GUARD_PID = "/data/local/tmp/roamguard.pid"

    @Volatile var available = false
        private set
    @Volatile var granted = false
        private set

    fun refresh() {
        available = try {
            rikka.shizuku.Shizuku.pingBinder()
        } catch (_: Throwable) {
            false
        }
        granted = try {
            available && rikka.shizuku.Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
    }

    fun requestPermission() {
        refresh()
        if (!available) {
            Core.log("Shizuku 未运行：请先安装并启动 Shizuku（或 Stellar），再回来授权")
            return
        }
        try {
            rikka.shizuku.Shizuku.requestPermission(4001)
            Core.log("已弹出 Shizuku 授权请求，请在弹窗中允许")
        } catch (e: Throwable) {
            Core.log("Shizuku 授权请求失败：${e.message}")
        }
    }

    /** 待机桶设为活跃 + 允许后台运行 + 加入 Doze 白名单。 */
    fun applyKeepAlive(pkg: String): Int {
        if (!ensureGranted()) return 0
        val commands = listOf(
            "am set-standby-bucket $pkg active",
            "appops set $pkg RUN_ANY_IN_BACKGROUND allow",
            "dumpsys deviceidle whitelist +$pkg"
        )
        var ok = 0
        for (cmd in commands) {
            val code = exec(cmd)
            if (code == 0) ok++
            Core.log("shizuku> $cmd  ${if (code == 0) "成功" else "失败($code)"}")
        }
        return ok
    }

    /**
     * 在 shell 侧留一个守护循环：即使 App 被划掉、进程被杀，
     * 它也会在 20 秒内把服务拉回来。这是「划掉后依然运行」最有效的一招。
     */
    fun startShellGuard(pkg: String) {
        if (!ensureGranted()) return
        stopShellGuard()
        val loop = "while true; do " +
            "if ! pidof $pkg >/dev/null 2>&1; then " +
            "am start-foreground-service --user 0 -n $pkg/.RoamService --ez promote true >/dev/null 2>&1; " +
            "fi; sleep 20; done"
        val cmd = "($loop) >/dev/null 2>&1 & echo \$! > $GUARD_PID"
        val code = exec(cmd)
        Core.log("shizuku> 启动 shell 守护  ${if (code == 0) "成功（20 秒内自动拉起被杀的进程）" else "失败($code)"}")
    }

    fun stopShellGuard() {
        if (!granted) return
        exec("if [ -f $GUARD_PID ]; then kill \$(cat $GUARD_PID) 2>/dev/null; rm -f $GUARD_PID; fi")
    }

    private fun ensureGranted(): Boolean {
        refresh()
        if (!granted) {
            Core.log("Shizuku 未授权，强化保活未生效")
            return false
        }
        return true
    }

    /**
     * 通过 Shizuku 服务直接开一个 shell 进程。
     * Shizuku 13 的便捷方法不是公开 API，这里走它公开的 IShizukuService.newProcess。
     */
    private fun exec(cmd: String): Int {
        return try {
            val binder = rikka.shizuku.Shizuku.getBinder() ?: return -1
            val service = moe.shizuku.server.IShizukuService.Stub.asInterface(binder)
            val proc = service.newProcess(arrayOf("sh", "-c", cmd), null, null)
            proc.waitFor()
        } catch (e: Throwable) {
            Core.log("执行失败：${e.message}")
            -1
        }
    }
}