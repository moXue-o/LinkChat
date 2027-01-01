package com.example.roamkeep.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.roamkeep.AvatarStore
import com.example.roamkeep.Core
import com.example.roamkeep.Remote
import com.example.roamkeep.ShizukuManager
import com.example.roamkeep.ui.components.InfoRow
import com.example.roamkeep.ui.components.SectionCard
import com.example.roamkeep.ui.components.ThinDivider
import com.example.roamkeep.ui.state.SettingsPeerData
import com.example.roamkeep.ui.state.rememberPolledState
import com.example.roamkeep.ui.theme.JetchatDimens
import com.example.roamkeep.ui.theme.LocalIsDarkTheme
import com.example.roamkeep.ui.util.APACHE_LICENSE_NAME
import com.example.roamkeep.ui.util.APACHE_LICENSE_NOTICE
import com.example.roamkeep.ui.util.toast
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private data class SettingsEntry(
    val key: String,
    val title: String,
    val subtitle: String,
    val icon: ImageVector
)

/**
 * 设置（2026 浅蓝灰改版）：
 * 首页是分组卡片列表（连接 / 后台运行 / 外观 / 问题排查 / 关于），点进去是保留原有全部功能的子页。
 * 数据与操作仍全部通过 Remote 走后台 :net 进程；Shizuku / Stellar 仍在界面主进程执行。
 */
@Composable
fun SettingsScreen(
    themeMode: String,
    onThemeModeChange: (String) -> Unit,
    onBack: () -> Unit,
    onOpenFriends: () -> Unit,
    onOpenDiagnostics: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val clipboard = LocalClipboardManager.current

    var page by rememberSaveable { mutableStateOf("home") }
    val ui = rememberPolledState(key = "settings", intervalMs = 1500L) { Remote.settingsUi() }

    var initialized by rememberSaveable { mutableStateOf(false) }
    var nameDraft by rememberSaveable { mutableStateOf("") }
    var repoDraft by rememberSaveable { mutableStateOf("") }
    var tokenDraft by rememberSaveable { mutableStateOf("") }
    var apiDraft by rememberSaveable { mutableStateOf("") }
    var serviceDraft by rememberSaveable { mutableStateOf("gitee") }
    var tokenVisible by rememberSaveable { mutableStateOf(false) }

    var notifyOn by rememberSaveable { mutableStateOf(false) }
    var guardOn by rememberSaveable { mutableStateOf(true) }
    var hideTaskOn by rememberSaveable { mutableStateOf(false) }
    var manualAddrs by rememberSaveable { mutableStateOf("") }

    var pendingDelete by remember { mutableStateOf<SettingsPeerData?>(null) }
    var clearConfirm by remember { mutableStateOf(false) }
    var licenseOpen by remember { mutableStateOf(false) }

    var shizukuStatus by remember { mutableStateOf("检测中…") }
    LaunchedEffect(Unit) {
        while (true) {
            ShizukuManager.refresh()
            shizukuStatus = when {
                !ShizukuManager.available -> "未安装或未启动。装好后可以让后台更不容易被系统清理。"
                ShizukuManager.granted -> "已授权，后台更稳。"
                else -> "已连接，等待授权。"
            }
            delay(1500L)
        }
    }

    LaunchedEffect(ui.ready, initialized) {
        if (ui.ready && !initialized) {
            nameDraft = ui.deviceName
            repoDraft = ui.repo
            tokenDraft = ui.token
            apiDraft = ui.apiBase
            serviceDraft = ui.service.ifEmpty { "gitee" }
            notifyOn = ui.notifyOn
            guardOn = ui.guardOn
            hideTaskOn = ui.hideTaskOn
            manualAddrs = Core.savedPeers().joinToString("\n")
            initialized = true
        }
    }

    fun showMessage(msg: String) {
        scope.launch { snackbar.showSnackbar(msg) }
    }

    val avatarPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val ok = AvatarStore.saveFromUri(context, uri)
            showMessage(if (ok) "头像已更新，正在同步给对方" else "无法读取这张图片")
        }
    }

    fun saveSyncConfig() {
        Remote.saveDeviceName(nameDraft)
        val problem = Remote.saveConfig(serviceDraft, repoDraft, tokenDraft, apiDraft)
        showMessage(if (problem == null) "已保存，正在同步…" else problem)
    }

    fun applyKeepAlive() {
        ShizukuManager.refresh()
        val useShizuku = ShizukuManager.available && ShizukuManager.granted
        Remote.applyKeepAlive(notifyOn, guardOn, hideTaskOn, useShizuku)
        Thread({
            try {
                if (useShizuku) {
                    ShizukuManager.applyKeepAlive(context.applicationContext.packageName)
                    if (guardOn) ShizukuManager.startShellGuard(context.applicationContext.packageName)
                    else ShizukuManager.stopShellGuard()
                } else {
                    ShizukuManager.stopShellGuard()
                }
            } catch (_: Throwable) {
            }
        }, "shizuku-apply").start()
        val miui = Build.MANUFACTURER.contains("Xiaomi", true) ||
            Build.MANUFACTURER.contains("Redmi", true) ||
            Build.BRAND.contains("Redmi", true) ||
            Build.BRAND.contains("Xiaomi", true)
        showMessage(
            if (miui) "已应用；请在系统应用设置里确认「自启动」已打开，省电策略选「无限制」"
            else "已应用"
        )
    }

    fun openBatterySettings() {
        val direct = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${context.packageName}")
        )
        try {
            context.startActivity(direct)
        } catch (_: Exception) {
            try {
                context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (_: Exception) {
                showMessage("当前系统没有提供该设置页")
            }
        }
    }

    fun openAppSystemSettings() {
        try {
            context.startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:${context.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) {
            showMessage("当前系统没有提供该设置页")
        }
    }

    fun openNotificationSettings() {
        try {
            context.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) {
            openAppSystemSettings()
        }
    }

    fun manualLink() {
        val err = Remote.manualLink(manualAddrs)
        showMessage(err ?: "已开始连接")
    }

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
        }.getOrDefault("未知")
    }

    BackHandler(enabled = page != "home") { page = "home" }

    val dark = LocalIsDarkTheme.current
    val pageBg = if (dark) MaterialTheme.colorScheme.background else Color(0xFFE8EFF5)

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .imePadding(),
        containerColor = pageBg,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbar) }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(pageBg)
        ) {
            when (page) {
                "home" -> {
                    val themeSubtitle = when (themeMode) {
                        Core.THEME_LIGHT -> "浅色"
                        Core.THEME_DARK -> "深色"
                        else -> "跟随系统 · " + if (isSystemInDarkTheme()) "深色" else "浅色"
                    }
                    val shizukuSubtitle = when {
                        !ShizukuManager.available -> "未安装或未启动，点击查看"
                        ShizukuManager.granted -> "已授权，后台更稳；可重新授权"
                        else -> "已连接，等待授权"
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                    ) {
                        SettingsHeader(title = "设置", onBack = onBack)
                        SettingsGroupList(
                            title = "连接",
                            entries = listOf(
                                SettingsEntry("profile", "设备资料", "修改头像和昵称，同步给对方并确认", Icons.Filled.Person),
                                SettingsEntry("sync", "同步服务", "Gitee / GitHub / 自建仓库与访问令牌", Icons.Filled.Cloud),
                                SettingsEntry("friends", "好友管理", "蓝牙面对面配对与已配对好友管理", Icons.Filled.Group)
                            ),
                            onOpen = { page = it }
                        )
                        Spacer(Modifier.height(24.dp))
                        SettingsGroupList(
                            title = "后台运行",
                            entries = listOf(
                                SettingsEntry("keepalive", "后台保活", "后台自检、双进程守护与电池白名单", Icons.Filled.Security),
                                SettingsEntry("shizuku", "Shizuku / Stellar", shizukuSubtitle, Icons.Filled.Terminal)
                            ),
                            onOpen = { page = it }
                        )
                        Spacer(Modifier.height(24.dp))
                        SettingsGroupList(
                            title = "外观",
                            entries = listOf(
                                SettingsEntry("theme", "主题模式", themeSubtitle, Icons.Filled.Palette)
                            ),
                            onOpen = { page = it }
                        )
                        Spacer(Modifier.height(24.dp))
                        SettingsGroupList(
                            title = "问题排查",
                            entries = listOf(
                                SettingsEntry("network", "网络诊断", "UDP / TCP 状态与手动填对方地址", Icons.Filled.Wifi),
                                SettingsEntry("logs", "运行日志", "查看后台日志，方便排查连接问题", Icons.AutoMirrored.Filled.InsertDriveFile)
                            ),
                            onOpen = { key ->
                                if (key == "logs") onOpenDiagnostics() else page = key
                            }
                        )
                        Spacer(Modifier.height(24.dp))
                        SettingsGroupList(
                            title = "关于",
                            entries = listOf(
                                SettingsEntry("about", "关于 LinkChat", "版本 0.2 · Apache 2.0 开源许可", Icons.Filled.Info),
                                SettingsEntry("permissions", "通知与权限", "消息通知、电池优化与自启动说明", Icons.Filled.Notifications)
                            ),
                            onOpen = { page = it }
                        )
                        Spacer(Modifier.height(40.dp))
                    }
                }

                "profile" -> {
                    SettingsPageScaffold(title = "设备资料", onBack = { page = "home" }) {
                        SectionCard {
                            Column(modifier = Modifier.padding(16.dp)) {
                                SettingField(
                                    label = "昵称",
                                    value = nameDraft,
                                    onValueChange = { nameDraft = it.take(18) },
                                    placeholder = "别人看到的名字"
                                )
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    text = "改完保存后会自动同步给对方并等待对方确认，不用重新扫码。",
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Normal),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.height(12.dp))
                                Button(
                                    onClick = {
                                        if (nameDraft.isBlank()) showMessage("昵称不能为空")
                                        else {
                                            Remote.saveDeviceName(nameDraft)
                                            showMessage("昵称已保存，正在同步给对方")
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(24.dp)
                                ) { Text("保存昵称") }
                            }
                            ThinDivider(modifier = Modifier.padding(horizontal = 16.dp))
                            ActionRow(title = "更换头像", subtitle = "选一张图片自动裁成圆形头像；对方会自动同步") {
                                avatarPicker.launch("image/*")
                            }
                            ThinDivider(modifier = Modifier.padding(horizontal = 16.dp))
                            ActionRow(title = "添加好友", subtitle = "面对面蓝牙配对：一方出示二维码，另一方扫一扫") {
                                onOpenFriends()
                            }
                        }
                    }
                }

                "sync" -> {
                    SettingsPageScaffold(title = "同步服务", onBack = { page = "home" }) {
                        SectionCard {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Text(
                                    text = "两台手机各自准备一个公开的 Git 仓库，用来互相留「我在哪」的纸条。两台必须选同一个平台。",
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Normal),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.height(12.dp))
                                SegmentedSelector(
                                    options = listOf(
                                        "gitee" to "Gitee",
                                        "github" to "GitHub",
                                        "custom" to "自建 Gitea"
                                    ),
                                    selected = serviceDraft,
                                    onSelect = { serviceDraft = it }
                                )
                                if (serviceDraft == "custom") {
                                    Spacer(Modifier.height(12.dp))
                                    SettingField(
                                        label = "API Base URL",
                                        value = apiDraft,
                                        onValueChange = { apiDraft = it },
                                        placeholder = "https://git.example.com"
                                    )
                                }
                                Spacer(Modifier.height(12.dp))
                                SettingField(
                                    label = "仓库",
                                    value = repoDraft,
                                    onValueChange = { repoDraft = it },
                                    placeholder = "用户名/仓库名"
                                )
                                Spacer(Modifier.height(12.dp))
                                SettingField(
                                    label = "访问令牌",
                                    value = tokenDraft,
                                    onValueChange = { tokenDraft = it },
                                    placeholder = "只存在本机",
                                    hidden = !tokenVisible,
                                    trailing = {
                                        IconButton(
                                            onClick = { tokenVisible = !tokenVisible },
                                            modifier = Modifier.size(JetchatDimens.minTouch)
                                        ) {
                                            Icon(
                                                imageVector = if (tokenVisible) Icons.Filled.VisibilityOff
                                                else Icons.Filled.Visibility,
                                                contentDescription = if (tokenVisible) "隐藏令牌" else "显示令牌",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(JetchatDimens.iconSm)
                                            )
                                        }
                                    }
                                )
                                Spacer(Modifier.height(16.dp))
                                Button(
                                    onClick = { saveSyncConfig() },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(24.dp)
                                ) { Text("保存") }

                                val problem = ui.configProblem
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    text = if (problem.isEmpty()) "配置完整" else "配置问题：$problem",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (problem.isEmpty()) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.error
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = ui.rdvStatus,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Normal,
                                        letterSpacing = 0.sp
                                    ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                "friends" -> {
                    SettingsPageScaffold(title = "好友管理", onBack = { page = "home" }) {
                        SectionCard {
                            if (ui.peers.isEmpty()) {
                                Text(
                                    text = "还没有好友",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(16.dp)
                                )
                            } else {
                                ui.peers.forEachIndexed { index, peer ->
                                    if (index > 0) ThinDivider(modifier = Modifier.padding(horizontal = 16.dp))
                                    PeerManageRow(
                                        row = peer,
                                        activePeerId = ui.activePeerId,
                                        onDelete = { pendingDelete = peer }
                                    )
                                }
                            }
                            ThinDivider(modifier = Modifier.padding(horizontal = 16.dp))
                            ActionRow(title = "重新配对好友", subtitle = "配对码不一致时，到设备页重新配对一次即可修复") {
                                onOpenFriends()
                            }
                            ThinDivider(modifier = Modifier.padding(horizontal = 16.dp))
                            ActionRow(title = "清除所有好友", subtitle = "清除后需要重新配对才能聊天", danger = true) {
                                clearConfirm = true
                            }
                        }
                    }
                }

                "keepalive" -> {
                    SettingsPageScaffold(title = "后台保活", onBack = { page = "home" }) {
                        SectionCard {
                            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                                SwitchRow(
                                    title = "被划掉后自动恢复",
                                    subtitle = "守护进程与主服务互相拉起",
                                    checked = guardOn,
                                    onCheckedChange = { guardOn = it }
                                )
                                SwitchRow(
                                    title = "显示常驻通知",
                                    subtitle = "默认关闭；开启后会常驻一条低打扰通知，后台更稳",
                                    checked = notifyOn,
                                    onCheckedChange = { notifyOn = it }
                                )
                                SwitchRow(
                                    title = "在最近任务里隐藏",
                                    subtitle = "隐藏后按最近任务键看不到本应用，消息照常收发",
                                    checked = hideTaskOn,
                                    onCheckedChange = { hideTaskOn = it }
                                )
                                Text(
                                    text = "后台自检：" + (if (ui.serviceAlive) "后台服务运行中" else "后台服务未运行") +
                                        " · 最后收包：${ui.lastHeardAgo.ifEmpty { "暂无" }}",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Normal,
                                        letterSpacing = 0.sp
                                    ),
                                    color = if (ui.serviceAlive) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.error
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = ui.keepDetail,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Normal,
                                        letterSpacing = 0.sp
                                    ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.height(10.dp))
                            }
                            ThinDivider(modifier = Modifier.padding(horizontal = 16.dp))
                            ActionRow(title = "Shizuku / Stellar 授权", subtitle = "已授权可启用 shell 侧 3 秒守护") {
                                page = "shizuku"
                            }
                            ThinDivider(modifier = Modifier.padding(horizontal = 16.dp))
                            ActionRow(title = "加入电池白名单", subtitle = "可选：减少系统对后台的限制") {
                                openBatterySettings()
                            }
                            ThinDivider(modifier = Modifier.padding(horizontal = 16.dp))
                            ActionRow(
                                title = "系统应用设置（自启动 / 后台运行）",
                                subtitle = "小米/红米：打开「自启动」并点「知道了」，省电策略选「无限制」"
                            ) {
                                openAppSystemSettings()
                            }
                            Spacer(Modifier.height(14.dp))
                            Button(
                                onClick = { applyKeepAlive() },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp)
                                    .heightIn(min = 48.dp),
                                shape = RoundedCornerShape(24.dp)
                            ) { Text("保存并应用") }
                            Spacer(Modifier.height(16.dp))
                        }
                    }
                }

                "shizuku" -> {
                    SettingsPageScaffold(title = "Shizuku / Stellar", onBack = { page = "home" }) {
                        SectionCard {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Text(
                                    text = shizukuStatus,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    text = "授权后会在 shell 侧常驻 3 秒守护；被最近任务划掉或强制停止后，由守护自动拉起后台服务，不需要常驻通知。",
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Normal),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.height(16.dp))
                                Button(
                                    onClick = {
                                        ShizukuManager.requestPermission()
                                        scope.launch {
                                            delay(1500)
                                            ShizukuManager.refresh()
                                        }
                                        showMessage("已发起授权请求，请在弹出的窗口里确认")
                                    },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(24.dp)
                                ) { Text("请求 Shizuku / Stellar 授权") }
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    text = "小米 / 红米还需要在系统应用设置里确认「自启动」已打开，省电策略选「无限制」。",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Normal,
                                        letterSpacing = 0.sp
                                    ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                "theme" -> {
                    SettingsPageScaffold(title = "主题模式", onBack = { page = "home" }) {
                        SectionCard {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Text(
                                    text = "主题模式",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(Modifier.height(12.dp))
                                SegmentedSelector(
                                    options = listOf(
                                        Core.THEME_SYSTEM to "跟随系统",
                                        Core.THEME_LIGHT to "浅色",
                                        Core.THEME_DARK to "深色"
                                    ),
                                    selected = themeMode,
                                    onSelect = { onThemeModeChange(it) }
                                )
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    text = "浅色使用浅蓝灰配色；深色使用同色相的蓝灰深色方案。",
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Normal),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                "network" -> {
                    SettingsPageScaffold(title = "网络诊断", onBack = { page = "home" }) {
                        SectionCard {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Text(
                                    text = "手动填对方 IPv6 地址可直接发起连接，通常不需要用。",
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Normal),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.height(12.dp))
                                SettingField(
                                    label = "对方地址",
                                    value = manualAddrs,
                                    onValueChange = { manualAddrs = it },
                                    placeholder = "每行一个，或空格分隔",
                                    singleLine = false,
                                    maxLines = 3
                                )
                                Spacer(Modifier.height(8.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    TextButton(onClick = {
                                        val text = clipboard.getText()?.text.orEmpty()
                                        if (text.isBlank()) showMessage("剪贴板是空的")
                                        else manualAddrs = text.trim()
                                    }) { Text("粘贴") }
                                    TextButton(onClick = { manualLink() }) { Text("直接连接") }
                                }
                                Spacer(Modifier.height(8.dp))
                                Button(
                                    onClick = onOpenDiagnostics,
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(24.dp)
                                ) { Text("打开详细诊断与日志") }
                            }
                        }
                    }
                }

                "about" -> {
                    SettingsPageScaffold(title = "关于 LinkChat", onBack = { page = "home" }) {
                        SectionCard {
                            InfoRow(label = "版本", value = versionText)
                            ThinDivider(modifier = Modifier.padding(horizontal = 16.dp))
                            ActionRow(title = "项目主页", subtitle = "github.com/moXue-o/LinkChat") {
                                runCatching {
                                    context.startActivity(
                                        Intent(
                                            Intent.ACTION_VIEW,
                                            Uri.parse("https://github.com/moXue-o/LinkChat")
                                        )
                                    )
                                }.onFailure { context.toast("没有可用的浏览器") }
                            }
                            ThinDivider(modifier = Modifier.padding(horizontal = 16.dp))
                            ActionRow(title = "开源许可", subtitle = APACHE_LICENSE_NAME) {
                                licenseOpen = true
                            }
                        }
                    }
                }

                "permissions" -> {
                    SettingsPageScaffold(title = "通知与权限", onBack = { page = "home" }) {
                        SectionCard {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Text(
                                    text = "消息通知、电池优化与自启动",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    text = "默认不使用常驻通知保活；如果系统会冻结后台，请把 LinkChat 的省电策略设为「无限制」，并打开「自启动」。",
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Normal),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.height(14.dp))
                                Button(
                                    onClick = { openNotificationSettings() },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(24.dp)
                                ) { Text("通知设置") }
                                Spacer(Modifier.height(8.dp))
                                Button(
                                    onClick = { openAppSystemSettings() },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(24.dp)
                                ) { Text("系统应用设置（自启动 / 省电）") }
                                Spacer(Modifier.height(8.dp))
                                Button(
                                    onClick = { openBatterySettings() },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(24.dp)
                                ) { Text("加入电池白名单") }
                            }
                        }
                    }
                }
            }
        }
    }

    // ---------------- 对话框 ----------------
    pendingDelete?.let { peer ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除好友「${peer.name}」？") },
            text = { Text("只删这一位，其他好友不受影响。聊天记录会保留，重新扫码就能再连上。") },
            confirmButton = {
                TextButton(onClick = {
                    val ok = Remote.removePeer(peer.deviceId)
                    pendingDelete = null
                    showMessage(if (ok) "已删除「${peer.name}」" else "删除失败")
                    Remote.syncNow()
                }) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("取消") } },
            containerColor = MaterialTheme.colorScheme.surface
        )
    }

    if (clearConfirm) {
        AlertDialog(
            onDismissRequest = { clearConfirm = false },
            title = { Text("清除所有好友？") },
            text = { Text("清除后需要重新互相扫码才能聊天。") },
            confirmButton = {
                TextButton(onClick = {
                    Remote.clearPeers()
                    clearConfirm = false
                    showMessage("已清除所有好友")
                }) { Text("清除") }
            },
            dismissButton = { TextButton(onClick = { clearConfirm = false }) { Text("取消") } },
            containerColor = MaterialTheme.colorScheme.surface
        )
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
            confirmButton = { TextButton(onClick = { licenseOpen = false }) { Text("关闭") } },
            containerColor = MaterialTheme.colorScheme.surface
        )
    }
}

// ---------------- 设置页公共组件 ----------------

@Composable
private fun SettingsHeader(title: String, onBack: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(132.dp)
        ) {
            Box(
                modifier = Modifier
                    .padding(start = 16.dp, top = 12.dp)
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable(onClick = onBack),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "返回",
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(22.dp)
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontSize = 33.sp,
                    lineHeight = 40.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.4).sp
                ),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 24.dp, bottom = 6.dp)
            )
        }
    }
}

@Composable
private fun SettingsPageScaffold(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
    ) {
        SettingsHeader(title = title, onBack = onBack)
        content()
        Spacer(Modifier.height(36.dp))
    }
}

private fun settingsRowShape(index: Int, count: Int): Shape = when {
    count == 1 -> RoundedCornerShape(24.dp)
    index == 0 -> RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 5.dp, bottomEnd = 5.dp)
    index == count - 1 -> RoundedCornerShape(topStart = 5.dp, topEnd = 5.dp, bottomStart = 24.dp, bottomEnd = 24.dp)
    else -> RoundedCornerShape(5.dp)
}

@Composable
private fun SettingsGroupList(title: String, entries: List<SettingsEntry>, onOpen: (String) -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge.copy(
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.1.sp
            ),
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 8.dp, bottom = 10.dp)
        )
        entries.forEachIndexed { index, entry ->
            Surface(
                onClick = { onOpen(entry.key) },
                shape = settingsRowShape(index, entries.size),
                color = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = if (index > 0) 2.dp else 0.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = entry.icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .padding(top = 1.dp)
                            .size(24.dp)
                    )
                    Spacer(Modifier.width(16.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = entry.title,
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontSize = 16.sp,
                                lineHeight = 24.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 0.sp
                            ),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = entry.subtitle,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontSize = 13.sp,
                                lineHeight = 20.sp,
                                fontWeight = FontWeight.Normal,
                                letterSpacing = 0.sp
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String = "",
    hidden: Boolean = false,
    singleLine: Boolean = true,
    maxLines: Int = 1,
    trailing: (@Composable () -> Unit)? = null
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label) },
        placeholder = { Text(placeholder) },
        singleLine = singleLine,
        maxLines = maxLines,
        shape = RoundedCornerShape(20.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = MaterialTheme.colorScheme.primary,
            unfocusedBorderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
            focusedContainerColor = MaterialTheme.colorScheme.surface,
            unfocusedContainerColor = MaterialTheme.colorScheme.surface
        ),
        visualTransformation = if (hidden) PasswordVisualTransformation() else VisualTransformation.None,
        trailingIcon = trailing
    )
}

@Composable
private fun ActionRow(
    title: String,
    subtitle: String? = null,
    danger: Boolean = false,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.sp
            ),
            color = if (danger) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.onSurface
        )
        if (!subtitle.isNullOrBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Normal),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun PeerManageRow(row: SettingsPeerData, activePeerId: String, onDelete: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = if (row.deviceId == activePeerId) "${row.name}（当前聊天）" else row.name,
                style = MaterialTheme.typography.bodyLarge.copy(letterSpacing = 0.sp),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = row.repo,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Normal, letterSpacing = 0.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = row.stateText,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Normal, letterSpacing = 0.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        IconButton(onClick = onDelete, modifier = Modifier.size(JetchatDimens.minTouch)) {
            Icon(
                imageVector = Icons.Filled.Delete,
                contentDescription = "删除好友 ${row.name}",
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(JetchatDimens.iconSm)
            )
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .heightIn(min = 56.dp)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(letterSpacing = 0.sp),
                color = MaterialTheme.colorScheme.onSurface
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Normal),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SegmentedSelector(
    options: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        options.forEach { (value, label) ->
            val isSelected = value == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(
                        // 选中项用深色主色、未选中用浅底，深浅对比明显
                        if (isSelected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.surfaceVariant
                    )
                    .clickable { onSelect(value) },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                    ),
                    color = if (isSelected) MaterialTheme.colorScheme.onPrimary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
