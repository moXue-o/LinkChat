package com.example.roamkeep

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput

/**
 * 后台收到消息时的通知，带「直接回复」输入框。
 * 只管理自己这一条渠道的通知，不碰保活通知。
 */
object Notifier {

    private const val CHANNEL = "rk_msg"
    private val active = java.util.Collections.synchronizedSet(HashSet<Int>())

    private fun channel(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL) != null) return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "新消息", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "收到好友消息时提醒，可直接在通知栏回复"
                enableVibration(true)
            }
        )
    }

    fun incoming(ctx: Context, name: String, text: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
            != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            Core.log("通知没有权限，消息提醒被系统拦下了（去系统设置里允许通知）")
            return
        }
        channel(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        val id = name.hashCode()

        val open = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPi = PendingIntent.getActivity(
            ctx, id, open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val replyIntent = Intent(ctx, ReplyReceiver::class.java)
            .putExtra("nid", id)
            .putExtra("name", name)
        val replyPi = PendingIntent.getBroadcast(
            ctx, id, replyIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )

        val remote = RemoteInput.Builder(ReplyReceiver.KEY_REPLY)
            .setLabel("回复 $name")
            .build()
        val action = NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_send, "回复", replyPi
        ).addRemoteInput(remote).build()

        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle(name)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setContentIntent(contentPi)
            .addAction(action)
            .build()

        try {
            nm.notify(id, n)
            active.add(id)
        } catch (e: Exception) {
            Core.log("发通知失败：${e.javaClass.simpleName}")
        }
    }

    fun clear(ctx: Context, id: Int) {
        active.remove(id)
        try {
            ctx.getSystemService(NotificationManager::class.java)?.cancel(id)
        } catch (_: Exception) {
        }
    }

    /** 回到前台时清掉所有消息通知（不动保活那条）。 */
    fun clearAll(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        synchronized(active) {
            for (id in active.toList()) {
                try {
                    nm.cancel(id)
                } catch (_: Exception) {
                }
            }
            active.clear()
        }
    }
}