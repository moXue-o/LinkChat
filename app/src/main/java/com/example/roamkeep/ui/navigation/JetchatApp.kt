package com.example.roamkeep.ui.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.roamkeep.Core
import com.example.roamkeep.Remote
import com.example.roamkeep.ui.components.InitialAvatar
import com.example.roamkeep.ui.components.JetchatLogo
import com.example.roamkeep.ui.screens.ChatScreen
import com.example.roamkeep.ui.screens.DiagnosticsScreen
import com.example.roamkeep.ui.screens.FriendsScreen
import com.example.roamkeep.ui.screens.ProfileScreen
import com.example.roamkeep.ui.screens.SettingsScreen
import com.example.roamkeep.ui.state.ConversationUi
import com.example.roamkeep.ui.state.DrawerUi
import com.example.roamkeep.ui.state.rememberPolledState
import com.example.roamkeep.ui.theme.JetchatDimens
import com.example.roamkeep.ui.theme.JetchatTheme
import com.example.roamkeep.ui.util.conversationTimeText
import kotlinx.coroutines.launch

/**
 * 应用骨架（照 Jetchat：ModalNavigationDrawer + NavHost）。
 * 启动直接落在当前好友的聊天页，左侧滑出抽屉切换会话/进入其他页面。
 */
@Composable
fun JetchatApp() {
    // 主题偏好存在 Core 里，设置页修改后立即生效
    var themeMode by rememberSaveable { mutableStateOf(Core.themeMode) }
    val darkTheme = when (themeMode) {
        Core.THEME_LIGHT -> false
        Core.THEME_DARK -> true
        else -> isSystemInDarkTheme()
    }

    JetchatTheme(darkTheme = darkTheme) {
        val drawerState = rememberDrawerState(DrawerValue.Closed)
        val navController = rememberNavController()
        val scope = rememberCoroutineScope()
        val backStackEntry by navController.currentBackStackEntryAsState()
        val currentRoute = backStackEntry?.destination?.route

        // 抽屉会话列表轮询（1.2s 一次，从后台 :net 进程取快照）
        val drawerUi = rememberPolledState(key = "drawer", intervalMs = 1200L) { Remote.drawerUi() }

        val openSettings: () -> Unit = {
            if (currentRoute != Routes.SETTINGS) {
                navController.navigate(Routes.SETTINGS) { launchSingleTop = true }
            }
        }
        val openFriends: () -> Unit = {
            if (currentRoute != Routes.FRIENDS) {
                navController.navigate(Routes.FRIENDS) { launchSingleTop = true }
            }
        }

        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = currentRoute == Routes.CHAT,
            drawerContent = {
                ModalDrawerSheet(
                    modifier = Modifier.width(JetchatDimens.drawerWidth),
                    drawerShape = RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp),
                    drawerContainerColor = MaterialTheme.colorScheme.surface,
                    drawerContentColor = MaterialTheme.colorScheme.onSurface,
                    drawerTonalElevation = 0.dp
                ) {
                    JetchatDrawerContent(
                        ui = drawerUi,
                        currentRoute = currentRoute,
                        onSelectConversation = { peerId ->
                            Remote.activatePeer(peerId)
                            scope.launch { drawerState.close() }
                            if (currentRoute != Routes.CHAT) {
                                navController.navigate(Routes.CHAT) {
                                    popUpTo(Routes.CHAT) { inclusive = false }
                                    launchSingleTop = true
                                }
                            }
                        },
                        onOpenFriends = {
                            scope.launch { drawerState.close() }
                            openFriends()
                        },
                        onOpenRoute = { route ->
                            scope.launch { drawerState.close() }
                            if (route == Routes.CHAT) {
                                navController.popBackStack(Routes.CHAT, false)
                            } else if (currentRoute != route) {
                                navController.navigate(route) { launchSingleTop = true }
                            }
                        }
                    )
                }
            }
        ) {
            NavHost(
                navController = navController,
                startDestination = Routes.CHAT
            ) {
                composable(Routes.CHAT) {
                    ChatScreen(
                        onOpenDrawer = { scope.launch { drawerState.open() } },
                        onOpenSettings = openSettings,
                        onOpenFriends = openFriends
                    )
                }
                composable(Routes.FRIENDS) {
                    FriendsScreen(
                        onBack = { navController.popBackStack() },
                        onOpenChat = { peerId ->
                            Remote.activatePeer(peerId)
                            navController.popBackStack(Routes.CHAT, false)
                        },
                        onOpenSettings = openSettings
                    )
                }
                composable(Routes.PROFILE) {
                    ProfileScreen(
                        onBack = { navController.popBackStack() },
                        onOpenSettings = openSettings,
                        onOpenDiagnostics = {
                            navController.navigate(Routes.DIAGNOSTICS) { launchSingleTop = true }
                        },
                        onOpenFriends = openFriends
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
                        onOpenFriends = openFriends
                    )
                }
                composable(Routes.DIAGNOSTICS) {
                    DiagnosticsScreen(onBack = { navController.popBackStack() })
                }
            }
        }
    }
}

/** 抽屉内容（Jetchat 最新 Drawer）：Logo 头部 + 分区标题 + 胶囊选中行。 */
@Composable
private fun JetchatDrawerContent(
    ui: DrawerUi,
    currentRoute: String?,
    onSelectConversation: (String) -> Unit,
    onOpenFriends: () -> Unit,
    onOpenRoute: (String) -> Unit
) {
    val scrollState = rememberScrollState()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .verticalScroll(scrollState)
    ) {
        // 状态栏留白
        Spacer(Modifier.windowInsetsTopHeight(WindowInsets.statusBars))

        // 抽屉头：Jetchat 双气泡 Logo + 应用名
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            JetchatLogo(size = 28.dp)
            Spacer(Modifier.width(10.dp))
            Text(
                text = "LinkChat",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        DrawerDivider()

        DrawerItemHeader("会话")
        if (ui.conversations.isEmpty()) {
            // 没有好友时的引导行（真实空状态，不放假会话）
            DrawerActionItem(
                icon = Icons.Filled.Add,
                text = "还没有好友，点击添加",
                selected = false,
                onClick = onOpenFriends
            )
        } else {
            ui.conversations.forEach { conv ->
                DrawerChatItem(
                    chat = conv,
                    selected = currentRoute == Routes.CHAT && conv.peerId == ui.activePeerId,
                    onClick = { onSelectConversation(conv.peerId) }
                )
            }
        }

        DrawerDivider(modifier = Modifier.padding(horizontal = 28.dp))
        DrawerActionItem(
            icon = Icons.Filled.PersonAdd,
            text = "添加好友",
            selected = currentRoute == Routes.FRIENDS,
            onClick = { onOpenRoute(Routes.FRIENDS) }
        )

        DrawerDivider(modifier = Modifier.padding(horizontal = 28.dp))
        DrawerItemHeader("更多")
        DrawerActionItem(
            icon = Icons.Filled.Person,
            text = "我的资料",
            selected = currentRoute == Routes.PROFILE,
            onClick = { onOpenRoute(Routes.PROFILE) }
        )
        DrawerActionItem(
            icon = Icons.Filled.Settings,
            text = "设置",
            selected = currentRoute == Routes.SETTINGS,
            onClick = { onOpenRoute(Routes.SETTINGS) }
        )
        DrawerActionItem(
            icon = Icons.Filled.NetworkCheck,
            text = "网络诊断",
            selected = currentRoute == Routes.DIAGNOSTICS,
            onClick = { onOpenRoute(Routes.DIAGNOSTICS) }
        )

        Spacer(Modifier.height(JetchatDimens.spaceLg))
    }
}

/** 分割线（Jetchat DividerItem）：低对比、与 section 对齐。 */
@Composable
private fun DrawerDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier = modifier,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
    )
}

/** 抽屉小标题（Jetchat DrawerItemHeader）：52dp 高，左侧 28dp。 */
@Composable
private fun DrawerItemHeader(text: String) {
    Box(
        modifier = Modifier
            .heightIn(min = 52.dp)
            .padding(horizontal = 28.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** 会话行（Jetchat ChatItem）：56dp 高、左右 12dp 外距、CircleShape 胶囊；选中 primaryContainer + primary。 */
@Composable
private fun DrawerChatItem(
    chat: ConversationUi,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .heightIn(min = 56.dp)
            .clip(CircleShape)
            .background(
                if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        InitialAvatar(
            name = chat.initial,
            size = 34.dp,
            avatarColor = if (selected) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.primaryContainer,
            contentColor = if (selected) MaterialTheme.colorScheme.onPrimary
            else MaterialTheme.colorScheme.onPrimaryContainer,
            avatarB64 = chat.avatar
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = chat.name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = chat.preview,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Normal),
                color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.8f)
                else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (chat.at > 0L) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = conversationTimeText(chat.at),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** 抽屉功能行（Jetchat ProfileItem）：24dp 图标 + 文字，选中态与选中会话一致。 */
@Composable
private fun DrawerActionItem(
    icon: ImageVector,
    text: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val contentColor = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .heightIn(min = 52.dp)
            .clip(CircleShape)
            .background(
                if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) MaterialTheme.colorScheme.primary else contentColor,
            modifier = Modifier.size(24.dp)
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = if (selected) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
