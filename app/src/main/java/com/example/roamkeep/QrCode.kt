package com.example.roamkeep

import android.app.Activity
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.util.EnumMap

/** 二维码生成与展示。 */
object QrCode {

    fun bitmap(text: String, sizePx: Int): Bitmap {
        val hints = EnumMap<EncodeHintType, Any>(EncodeHintType::class.java)
        hints[EncodeHintType.MARGIN] = 1
        hints[EncodeHintType.CHARACTER_SET] = "UTF-8"
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.RGB_565)
        for (x in 0 until sizePx) for (y in 0 until sizePx) {
            bmp.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
        }
        return bmp
    }

    /** 网页版同款的圆角弹窗：标题、二维码卡片、说明、右下角两个文字按钮。 */
    fun showDialog(activity: Activity, payload: String, title: String, message: String) {
        val bmp = try {
            bitmap(payload, 600)
        } catch (_: Exception) {
            return
        }
        val view = activity.layoutInflater.inflate(R.layout.dialog_my_qr, null)
        view.findViewById<TextView>(R.id.tvQrTitle).text = title
        view.findViewById<TextView>(R.id.tvQrTip).text = message
        view.findViewById<ImageView>(R.id.ivQr).setImageBitmap(bmp)

        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(view)
        dialog.setCanceledOnTouchOutside(true)

        view.findViewById<View>(R.id.btnCloseQr).setOnClickListener { dialog.dismiss() }
        view.findViewById<View>(R.id.btnCopyQr).setOnClickListener {
            val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("linkchat", payload))
            Toast.makeText(activity, "已复制", Toast.LENGTH_SHORT).show()
        }

        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.5f)
            val width = (activity.resources.displayMetrics.density * 300).toInt()
            setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.CENTER)
        }
    }
}