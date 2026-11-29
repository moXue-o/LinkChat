package com.example.roamkeep

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 聊天气泡列表：文字气泡、图片/文件卡片、系统提示。 */
class ChatAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        private const val T_MINE = 0
        private const val T_PEER = 1
        private const val T_SYS = 2
        private const val T_MEDIA_MINE = 3
        private const val T_MEDIA_PEER = 4
        private val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())

        /** 缩略图缓存：同一个文件不重复解码。 */
        private val thumbs = HashMap<String, Bitmap?>()
    }

    /** 点图片/文件时回调（由 Activity 负责用系统应用打开）。 */
    var onOpen: ((ChatMsg) -> Unit)? = null

    private var items: List<ChatMsg> = emptyList()

    fun submit(list: List<ChatMsg>) {
        items = list
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun getItemViewType(position: Int): Int {
        val m = items[position]
        // 图片/文件即使失败也留在气泡里，只在副标题标红，别掉成一行灰色系统字
        if (m.kind != KIND_TEXT) return if (m.mine) T_MEDIA_MINE else T_MEDIA_PEER
        return when {
            !m.ok -> T_SYS
            m.mine -> T_MINE
            else -> T_PEER
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            T_MINE -> BubbleHolder(inflater.inflate(R.layout.item_msg_mine, parent, false))
            T_PEER -> BubbleHolder(inflater.inflate(R.layout.item_msg_peer, parent, false))
            T_MEDIA_MINE -> MediaHolder(inflater.inflate(R.layout.item_msg_media_mine, parent, false))
            T_MEDIA_PEER -> MediaHolder(inflater.inflate(R.layout.item_msg_media_peer, parent, false))
            else -> SysHolder(inflater.inflate(R.layout.item_msg_sys, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val m = items[position]
        when (holder) {
            is BubbleHolder -> {
                holder.text.text = m.text
                holder.time.text = fmt.format(Date(m.at))
            }
            is MediaHolder -> bindMedia(holder, m)
            is SysHolder -> {
                holder.text.text =
                    if (m.state.isNotEmpty()) "${m.text}（${m.state}）" else m.text
            }
        }
    }

    private fun bindMedia(holder: MediaHolder, m: ChatMsg) {
        val image = m.kind == KIND_IMAGE
        val bmp = if (image) thumb(m.path) else null
        val meta = metaText(m)
        if (bmp != null) {
            holder.media.setImageBitmap(bmp)
            holder.media.visibility = View.VISIBLE
            holder.fileRow.visibility = View.GONE
            holder.imgMeta.visibility = View.VISIBLE
            holder.imgMeta.text = meta
            holder.imgMeta.setTextColor(metaColor(holder.itemView.context, m))
        } else {
            holder.media.visibility = View.GONE
            holder.imgMeta.visibility = View.GONE
            holder.fileRow.visibility = View.VISIBLE
            holder.name.text = if (image) "图片" else m.name.ifEmpty { "文件" }
            holder.meta.text = meta
            holder.meta.setTextColor(metaColor(holder.itemView.context, m))
        }
        holder.time.text = fmt.format(Date(m.at))
        // 只有点在卡片本身上才打开；点这一行的空白处不响应
        holder.card.setOnClickListener { onOpen?.invoke(m) }
    }

    private fun metaText(m: ChatMsg): String {
        val parts = ArrayList<String>()
        FileTransfer.humanSize(m.size).takeIf { it.isNotEmpty() }?.let { parts.add(it) }
        m.state.takeIf { it.isNotEmpty() }?.let { parts.add(it) }
        return parts.joinToString(" · ")
    }

    private fun metaColor(ctx: android.content.Context, m: ChatMsg): Int = when {
        !m.ok -> ContextCompat.getColor(ctx, R.color.bad)
        m.mine -> 0xD9FFFFFF.toInt()
        else -> ContextCompat.getColor(ctx, R.color.ink2)
    }

    private fun thumb(path: String): Bitmap? {
        if (path.isEmpty()) return null
        thumbs[path]?.let { return it }
        val bmp = try {
            val f = File(path)
            if (!f.exists()) {
                null
            } else {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(path, bounds)
                var sample = 1
                while (bounds.outWidth / sample > 720 || bounds.outHeight / sample > 720) sample *= 2
                BitmapFactory.decodeFile(
                    path,
                    BitmapFactory.Options().apply { inSampleSize = sample }
                )
            }
        } catch (_: Exception) {
            null
        }
        // 只缓存成功的：接收中的图片还写一半，解码失败，等传完再解
        if (bmp != null) thumbs[path] = bmp
        return bmp
    }

    class BubbleHolder(v: View) : RecyclerView.ViewHolder(v) {
        val text: TextView = v.findViewById(R.id.tvBubble)
        val time: TextView = v.findViewById(R.id.tvTime)
    }

    class MediaHolder(v: View) : RecyclerView.ViewHolder(v) {
        val card: View = v.findViewById(R.id.cardMedia)
        val media: ImageView = v.findViewById(R.id.ivMedia)
        val imgMeta: TextView = v.findViewById(R.id.tvImgMeta)
        val fileRow: View = v.findViewById(R.id.llFileRow)
        val name: TextView = v.findViewById(R.id.tvFileName)
        val meta: TextView = v.findViewById(R.id.tvFileMeta)
        val time: TextView = v.findViewById(R.id.tvTime)
    }

    class SysHolder(v: View) : RecyclerView.ViewHolder(v) {
        val text: TextView = v.findViewById(R.id.tvSys)
    }
}