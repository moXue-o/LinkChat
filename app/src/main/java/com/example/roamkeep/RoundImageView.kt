package com.example.roamkeep

import android.content.Context
import android.graphics.Canvas
import android.graphics.Path
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatImageView

/** 圆角图片：聊天里发的图片按 12dp 圆角裁切，和气泡风格一致。 */
class RoundImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : AppCompatImageView(context, attrs) {

    private val radius = 12 * resources.displayMetrics.density
    private val path = Path()

    override fun onDraw(canvas: Canvas) {
        if (width == 0 || height == 0) {
            super.onDraw(canvas)
            return
        }
        path.reset()
        path.addRoundRect(
            0f, 0f, width.toFloat(), height.toFloat(),
            radius, radius, Path.Direction.CW
        )
        val save = canvas.save()
        canvas.clipPath(path)
        super.onDraw(canvas)
        canvas.restoreToCount(save)
    }
}