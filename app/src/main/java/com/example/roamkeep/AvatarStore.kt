package com.example.roamkeep

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.Base64
import java.io.File
import java.io.FileOutputStream

/**
 * 本机头像的保存与读取。
 *
 * 选中的图片会被居中裁成正方形并缩到 192×192 的 JPEG，存在应用私有目录；
 * 会合文件里携带这张小图的 base64，对方读到后就能显示你的头像。
 */
object AvatarStore {
    private const val FILE_NAME = "avatar.jpg"
    private const val TARGET = 192
    private const val QUALITY = 80

    fun localFile(ctx: Context): File = File(ctx.filesDir, FILE_NAME)

    fun hasAvatar(ctx: Context): Boolean = localFile(ctx).let { it.exists() && it.length() > 0L }

    /** 读取本机头像位图（用于资料页大头像）；没有设置过返回 null。 */
    fun loadLocal(ctx: Context): Bitmap? {
        return try {
            val f = localFile(ctx)
            if (!f.exists()) null else BitmapFactory.decodeFile(f.absolutePath)
        } catch (_: Throwable) {
            null
        }
    }

    /** 生成随会合文件发布的头像数据（base64 JPEG）；没设置头像返回空串。 */
    fun publishB64(ctx: Context): String {
        return try {
            val f = localFile(ctx)
            if (!f.exists() || f.length() <= 0L) return ""
            Base64.encodeToString(f.readBytes(), Base64.NO_WRAP)
        } catch (_: Throwable) {
            ""
        }
    }

    /** 从系统选图结果保存头像：解码（按需降采样并处理旋转）→ 居中裁方 → 缩到 192 → 写文件 → 触发同步。 */
    fun saveFromUri(ctx: Context, uri: Uri): Boolean {
        return try {
            val resolver = ctx.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false
            var sample = 1
            val minSide = minOf(bounds.outWidth, bounds.outHeight)
            while (minSide / (sample * 2) >= TARGET) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = resolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            } ?: return false

            // 处理相机照片的 EXIF 旋转
            val orientation = try {
                resolver.openInputStream(uri)?.use {
                    ExifInterface(it).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    )
                } ?: ExifInterface.ORIENTATION_NORMAL
            } catch (_: Throwable) {
                ExifInterface.ORIENTATION_NORMAL
            }
            val rotated = rotateByExif(decoded, orientation)

            val side = minOf(rotated.width, rotated.height)
            if (side <= 0) return false
            val x = (rotated.width - side) / 2
            val y = (rotated.height - side) / 2
            val square = Bitmap.createBitmap(rotated, x, y, side, side)
            val scaled = if (square.width == TARGET) square
            else Bitmap.createScaledBitmap(square, TARGET, TARGET, true)

            val target = localFile(ctx)
            val tmp = File(ctx.filesDir, "$FILE_NAME.tmp")
            FileOutputStream(tmp).use { out ->
                if (!scaled.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)) return false
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            // 通知后台 :net 进程重新读取头像并立刻同步给对方
            Remote.refreshAvatar()
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun rotateByExif(src: Bitmap, orientation: Int): Bitmap {
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> return src
        }
        return try {
            val matrix = Matrix().apply { postRotate(degrees) }
            Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
        } catch (_: Throwable) {
            src
        }
    }
}
