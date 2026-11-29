package com.example.roamkeep

import android.content.pm.ActivityInfo
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import com.journeyapps.barcodescanner.CaptureActivity

/**
 * 扫码界面：沿用 ZXing 的相机与解码，只把画面换成 App 自己的深色样式
 * （四周压暗、圆角取景框、蓝色角标、底部「取消」）。
 */
class PortraitCaptureActivity : CaptureActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT

        // 盖住 ZXing 自带的取景框；按资源名查找，避免依赖库里的 R 常量
        hideLibraryView("zxing_viewfinder_view")
        hideLibraryView("zxing_status_text_view")

        val overlay = layoutInflater.inflate(R.layout.scan_overlay, null)
        addContentView(
            overlay,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        overlay.findViewById<View>(R.id.btnScanCancel).setOnClickListener { finish() }
    }

    private fun hideLibraryView(name: String) {
        val id = resources.getIdentifier(name, "id", packageName)
        if (id != 0) findViewById<View>(id)?.visibility = View.GONE
    }
}