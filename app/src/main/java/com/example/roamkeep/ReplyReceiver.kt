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
        val text = RemoteInput.getResultsFromIntent(intent)
            ?.getCharSequence(KEY_REPLY)?.toString()?.trim().orEmpty()
        if (text.isEmpty()) {
            Notifier.clear(context, id)
            return
        }

        Core.init(context)
        Thread({
            val err = Chat.send(text)
            if (err != null) {
                // 发不出去就把通知留着，别让用户以为已经发出去了
                Core.log("通知栏回复失败：$err")
            } else {
                Notifier.clear(context, id)
            }
        }, "notif-reply").start()
    }
}