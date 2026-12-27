package com.example.roamkeep.ui.util

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.example.roamkeep.ChatMsg
import com.example.roamkeep.Core
import com.example.roamkeep.FileTransfer
import java.io.File

/**
 * 图片/文件的打开与发送前检查。
 * 打开一律走 FileProvider，不暴露 file:// 路径。
 */

/** 当前是否有可用通道收图片/文件。没有时返回给用户看的原因。 */
fun fileSendBlockReason(): String? {
    if (Core.activePeerId.isEmpty()) return "先添加好友，再发图片或文件"
    val tcp = Core.tcpChat?.connected == true
    val udp = Core.engine?.hasPeer() == true
    if (!tcp && !udp) {
        Core.tcpChat?.retryNow()
        return "还没连上对方，等连接建立后再发"
    }
    return null
}

/** 点开图片/文件：交给系统里对应的应用。返回失败原因，null 表示已打开。 */
fun openChatMedia(context: Context, m: ChatMsg): String? {
    if (m.state.isNotEmpty()) return "还在传输中：${m.state}"
    if (m.path.isEmpty()) return "这个文件没有存在本机"
    val f = File(m.path)
    if (!f.exists()) return "文件已经被清理掉了"
    return try {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", f)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, FileTransfer.mimeOf(m.name.ifEmpty { f.name }))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(intent)
        null
    } catch (e: Exception) {
        Core.log("打开文件失败：${e.message}")
        "手机上没有能打开它的应用"
    }
}