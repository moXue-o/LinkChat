package com.example.roamkeep.ui.navigation

/** 路由统一放这里：主页就是聊天页，其余是二级页面。 */
object Routes {
    /** 主页：当前好友的聊天（抽屉可滑出切换会话） */
    const val CHAT = "chat"
    const val PROFILE = "profile"
    const val SETTINGS = "settings"
    const val DIAGNOSTICS = "diagnostics"
    /** 独立交友页：蓝牙面对面配对（我的码 / 扫一扫 / 好友列表） */
    const val FRIENDS = "friends"
}
