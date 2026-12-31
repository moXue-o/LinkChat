package com.example.roamkeep.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.roamkeep.AvatarStore
import com.example.roamkeep.Core
import com.example.roamkeep.Remote
import com.example.roamkeep.ShizukuManager
import com.example.roamkeep.ui.components.InfoRow
import com.example.roamkeep.ui.components.SectionCard
import com.example.roamkeep.ui.components.SectionTitle
import com.example.roamkeep.ui.components.ThinDivider
import com.example.roamkeep.ui.state.SettingsPeerData
import com.example.roamkeep.ui.state.rememberPolledState
import com.example.roamkeep.ui.theme.JetchatDimens
import com.example.roamkeep.ui.util.APACHE_LICENSE_NAME
import com.example.roamkeep.ui.util.APACHE_LICENSE_NOTICE
import com.example.roamkeep.ui.util.toast
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 设置页（Compose 版，Jetchat 视觉语言）。
 * 数据与操作都通过 Remote 走后台 :net 进程；界面进程自己不持有网络状态。
 * 分类：设备资料 / 同步服务 / 好友管理 / 后台运行 / 外观 / 问题排查 / 关于。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    themeMode: String,
    onThemeModeChange: (String) -> Unit,
    onBack: () -> Unit,
    onOpenFriends: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val clipboard = LocalClipboardManager.current

    val ui = rememberPolledState(key = "settings", intervalMs = 1500L) { Remote.settingsUi() }

    // 表单草稿：拿到后台第一份快照后填充一次，之后不被轮询覆盖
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

    // Shizuku / Stellar 状态在主进程实时检测（每 1.5 秒刷新一次）
    var shizukuStatus by remember { mutableStateOf("Shizuku / Stellar：检测中…") }
    LaunchedEffect(Unit) {
        while (true) {
            ShizukuManager.refresh()
            shizukuStatus = when {
                !ShizukuManager.available -> "Shizuku / Stellar：未安装或未启动。装好后可以让后台更不容易被系统清理。"
                ShizukuManager.granted -> "Shizuku / Stellar：已授权，后台更稳。"
                else -> "Shizuku / Stellar：已连接，等待授权。"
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

    /** 保存设备名 + 同步服务（后台进程负责写 prefs、重发会合文件）。 */
    fun saveSyncConfig() {
        Remote.saveDeviceName(nameDraft)
        val problem = Remote.saveConfig(serviceDraft, repoDraft, tokenDraft, apiDraft)
        showMessage(if (problem == null) "已保存，正在同步…" else problem)
    }

    /**
     * 保存开关并应用。Shizuku / Stellar 的命令与 shell 守护必须在界面主进程执行
     * （ShizukuProvider 注册在主进程），否则后台 :net 进程里拿不到 Shizuku 的 binder，
     * 会一直误报“未安装或未启动”。
     */
    fun applyKeepAlive() {
        ShizukuManager.refresh()
        val useShizuku = ShizukuManager.available && ShizukuManager.granted
        Remote.applyKeepAlive(notifyOn, guardOn, hideTaskOn, useShizuku)
        Thread({
            try {
                if (useShizuku) {
                    val ok = ShizukuManager.applyKeepAlive(context.applicationContext.packageName)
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

    fun manualLink() {
        val err = Remote.manualLink(manualAddrs)
        showMessage(err ?: "已开始连接")
    }

    Scaffold(
        // 无底栏页面：底部自行避让系统导航栏
        modifier = Modifier.navigationBarsPadding(),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "设置",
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
            // ---------------- 设备资料 ----------------
            SectionTitle("设备资料")
            Spacer(Modifier.height(8.dp))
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
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = {
                            if (nameDraft.isBlank()) {
                                showMessage("昵称不能为空")
                            } else {
                                Remote.saveDeviceName(nameDraft)
                                showMessage("昵称已保存，正在同步给对方")
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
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

            // ---------------- 同步服务 ----------------
            Spacer(Modifier.height(20.dp))
            SectionTitle("同步服务")
            Spacer(Modifier.height(8.dp))
            SectionCard {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "两台手机各自准备一个公开的 Git 仓库，用来互相留「我在哪」的纸条。两台必须选同一个平台。",
                        style = MaterialTheme.typography.bodySmall,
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
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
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
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // ---------------- 好友管理 ----------------
            Spacer(Modifier.height(20.dp))
            SectionTitle("好友管理")
            Spacer(Modifier.height(8.dp))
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
                ActionRow(title = "重新配对好友", subtitle = "配对码不一致时，到交友页重新配对一次即可修复") {
                    onOpenFriends()
                }
                ThinDivider(modifier = Modifier.padding(horizontal = 16.dp))
                ActionRow(title = "清除所有好友", subtitle = "清除后需要重新配对才能聊天", danger = true) {
                    clearConfirm = true
                }
            }

            // ---------------- 后台运行 ----------------
            Spacer(Modifier.height(20.dp))
            SectionTitle("后台运行")
            Spacer(Modifier.height(8.dp))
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
                        style = MaterialTheme.typography.labelSmall,
                        color = if (ui.serviceAlive) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.error
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = ui.keepDetail,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = shizukuStatus,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 12.dp)
                    )
                }
                ThinDivider(modifier = Modifier.padding(horizontal = 16.dp))
                ActionRow(title = "请求 Shizuku / Stellar 授权", subtitle = "授权后可在 shell 侧常驻守护，后台更稳") {
                    ShizukuManager.requestPermission()
                    scope.launch {
                        delay(1500)
                        ShizukuManager.refresh()
                    }
                    showMessage("已发起授权请求，请在弹出的窗口里确认")
                }
                ThinDivider(modifier = Modifier.padding(horizontal = 16.dp))
                ActionRow(title = "加入电池白名单", subtitle = "可选：减少系统对后台的限制") {
                    openBatterySettings()
                }
                ThinDivider(modifier = Modifier.padding(horizontal = 16.dp))
                ActionRow(
                    title = "系统应用设置（自启动 / 后台运行）",
                    subtitle = "小米/红米：打开「自启动」并点「知道了」，省电策略选「无限制」；否则退到后台会被系统冻结"
                ) {
                    openAppSystemSettings()
                }
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = { applyKeepAlive() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .heightIn(min = 48.dp)
                ) { Text("保存并应用") }
                Spacer(Modifier.height(16.dp))
            }

            // ---------------- 外观 ----------------
            Spacer(Modifier.height(20.dp))
            SectionTitle("外观")
            Spacer(Modifier.height(8.dp))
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
                }
            }

            // ---------------- 问题排查 ----------------
            Spacer(Modifier.height(20.dp))
            SectionTitle("问题排查")
            Spacer(Modifier.height(8.dp))
            SectionCard {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "手动填对方 IPv6 地址可直接发起连接，通常不需要用。",
                        style = MaterialTheme.typography.bodySmall,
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
                }
            }

            // ---------------- 关于 ----------------
            Spacer(Modifier.height(20.dp))
            SectionTitle("关于")
            Spacer(Modifier.height(8.dp))
            SectionCard {
                val versionText = remember {
                    runCatching {
                        val info = context.packageManager.getPackageInfo(context.packageName, 0)
                        val code = if (android.os.Build.VERSION.SDK_INT >= 28) {
                            info.longVersionCode
                        } else {
                            @Suppress("DEPRECATION")
                            info.versionCode.toLong()
                        }
                        "${info.versionName} ($code)"
                    }.getOrDefault("未知")
                }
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

            Spacer(Modifier.height(JetchatDimens.spaceXl))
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
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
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
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        )
    }

    if (licenseOpen) {
        AlertDialog(
            onDismissRequest = { licenseOpen = false },
            title = { Text(APACHE_LICENSE_NAME) },
            text = {
                Text(
                    APACHE_LICENSE_NOTICE,
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Normal)
                )
            },
            confirmButton = { TextButton(onClick = { licenseOpen = false }) { Text("关闭") } },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        )
    }
}

/** 带标签的输入框，Jetchat 风格大圆角 + 主色聚焦边框。 */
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
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        visualTransformation = if (hidden) PasswordVisualTransformation() else VisualTransformation.None,
        trailingIcon = trailing
    )
}

/** 一行操作：标题 + 说明 + 箭头，整行可点。 */
@Composable
private fun ActionRow(
    title: String,
    subtitle: String? = null,
    danger: Boolean = false,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (danger) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurface
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(JetchatDimens.iconSm)
        )
    }
}

/** 好友管理一行：名称 + 仓库 + 真实状态 + 删除。 */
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
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = row.repo,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = row.stateText,
                style = MaterialTheme.typography.labelSmall,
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

/** 开关行：整行可点，右侧是 M3 Switch。 */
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
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/** 胶囊选择器：等宽选项，选中用 PrimaryContainer。 */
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
                    .background(
                        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(22.dp)
                    )
                    .clickable { onSelect(value) },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
