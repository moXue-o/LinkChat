package com.example.roamkeep.ui.screens

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.roamkeep.AvatarStore
import com.example.roamkeep.ui.components.EntryRow
import com.example.roamkeep.ui.components.InfoRow
import com.example.roamkeep.ui.components.InitialAvatar
import com.example.roamkeep.ui.components.ProfileProperty
import com.example.roamkeep.ui.components.SectionCard
import com.example.roamkeep.ui.components.SectionTitle
import com.example.roamkeep.ui.components.ThinDivider
import com.example.roamkeep.ui.components.toneColor
import com.example.roamkeep.ui.state.buildProfileUi
import com.example.roamkeep.ui.state.rememberPolledState
import com.example.roamkeep.ui.util.APACHE_LICENSE_NAME
import com.example.roamkeep.ui.util.APACHE_LICENSE_NOTICE
import com.example.roamkeep.ui.util.toast
import com.example.roamkeep.ui.theme.Blue30
import com.example.roamkeep.ui.theme.Blue40
import com.example.roamkeep.ui.theme.DarkBlue40
import com.example.roamkeep.ui.theme.JetchatDimens

/**
 * 我的资料页（照 Jetchat Profile）：顶部品牌渐变名片卡（头像 + 设备名 + 真实状态），
 * 下面是 Jetchat ProfileProperty 属性行与功能入口：二维码 / 设置 / 网络诊断 / 关于。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileScreen(
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenFriends: () -> Unit
) {
    val context = LocalContext.current
    val ui = rememberPolledState(key = "profile", intervalMs = 1500L) { buildProfileUi() }
    var licenseOpen by remember { mutableStateOf(false) }
    val avatarPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val ok = AvatarStore.saveFromUri(context, uri)
            context.toast(if (ok) "头像已更新，正在同步给对方" else "无法读取这张图片")
        }
    }

    // 版本号读自 PackageManager，不手写
    val versionText = remember {
        runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            val code = if (Build.VERSION.SDK_INT >= 28) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
            "${info.versionName} ($code)"
        }.getOrDefault("暂无数据")
    }

    Scaffold(
        modifier = Modifier.navigationBarsPadding(),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "我的资料",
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
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer
                )
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
        ) {
            // 品牌渐变名片卡（Jetchat 的 Profile 头图 + 头像 + 名字）
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = Color.Transparent,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .height(188.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(28.dp))
                        .background(
                            Brush.linearGradient(
                                colors = listOf(Blue40, DarkBlue40, Blue30)
                            )
                        )
                ) {
                    // 两个柔和装饰圆，增加海报层次
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = 56.dp, y = (-72).dp)
                            .size(200.dp)
                            .background(Color.White.copy(alpha = 0.08f), CircleShape)
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .offset(x = (-36).dp, y = 48.dp)
                            .size(120.dp)
                            .background(Color.White.copy(alpha = 0.07f), CircleShape)
                    )
                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(24.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // 点头像直接更换：选图后自动居中裁成圆形头像，并同步给对方
                        Box(
                            modifier = Modifier
                                .size(76.dp)
                                .clip(CircleShape)
                                .clickable { avatarPicker.launch("image/*") },
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(76.dp)
                                    .border(2.dp, Color.White.copy(alpha = 0.85f), CircleShape)
                                    .padding(4.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                InitialAvatar(
                                    name = ui.initial,
                                    size = 66.dp,
                                    avatarColor = Color.White.copy(alpha = 0.22f),
                                    contentColor = Color.White,
                                    avatarB64 = ui.avatar
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .size(24.dp)
                                    .background(Color.White, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.PhotoCamera,
                                    contentDescription = "更换头像",
                                    tint = Blue40,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                        Spacer(Modifier.width(16.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = ui.deviceName,
                                style = MaterialTheme.typography.headlineMedium,
                                color = Color.White,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(6.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .background(Color.White, CircleShape)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = ui.statusTitle,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color.White.copy(alpha = 0.92f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center
            ) {
                TextButton(onClick = { avatarPicker.launch("image/*") }) {
                    Icon(
                        imageVector = Icons.Filled.PhotoCamera,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("更换头像")
                }
            }

            Spacer(Modifier.height(4.dp))

            // Jetchat ProfileProperty 风格属性区
            ProfileProperty(label = "设备名称", value = ui.deviceName)
            ProfileProperty(
                label = "服务状态",
                value = ui.statusTitle,
                valueColor = toneColor(ui.tone)
            )
            ProfileProperty(label = "状态说明", value = ui.statusDetail)

            Spacer(Modifier.height(8.dp))
            SectionTitle(text = "功能")
            Spacer(Modifier.height(8.dp))
            SectionCard {
                EntryRow(
                    icon = Icons.Filled.PersonAdd,
                    title = "添加好友",
                    subtitle = "面对面蓝牙配对，一方出示二维码、一方扫码",
                    onClick = onOpenFriends
                )
                ThinDivider(modifier = Modifier.padding(horizontal = 16.dp))
                EntryRow(
                    icon = Icons.Filled.Settings,
                    title = "设置",
                    subtitle = "设备资料、同步服务、后台运行、外观",
                    onClick = onOpenSettings
                )
                ThinDivider(modifier = Modifier.padding(horizontal = 16.dp))
                EntryRow(
                    icon = Icons.Filled.NetworkCheck,
                    title = "网络诊断",
                    subtitle = "IPv6、会合状态、连接状态与日志",
                    onClick = onOpenDiagnostics
                )
            }

            Spacer(Modifier.height(20.dp))
            SectionTitle(text = "关于")
            Spacer(Modifier.height(8.dp))
            SectionCard {
                InfoRow(label = "版本", value = versionText)
                ThinDivider(modifier = Modifier.padding(horizontal = 16.dp))
                EntryRow(
                    icon = Icons.Filled.Info,
                    title = "开源许可",
                    subtitle = APACHE_LICENSE_NAME,
                    onClick = { licenseOpen = true }
                )
            }

            Spacer(Modifier.height(JetchatDimens.spaceXl))
        }
    }

    if (licenseOpen) {
        AlertDialog(
            onDismissRequest = { licenseOpen = false },
            title = { Text(APACHE_LICENSE_NAME) },
            text = {
                Text(
                    text = APACHE_LICENSE_NOTICE,
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Normal)
                )
            },
            confirmButton = {
                TextButton(onClick = { licenseOpen = false }) { Text("关闭") }
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        )
    }
}
