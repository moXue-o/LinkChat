package com.example.roamkeep.ui.util

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/*
 * 时间与文件大小的展示文案。全部按系统地区设置，不硬编码时区。
 * SimpleDateFormat 创建成本高，按线程缓存，避免轮询时每条消息都 new 一次。
 */

private val clockFormat = ThreadLocal.withInitial { SimpleDateFormat("HH:mm", Locale.getDefault()) }
private val dayMonthFormat = ThreadLocal.withInitial { SimpleDateFormat("M月d日", Locale.getDefault()) }
private val fullDateFormat = ThreadLocal.withInitial { SimpleDateFormat("yyyy年M月d日", Locale.getDefault()) }
private val calendarLocal = ThreadLocal.withInitial { Calendar.getInstance() }

private fun isSameDay(a: Long, b: Long): Boolean {
    val ca = calendarLocal.get()!!
    ca.timeInMillis = a
    val ya = ca.get(Calendar.YEAR)
    val da = ca.get(Calendar.DAY_OF_YEAR)
    ca.timeInMillis = b
    return ya == ca.get(Calendar.YEAR) && da == ca.get(Calendar.DAY_OF_YEAR)
}

private fun isYesterday(at: Long, now: Long): Boolean {
    val c = calendarLocal.get()!!
    c.timeInMillis = now
    c.add(Calendar.DAY_OF_YEAR, -1)
    return isSameDay(at, c.timeInMillis)
}

private fun sameYear(a: Long, b: Long): Boolean {
    val ca = calendarLocal.get()!!
    ca.timeInMillis = a
    val ya = ca.get(Calendar.YEAR)
    ca.timeInMillis = b
    return ya == ca.get(Calendar.YEAR)
}

/** 会话列表右侧：今天显示时间，昨天显示「昨天」，更早显示日期。 */
fun conversationTimeText(at: Long, now: Long = System.currentTimeMillis()): String = when {
    at <= 0L -> ""
    isSameDay(at, now) -> clockFormat.get()!!.format(Date(at))
    isYesterday(at, now) -> "昨天"
    sameYear(at, now) -> dayMonthFormat.get()!!.format(Date(at))
    else -> fullDateFormat.get()!!.format(Date(at))
}

/** 聊天流里的日期分隔：今天 / 昨天 / 具体日期。 */
fun daySeparatorText(at: Long, now: Long = System.currentTimeMillis()): String = when {
    isSameDay(at, now) -> "今天"
    isYesterday(at, now) -> "昨天"
    sameYear(at, now) -> dayMonthFormat.get()!!.format(Date(at))
    else -> fullDateFormat.get()!!.format(Date(at))
}

/** 具体时刻 HH:mm。 */
fun clockText(at: Long): String =
    if (at <= 0L) "" else clockFormat.get()!!.format(Date(at))

/** 「N 秒前」这类相对时间，用于诊断页。未知返回空串。 */
fun agoText(at: Long, now: Long = System.currentTimeMillis()): String {
    if (at <= 0L) return ""
    val sec = (now - at) / 1000
    return when {
        sec < 0 -> ""
        sec < 60 -> "$sec 秒前"
        sec < 3600 -> "${sec / 60} 分钟前"
        sec < 86400 -> "${sec / 3600} 小时前"
        else -> "${sec / 86400} 天前"
    }
}

/** 文件大小：1.2 MB 这类用户看得懂的单位。 */
fun fileSizeText(bytes: Long): String {
    if (bytes <= 0L) return "未知大小"
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(Locale.getDefault(), "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024) return String.format(Locale.getDefault(), "%.1f MB", mb)
    return String.format(Locale.getDefault(), "%.2f GB", mb / 1024.0)
}
