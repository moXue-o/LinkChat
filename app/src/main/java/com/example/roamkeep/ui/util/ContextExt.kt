package com.example.roamkeep.ui.util

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper

/** Compose 里拿 Activity 用：系统栏适配等需要 Activity 的场景。 */
fun Context.findActivity(): Activity? {
    var ctx: Context? = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}