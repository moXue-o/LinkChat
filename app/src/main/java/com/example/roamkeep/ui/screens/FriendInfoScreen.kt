package com.example.roamkeep.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.roamkeep.Remote
import com.example.roamkeep.ui.components.InfoRow
import com.example.roamkeep.ui.components.InitialAvatar
import com.example.roamkeep.ui.components.SectionCard
import com.example.roamkeep.ui.components.ThinDivider
import com.example.roamkeep.ui.state.StatusTone
import com.example.roamkeep.ui.state.rememberPolledState

/**
 * 聊天页右上角三个点进入的「好友信息」页：
 * 展示头像、昵称、在线状态、设备号、同步平台/仓库、当前连接与地址。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FriendInfoScreen(onBack: () -> Unit) {
    val chat = rememberPolledState(key = "friend_info_chat", intervalMs = 1500L) { Remote.chatUi() }
    val friends = rememberPolledState(key = "friend_info_list", intervalMs = 1500L) { Remote.friends() }
    val friend = friends.firstOrNull { it.deviceId == chat.peerId }

    val name = friend?.name?.ifEmpty { null } ?: chat.name
    val avatar = friend?.avatar?.ifEmpty { null } ?: chat.peerAvatar
    val online = friend?.online ?: (chat.tone == StatusTone.CONNECTED)

    Scaffold(
        modifier = Modifier.navigationBarsPadding(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "好友信息",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.background
                )
            )
        }
    ) { padding ->
        if (!chat.peerExists && friend == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "还没有好友",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(12.dp))
            InitialAvatar(
                name = name,
                size = 96.dp,
                avatarB64 = avatar
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = name,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = if (online) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceVariant,
                contentColor = if (online) MaterialTheme.colorScheme.onPrimaryContainer
                else MaterialTheme.colorScheme.onSurfaceVariant
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .background(
                                if (online) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.outline,
                                CircleShape
                            )
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (online) "在线" else "离线",
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
            Spacer(Modifier.height(20.dp))

            SectionCard {
                InfoRow(label = "昵称", value = name)
                ThinDivider(modifier = Modifier.padding(horizontal = 16.dp))
                InfoRow(
                    label = "设备号",
                    value = chat.peerId.ifEmpty { "-" }
                )
                ThinDivider(modifier = Modifier.padding(horizontal = 16.dp))
                InfoRow(
                    label = "同步平台",
                    value = serviceLabel(friend?.service.orEmpty())
                )
                ThinDivider(modifier = Modifier.padding(horizontal = 16.dp))
                InfoRow(
                    label = "同步仓库",
                    value = friend?.repo?.ifEmpty { null } ?: "-"
                )
                ThinDivider(modifier = Modifier.padding(horizontal = 16.dp))
                InfoRow(
                    label = "连接状态",
                    value = friend?.status?.ifEmpty { null } ?: chat.connectionStatus,
                    valueColor = if (online) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface
                )
                if (!friend?.addr.isNullOrEmpty()) {
                    ThinDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    InfoRow(label = "当前地址", value = friend?.addr.orEmpty())
                }
                if (!friend?.lastHeardAgo.isNullOrEmpty()) {
                    ThinDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    InfoRow(label = "最近在线", value = friend?.lastHeardAgo.orEmpty())
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

private fun serviceLabel(service: String): String {
    val s = service.trim()
    return when {
        s.isEmpty() -> "未配置"
        s == "gitee" -> "Gitee 码云"
        s == "github" -> "GitHub"
        s == "custom" -> "自建 Gitea"
        s.startsWith("http") -> "自建 Gitea（${s.trimEnd('/')}）"
        else -> s
    }
}
