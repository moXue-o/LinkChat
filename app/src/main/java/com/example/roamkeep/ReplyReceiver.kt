package com.example.roamkeep

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput

/** 通知栏「直接回复」的落点：拿到文字就走正常发送流程。 */
class ReplyReceiver : BroadcastReceiver() {

    companion object {
        const val KEY_REPLY = "rk_reply_text"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra("nid", 0)
        val peerId = intent.getStringExtra("peerId").orEmpty()
        val text = RemoteInput.getResultsFromIntent(intent)
            ?.getCharSequence(KEY_REPLY)?.toString()?.trim().orEmpty()
        if (text.isEmpty()) {
            Notifier.clear(context, id)
            return
        }

        // 通知回复是异步发送的：用 goAsync 让系统在发送完成前别回收这个广播进程
        val pending = goAsync()
        val app = context.applicationContext
        Thread({
            try {
                Core.init(app)
                // 划掉后台后，部分系统（如华为）会把 :net 进程/保活服务一起清掉：
                // 这时通知栏回复拉起的是一个全新的 :net 进程，RoamEngine/TcpChat/Secure 密钥都还没初始化，
                // 直接 Chat.send 会失败（“还没配对”/“服务还没就绪”）。先确保网络服务启动并等它初始化好再发。
                ensureNetworkReady(app, peerId)
                val pid = peerId.ifEmpty { Core.activePeerId }
                val err = Chat.send(text, pid)
                if (err != null) {
                    Core.log("通知栏回复失败：$err")
                } else {
                    Notifier.clear(app, id)
                }
            } catch (e: Throwable) {
                Core.log("通知栏回复异常：${e.javaClass.simpleName}: ${e.message ?: ""}")
            } finally {
                try { pending.finish() } catch (_: Exception) {}
            }
        }, "notif-reply").start()
    }

    /** 确保 :net 的网络服务已经起来，并且引擎、好友密钥、对方地址都已就绪。 */
    private fun ensureNetworkReady(app: Context, peerId: String) {
        val want = peerId.ifEmpty { Core.activePeerId }
        if (want.isEmpty()) return
        if (ready(want)) return
        // 后台广播里优先用前台服务方式拉起，RoamService 会在 1 秒后自动撤掉拉起用的临时通知
        try {
            RoamService.startFromBackground(app)
        } catch (_: Exception) {
        }
        val startAt = System.currentTimeMillis()
        val deadline = startAt + 9000L
        var retriedNormal = false
        while (System.currentTimeMillis() < deadline) {
            if (ready(want)) return
            // 3 秒后服务仍没起来（前台服务启动被系统限制等），再试一次普通启动
            if (!retriedNormal && System.currentTimeMillis() - startAt >= 3000L) {
                retriedNormal = true
                if (Core.engine == null && Core.tcpChat == null) {
                    try {
                        RoamService.start(app)
                    } catch (_: Exception) {
                    }
                }
            }
            try {
                Thread.sleep(100)
            } catch (_: InterruptedException) {
                return
            }
        }
    }

    private fun ready(peerId: String): Boolean {
        val eng = Core.engine
        return eng != null && Secure.hasKeyFor(peerId) && eng.hasPeer(peerId)
    }
}
