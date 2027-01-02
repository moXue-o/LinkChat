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
            // MIUI / HyperOS 的「自启动」AppOps（10008），允许应用被 shell / 闹钟 / 服务拉起
            "appops set $pkg 10008 allow",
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
     * 在 shell 侧留一个守护循环（参考 Stellar 的守护思路，但守护的是我们的 App）：
     * 每 5 秒检查一次进程，App 被杀就立刻让 shell 帮忙拉起 :net 后台服务。
     * shell 身份不受普通 App 的后台启动限制。
     */
    fun startShellGuard(pkg: String) {
        if (!ensureGranted()) return
        // 已有新版守护存活就直接复用：每次打开 App 都杀旧重建会留下几秒空窗，
        // 万一用户正好在这几秒里划掉最近任务，就没有守护拉起服务了。
        val existing = "if [ -f $GUARD_PID ]; then " +
            "p=\$(cat $GUARD_PID 2>/dev/null); " +
            "if [ -n \"\$p\" ] && [ -d /proc/\$p ] && grep -q ReviveActivity /proc/\$p/cmdline 2>/dev/null " +
            "&& grep -q \"roamguard_v2\" /proc/\$p/cmdline 2>/dev/null; then exit 0; fi; " +
            "kill \$p 2>/dev/null; rm -f $GUARD_PID; fi; exit 1"
        if (exec(existing) == 0) {
            Core.log("shizuku> shell 守护已在运行，无需重建")
            return
        }
        // 只检查后台网络进程 :net 是否存在。
        // 注意：HyperOS / MIUI 会拦截 shell 直接 start-service / start-foreground-service
        // （WakePathChecker + Android 后台启动限制），所以改成先补上 MIUI 自启动权限，
        // 再显式启动透明 ReviveActivity，由它在前台身份下把 RoamService 拉起来（不显示界面）。
        val loop = "cnt=0; while true; do " +
            "if ! ps -A | grep -q \"$pkg:net\"; then " +
            "appops set $pkg 10008 allow >/dev/null 2>&1; " +
            "appops set $pkg RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1; " +
            "am set-standby-bucket $pkg active >/dev/null 2>&1; " +
            "dumpsys deviceidle whitelist +$pkg >/dev/null 2>&1; " +
            "am start --user 0 -n $pkg/.ReviveActivity >/dev/null 2>&1; " +
            "fi; " +
            // 移动数据缺 IPv6 默认路由自愈：无 Wi-Fi、移动数据开着、移动网卡有全局 IPv6 地址
            // 却没有 ::/0 默认路由时（部分 5G 拨号会话会出现），连续确认 3 次后自动重拨移动数据。
            "if [ -d /sys/class/net/ccmni0 ] || [ -d /sys/class/net/ccmni1 ] || [ -d /sys/class/net/ccmni2 ]; then " +
            "wl=\$(ip -o addr show wlan0 2>/dev/null | grep -c \"inet \"); " +
            "md=\$(settings get global mobile_data 2>/dev/null); " +
            "has6=\$(ip -6 route show table all 2>/dev/null | grep -c \"^default.*ccmni\"); " +
            "if [ \"\$wl\" = \"0\" ] && [ \"\$md\" = \"1\" ] && [ \"\$has6\" = \"0\" ] && " +
            "ip -o addr 2>/dev/null | grep -qE \"ccmni[0-9]+ +inet6 2\"; then " +
            "cnt=\$((cnt+1)); " +
            "if [ \"\$cnt\" -ge 3 ]; then " +
            "svc data disable; sleep 1; svc data enable; " +
            "echo \"\$(date) auto redial mobile data for missing IPv6 default route\" >> /data/local/tmp/roamguard_net.log; " +
            "cnt=0; sleep 25; " +
            "fi; " +
            "else cnt=0; fi; " +
            "else cnt=0; fi; " +
            "sleep 3; done # roamguard_v2"
        val cmd = "(nohup sh -c '$loop' >/dev/null 2>&1 </dev/null & echo \$! > $GUARD_PID)"
        val code = exec(cmd)
        Core.log("shizuku> 启动 shell 守护  ${if (code == 0) "成功（3 秒内自动拉起被杀的后台服务）" else "失败($code)"}")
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