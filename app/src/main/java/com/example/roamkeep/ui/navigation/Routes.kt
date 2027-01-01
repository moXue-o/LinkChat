package com.example.roamkeep.ui.navigation

/** 路由统一放这里：主页是会话列表（底栏三个 tab），聊天/设置/诊断是二级页面。 */
object Routes {
    /** 主页：会话列表 + 底部悬浮胶囊导航 */
    const val HOME = "home"
    const val CHAT = "chat"
    const val PROFILE = "profile"
    /** 聊天页右上角三个点进入的好友信息页 */
    const val FRIEND_INFO = "friend_info"
    const val SETTINGS = "settings"
    const val DIAGNOSTICS = "diagnostics"
    /** 设备 tab：占位页（当前功能还未完成） */
    const val DEVICES = "devices"
    /** 好友管理：蓝牙面对面配对（我的码 / 扫一扫 / 好友列表），聊天页/设置页/添加好友入口进入 */
    const val FRIENDS = "friends"
}
