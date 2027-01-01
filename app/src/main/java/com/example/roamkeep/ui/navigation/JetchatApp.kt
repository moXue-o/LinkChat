package com.example.roamkeep.ui.navigation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.roamkeep.Core
import com.example.roamkeep.Remote
import com.example.roamkeep.ui.screens.AppBottomDock
import com.example.roamkeep.ui.screens.ChatScreen
import com.example.roamkeep.ui.screens.DevicesScreen
import com.example.roamkeep.ui.screens.DiagnosticsScreen
import com.example.roamkeep.ui.screens.FriendInfoScreen
import com.example.roamkeep.ui.screens.FriendsScreen
import com.example.roamkeep.ui.screens.HomeScreen
import com.example.roamkeep.ui.screens.ProfileScreen
import com.example.roamkeep.ui.screens.SettingsScreen
import com.example.roamkeep.ui.theme.JetchatTheme

/** iOS 微信风格的推入曲线：快出慢停。 */
private val IosPushEasing = CubicBezierEasing(0.32f, 0.72f, 0f, 1f)
private const val PUSH_DURATION_MS = 360
private const val PARALLAX_FRACTION = 0.28f

/**
 * 应用外壳（2026 浅蓝灰改版）：
 *  - 起始页是会话列表主页（HomeScreen），底部悬浮胶囊底栏：会话 / 设备 / 我的；
 *  - 点会话进入聊天页；设置从“我的”进入；设置里的诊断页独立跳转；
 *  - 旧的侧边抽屉、三条杠入口已移除；
 *  - 二级页（聊天/设置/好友/诊断）采用 iOS 微信式从右推入、返回右滑退出；
 *    配合 Navigation 2.8 的预测性返回支持，系统返回手势进行时页面跟手滑动，
 *    底层页面同步做 28% 视差位移。
 */
@Composable
fun JetchatApp(
    /** 从通知点进来时要直达的好友设备号；没有则为 null。 */
    pendingPeerId: String? = null,
    /** 已经处理完直达请求（切换好友并跳到聊天页），通知调用方清掉待处理值。 */
    onPeerOpened: () -> Unit = {}
) {
    var themeMode by rememberSaveable { mutableStateOf(Core.themeMode) }
    val darkTheme = when (themeMode) {
        Core.THEME_LIGHT -> false
        Core.THEME_DARK -> true
        else -> isSystemInDarkTheme()
    }

    JetchatTheme(darkTheme = darkTheme) {
        val navController = rememberNavController()
        val backStackEntry by navController.currentBackStackEntryAsState()
        val currentRoute = backStackEntry?.destination?.route
        val showDock = currentRoute == Routes.HOME ||
            currentRoute == Routes.DEVICES ||
            currentRoute == Routes.PROFILE

        // 点通知直达对应好友：切到 :net 的当前聊天对象并进入聊天页；返回回到会话列表
        LaunchedEffect(pendingPeerId) {
            val pid = pendingPeerId
            if (!pid.isNullOrEmpty()) {
                Remote.activatePeer(pid)
                if (currentRoute != Routes.CHAT) {
                    navController.navigate(Routes.CHAT) {
                        popUpTo(Routes.HOME) { inclusive = false }
                        launchSingleTop = true
                    }
                }
                onPeerOpened()
            }
        }

        // 二级页：从右推入、返回右滑退出；HOME/DEVICES/PROFILE 是底栏一级页
        fun isSecondary(route: String?): Boolean =
            route == Routes.CHAT || route == Routes.FRIEND_INFO || route == Routes.SETTINGS ||
                route == Routes.DIAGNOSTICS || route == Routes.FRIENDS

        fun selectTab(key: String) {
            when (key) {
                "home" -> if (currentRoute != Routes.HOME) {
                    navController.popBackStack(Routes.HOME, false)
                }
                "devices" -> if (currentRoute != Routes.DEVICES) {
                    navController.navigate(Routes.DEVICES) {
                        popUpTo(Routes.HOME) { inclusive = false }
                        launchSingleTop = true
                    }
                }
                "me" -> if (currentRoute != Routes.PROFILE) {
                    navController.navigate(Routes.PROFILE) {
                        popUpTo(Routes.HOME) { inclusive = false }
                        launchSingleTop = true
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
        ) {
            NavHost(
                navController = navController,
                startDestination = Routes.HOME,
                // 不再按 showDock 动态给 NavHost 加底部 padding：否则推入/返回转场中页面高度会突然变化 96dp。
                // 底栏占位由各底栏页面自己的底部留白处理（会话列表 bottom 112dp，我的页末尾 96dp）。
                modifier = Modifier.fillMaxSize(),
                // 进入二级页：新页从右侧整页推入，底层页向左退 28% 做视差
                enterTransition = {
                    if (isSecondary(targetState.destination.route)) {
                        slideInHorizontally(
                            animationSpec = tween(PUSH_DURATION_MS, easing = IosPushEasing)
                        ) { fullWidth -> fullWidth }
                    } else {
                        // 底栏一级页之间切换：淡入
                        fadeIn(animationSpec = tween(180))
                    }
                },
                exitTransition = {
                    if (isSecondary(targetState.destination.route)) {
                        slideOutHorizontally(
                            animationSpec = tween(PUSH_DURATION_MS, easing = IosPushEasing)
                        ) { fullWidth -> -(fullWidth * PARALLAX_FRACTION).toInt() }
                    } else {
                        fadeOut(animationSpec = tween(160))
                    }
                },
                // 返回：与推入严格互逆（底层页从 -28% 回到 0）
                popEnterTransition = {
                    if (isSecondary(initialState.destination.route)) {
                        slideInHorizontally(
                            animationSpec = tween(PUSH_DURATION_MS, easing = IosPushEasing)
                        ) { fullWidth -> -(fullWidth * PARALLAX_FRACTION).toInt() }
                    } else {
                        fadeIn(animationSpec = tween(180))
                    }
                },
                // 预测性返回手势进度会直接驱动这个退出转场：聊天页跟手向右滑出
                popExitTransition = {
                    if (isSecondary(initialState.destination.route)) {
                        slideOutHorizontally(
                            animationSpec = tween(PUSH_DURATION_MS, easing = IosPushEasing)
                        ) { fullWidth -> fullWidth }
                    } else {
                        fadeOut(animationSpec = tween(160))
                    }
                }
            ) {
                composable(Routes.HOME) {
                    HomeScreen(
                        onOpenChat = {
                            navController.navigate(Routes.CHAT) { launchSingleTop = true }
                        },
                        onOpenDevices = {
                            navController.navigate(Routes.FRIENDS) { launchSingleTop = true }
                        }
                    )
                }
                composable(Routes.CHAT) {
                    ChatScreen(
                        onOpenFriendInfo = {
                            navController.navigate(Routes.FRIEND_INFO) { launchSingleTop = true }
                        },
                        onOpenFriends = {
                            navController.navigate(Routes.FRIENDS) { launchSingleTop = true }
                        }
                    )
                }
                composable(Routes.FRIEND_INFO) {
                    FriendInfoScreen(onBack = { navController.popBackStack() })
                }
                composable(Routes.DEVICES) {
                    DevicesScreen()
                }
                composable(Routes.FRIENDS) {
                    FriendsScreen(
                        onBack = { navController.popBackStack(Routes.HOME, false) },
                        onOpenChat = { peerId ->
                            Remote.activatePeer(peerId)
                            navController.navigate(Routes.CHAT) { launchSingleTop = true }
                        },
                        onOpenSettings = {
                            navController.navigate(Routes.SETTINGS) { launchSingleTop = true }
                        }
                    )
                }
                composable(Routes.PROFILE) {
                    ProfileScreen(
                        onBack = { navController.popBackStack(Routes.HOME, false) },
                        onOpenSettings = {
                            navController.navigate(Routes.SETTINGS) { launchSingleTop = true }
                        },
                        onOpenDiagnostics = {
                            navController.navigate(Routes.DIAGNOSTICS) { launchSingleTop = true }
                        },
                        onOpenFriends = {
                            navController.navigate(Routes.FRIENDS) { launchSingleTop = true }
                        }
                    )
                }
                composable(Routes.SETTINGS) {
                    SettingsScreen(
                        themeMode = themeMode,
                        onThemeModeChange = { mode ->
                            Remote.saveThemeMode(mode)
                            themeMode = when (mode) {
                                Core.THEME_LIGHT -> Core.THEME_LIGHT
                                Core.THEME_DARK -> Core.THEME_DARK
                                else -> Core.THEME_SYSTEM
                            }
                        },
                        onBack = { navController.popBackStack() },
                        onOpenFriends = {
                            navController.navigate(Routes.FRIENDS) { launchSingleTop = true }
                        },
                        onOpenDiagnostics = {
                            navController.navigate(Routes.DIAGNOSTICS) { launchSingleTop = true }
                        }
                    )
                }
                composable(Routes.DIAGNOSTICS) {
                    DiagnosticsScreen(onBack = { navController.popBackStack() })
                }
            }

            AnimatedVisibility(
                visible = showDock,
                enter = fadeIn(animationSpec = tween(180)),
                exit = fadeOut(animationSpec = tween(180)),
                modifier = Modifier.align(Alignment.BottomCenter)
            ) {
                AppBottomDock(
                    selected = when (currentRoute) {
                        Routes.DEVICES -> "devices"
                        Routes.PROFILE -> "me"
                        else -> "home"
                    },
                    onSelect = { selectTab(it) },
                    modifier = Modifier
                        .navigationBarsPadding()
                        .padding(bottom = 12.dp)
                )
            }
        }
    }
}
