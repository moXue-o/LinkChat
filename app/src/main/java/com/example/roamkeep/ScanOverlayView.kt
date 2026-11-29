package com.example.roamkeep

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator

/**
 * 扫码取景遮罩：四周压暗、中间挖一个圆角方孔，画四个蓝色角标和来回移动的扫描线。
 * 全部自绘，不依赖 ZXing 自带的取景框样式。
 */
class ScanOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val d = resources.displayMetrics.density
    private val hole = 250 * d
    private val radius = 16 * d
    private val corner = 36 * d
    private val stroke = 3 * d

    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xD90B0D12.toInt() }
    private val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = stroke
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0xFF5B7CFF.toInt()
    }
    private val laserPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCC5B7CFF.toInt()
    }
    private val box = RectF()
    private val path = Path()
    private var progress = 0f

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1700
        repeatMode = ValueAnimator.REVERSE
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            progress = it.animatedValue as Float
            invalidate()
        }
        start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val left = (width - hole) / 2f
        val top = (height - hole) / 2f
        box.set(left, top, left + hole, top + hole)

        // 先铺一层暗色，再把中间的方孔擦出来
        val layer = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)
        canvas.drawColor(maskPaint.color)
        canvas.drawRoundRect(box, radius, radius, clearPaint)
        canvas.restoreToCount(layer)

        drawCorners(canvas)
        val y = box.top + 10 * d + (box.height() - 20 * d) * progress
        canvas.drawRoundRect(
            box.left + 12 * d, y, box.right - 12 * d, y + 2 * d, d, d, laserPaint
        )
    }

    private fun drawCorners(canvas: Canvas) {
        val c = corner
        val r = radius
        // 左上
        path.reset()
        path.moveTo(box.left, box.top + c)
        path.lineTo(box.left, box.top + r)
        path.quadTo(box.left, box.top, box.left + r, box.top)
        path.lineTo(box.left + c, box.top)
        canvas.drawPath(path, framePaint)
        // 右上
        path.reset()
        path.moveTo(box.right - c, box.top)
        path.lineTo(box.right - r, box.top)
        path.quadTo(box.right, box.top, box.right, box.top + r)
        path.lineTo(box.right, box.top + c)
        canvas.drawPath(path, framePaint)
        // 左下
        path.reset()
        path.moveTo(box.left, box.bottom - c)
        path.lineTo(box.left, box.bottom - r)
        path.quadTo(box.left, box.bottom, box.left + r, box.bottom)
        path.lineTo(box.left + c, box.bottom)
        canvas.drawPath(path, framePaint)
        // 右下
        path.reset()
        path.moveTo(box.right - c, box.bottom)
        path.lineTo(box.right - r, box.bottom)
        path.quadTo(box.right, box.bottom, box.right, box.bottom - r)
        path.lineTo(box.right, box.bottom - c)
        canvas.drawPath(path, framePaint)
    }
}