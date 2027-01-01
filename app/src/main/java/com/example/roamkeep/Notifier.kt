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
        val existing = nm.getNotificationChannel(CHANNEL)
        if (existing != null) {
            if (existing.importance == NotificationManager.IMPORTANCE_NONE) {
                Core.log("消息通知渠道被系统关闭了，请到系统设置里重新打开本应用的通知")
            }
            return
        }
        val sound = android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_NOTIFICATION)
        val attrs = android.media.AudioAttributes.Builder()
            .setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "新消息", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "收到好友消息时提醒，可直接在通知栏回复"
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 300, 150, 300)
                enableLights(true)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
                if (sound != null) setSound(sound, attrs)
            }
        )
    }

    fun incoming(ctx: Context, name: String, text: String, peerId: String = "") {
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
            if (peerId.isNotEmpty()) putExtra("peerId", peerId)
        }
        val contentPi = PendingIntent.getActivity(
            ctx, id, open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val replyIntent = Intent(ctx, ReplyReceiver::class.java)
            .putExtra("nid", id)
            .putExtra("name", name)
            .putExtra("peerId", peerId)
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
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setVibrate(longArrayOf(0, 300, 150, 300))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setWhen(System.currentTimeMillis())
            .setShowWhen(true)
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

    /** 回到前台时清掉所有消息通知（不动保活那条 2001）。界面进程和后台进程都可以调用。 */
    fun clearAll(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        try {
            // 通知由 :net 进程发出，界面进程内存里没有 id 集合，这里按系统里的活跃通知逐条撤掉
            for (sbn in nm.activeNotifications) {
                if (sbn.id == 2001) continue
                try {
                    nm.cancel(sbn.id)
                } catch (_: Exception) {
                }
            }
        } catch (_: Throwable) {
        }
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