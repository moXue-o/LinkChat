package com.example.roamkeep.ui.util

import android.content.Context
import android.widget.Toast

/** 轻量提示。扫码已改为交友页内嵌相机，不再跳转独立扫码页。 */
fun Context.toast(msg: String) {
    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
