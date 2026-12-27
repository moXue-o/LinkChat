package com.example.roamkeep.ui.util

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.File

/** 解码后的本地图片：位图 + 按原图比例算好的显示尺寸（dp）。 */
data class LocalImage(
    val bitmap: Bitmap,
    val widthDp: Float,
    val heightDp: Float
)

/**
 * 聊天图片内存缓存。
 * key = 路径 + 最后修改时间 + 目标像素尺寸；上限 24MB 且不超过堆的 1/8。
 * 只在 IO 线程调用：采样解码，滚动回来直接复用位图，不再重复解码。
 */
object ImageCache {
    private val maxBytes: Int = run {
        val heapCap = Runtime.getRuntime().maxMemory() / 8L
        minOf(24L * 1024 * 1024, heapCap).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    private val lru = object : LruCache<String, Bitmap>(maxBytes) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    /** 按「不超过 190dp 宽 / 240dp 高，最窄 96dp」采样解码。 */
    fun load(path: String, density: Float): LocalImage? {
        if (path.isEmpty()) return null
        val file = File(path)
        if (!file.exists()) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            val srcW = bounds.outWidth
            val srcH = bounds.outHeight
            if (srcW <= 0 || srcH <= 0) return null

            val maxWidthDp = 190f
            val maxHeightDp = 240f
            val minWidthDp = 96f

            // 小图不放大（低于 96dp 时抬到 96dp 保证可见），再按高度上限按比例收一次
            var displayW = (srcW / density).coerceIn(minWidthDp, maxWidthDp)
            var displayH = displayW * srcH / srcW
            if (displayH > maxHeightDp) {
                displayH = maxHeightDp
                displayW = displayH * srcW / srcH
            }
            val targetW = (displayW * density).toInt().coerceAtLeast(1)
            val targetH = (displayH * density).toInt().coerceAtLeast(1)

            val key = "${file.absolutePath}|${file.lastModified()}|${targetW}x$targetH"
            lru.get(key)?.let { return LocalImage(it, displayW, displayH) }

            var sample = 1
            while (srcW / (sample * 2) >= targetW && srcH / (sample * 2) >= targetH) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = BitmapFactory.decodeFile(path, opts) ?: return null
            lru.put(key, bmp)
            LocalImage(bmp, displayW, displayH)
        } catch (_: Throwable) {
            null
        }
    }
}
