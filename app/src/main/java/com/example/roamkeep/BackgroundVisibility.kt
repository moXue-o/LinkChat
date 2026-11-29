package com.example.roamkeep

import android.app.ActivityManager
import android.content.Context

/**
 * 把本应用的任务标记为「不出现在最近任务里」。
 * 实现方式与 Stellar 的 BackgroundVisibilityUtils 一致：
 * 遍历当前 App 的所有 task，设置 excludeFromRecents。
 */
object BackgroundVisibility {

    fun apply(context: Context, hidden: Boolean) {
        val am = context.getSystemService(ActivityManager::class.java) ?: return
        for (task in am.appTasks) {
            try {
                task.setExcludeFromRecents(hidden)
            } catch (e: Exception) {
                // 个别系统不给普通应用这个权限，失败也不影响消息收发
                Core.log("设置最近任务隐藏失败：${e.javaClass.simpleName}")
            }
        }
    }
}