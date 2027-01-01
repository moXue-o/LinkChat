package com.example.roamkeep.ui.screens

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.UnfoldLess
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.example.roamkeep.ChatMsg
import com.example.roamkeep.KIND_FILE
import com.example.roamkeep.KIND_IMAGE
import com.example.roamkeep.Remote
import com.example.roamkeep.ui.components.EmptyState
import com.example.roamkeep.ui.components.InitialAvatar
import com.example.roamkeep.ui.components.toneColor
import com.example.roamkeep.ui.state.ChatUi
import com.example.roamkeep.ui.state.StatusTone
import com.example.roamkeep.ui.state.rememberPolledState
import com.example.roamkeep.ui.theme.LocalIsDarkTheme
import com.example.roamkeep.ui.util.ImageCache
import com.example.roamkeep.ui.util.LocalImage
import com.example.roamkeep.ui.util.clockText
import com.example.roamkeep.ui.util.daySeparatorText
import com.example.roamkeep.ui.util.fileSizeText
import com.example.roamkeep.ui.util.openChatMedia
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** 消息流的行：微信式时间标签或一条消息。 */
private sealed interface ChatRow {
    val key: String
    val contentType: String

    data class Time(override val key: String, val label: String) : ChatRow {
        override val contentType: String get() = "time"
    }

    data class Msg(
        override val key: String,
        val msg: ChatMsg,
        val isGroupStart: Boolean,
        val topSpacing: Dp
    ) : ChatRow {
        override val contentType: String get() = "msg"
    }
}

private const val TIME_GAP_MS = 5 * 60 * 1000L
// 贴底滚动用的正向偏移：大到超过任意消息高度，LazyList 会夹到最大滚动位置，
// 让最后一条消息（包括超过一屏的大图片）的“底部”贴在输入框上方，而不是顶部对齐视口。
private const val BOTTOM_SCROLL_OFFSET = 100_000
private val MineBubbleLight = Color(0xFFA9C7DC)
private val MineBubbleTextLight = Color(0xFF102A3B)
private val AvatarBlue = Color(0xFF6F8FA9)

/**
 * 聊天页（2026 浅蓝灰改版）：
 *  - 顶栏左侧「好友名 + 在线」胶囊、右侧圆形三点菜单；
 *  - 对方白色气泡（左下小尾角），自己浅蓝灰气泡（右下小尾角）；
 *  - 时间按微信方式居中显示，组首只保留头像 + 昵称；
 *  - 底部悬浮 28dp 圆角输入卡片，左下只有一个加号按钮，与右侧发送按钮对称。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatScreen(
    onOpenFriendInfo: () -> Unit,
    onOpenFriends: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val clipboard = LocalClipboardManager.current

    val ui = rememberPolledState(key = "chat", intervalMs = 700L) { Remote.chatUi() }
    var draft by rememberSaveable(ui.peerId) { mutableStateOf("") }
    var expanded by rememberSaveable(ui.peerId) { mutableStateOf(false) }
    val listState = rememberLazyListState()

    fun showSnackbar(msg: String) {
        scope.launch { snackbarHostState.showSnackbar(msg) }
    }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val err = Remote.sendFile(uri.toString())
            if (err != null) showSnackbar(err)
        }
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val err = Remote.sendFile(uri.toString())
            if (err != null) showSnackbar(err)
        }
    }
    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val err = Remote.sendFile(uri.toString())
            if (err != null) showSnackbar(err)
        }
    }
    // 照相：系统相机把照片写到 FileProvider 暴露的 cache 文件，成功后走同一条文件发送通道
    var pendingCameraUri by rememberSaveable { mutableStateOf<String?>(null) }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = pendingCameraUri
        pendingCameraUri = null
        if (ok && uri != null) {
            val err = Remote.sendFile(uri)
            if (err != null) showSnackbar(err)
        }
    }
    val launchCamera: () -> Unit = {
        val uri = createCameraPhotoUri(context)
        if (uri != null) {
            pendingCameraUri = uri.toString()
            cameraLauncher.launch(uri)
        } else {
            showSnackbar("无法创建拍照文件")
        }
    }
    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) launchCamera() else showSnackbar("需要相机权限才能拍照")
    }
    val takePhoto: () -> Unit = {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            launchCamera()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    BackHandler(enabled = expanded && ui.peerExists) { expanded = false }

    val sendDraft: () -> Unit = {
        val text = draft.trim()
        if (text.isNotEmpty()) {
            val err = Remote.sendText(text)
            if (err == null) {
                draft = ""
                expanded = false
            } else {
                showSnackbar(err)
            }
        }
    }

    val rows = remember(ui.messages, ui.peerId) { buildRows(ui.messages) }

    val atBottom by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val total = info.totalItemsCount
            if (total == 0) true
            else {
                val last = info.visibleItemsInfo.lastOrNull()
                last != null && last.index == total - 1 &&
                    last.offset + last.size <= info.viewportEndOffset + 8
            }
        }
    }
    // 是否贴底：只有用户手指拖动列表才按停留位置改变它（上翻离开底部 → false，滑回底部 → true）。
    // 程序滚动（键盘跟随、新消息、回到底部）期间 isScrollInProgress 也会为 true，
    // 不能再据此把贴底取消，否则键盘弹起时跟到一半就停了。
    var stickToBottom by remember { mutableStateOf(true) }
    LaunchedEffect(listState) {
        snapshotFlow { atBottom }.collect { bottom ->
            // 任何方式回到底部都恢复贴底
            if (bottom) stickToBottom = true
        }
    }
    val isDragged by listState.interactionSource.collectIsDraggedAsState()
    var userDragSeen by remember { mutableStateOf(false) }
    LaunchedEffect(isDragged) {
        if (isDragged) {
            userDragSeen = true
            // 用户开始拖动/翻历史期间暂停自动贴底
            stickToBottom = false
        } else if (userDragSeen) {
            // 等手指拖动后的惯性滚动结束，再按最终停留位置判断是否继续贴底
            snapshotFlow { listState.isScrollInProgress }.first { !it }
            stickToBottom = atBottom
            userDragSeen = false
        }
    }
    // 视口高度变化（键盘弹起/收起逐帧改变列表高度）时：
    // 只有原本就在最底部（stickToBottom）才把最后一条消息保持在输入框上方，跟随键盘升起/落下。
    LaunchedEffect(listState, rows) {
        snapshotFlow { listState.layoutInfo.viewportSize.height }.collectLatest { height ->
            if (height > 0 && rows.isNotEmpty() && stickToBottom) {
                listState.scrollToItem(rows.lastIndex, BOTTOM_SCROLL_OFFSET)
            }
        }
    }
    // 贴底状态下内容自己变高（图片异步加载完成、消息状态文字变化等）把底部顶出视口时，
    // 自动再贴回底部，保证最后一条始终完整显示在输入框上方。
    LaunchedEffect(listState, rows) {
        snapshotFlow { atBottom to listState.isScrollInProgress }.collect { (bottom, scrolling) ->
            if (!bottom && stickToBottom && !scrolling && rows.isNotEmpty()) {
                listState.scrollToItem(rows.lastIndex, BOTTOM_SCROLL_OFFSET)
            }
        }
    }
    LaunchedEffect(rows.size) {
        if (rows.isEmpty()) return@LaunchedEffect
        if (stickToBottom) {
            listState.animateScrollToItem(rows.lastIndex)
            // 超过一屏的消息（大图）animateScrollToItem 会停在顶部对齐；
            // 这里补到真正的底部（普通消息本身已贴底，再滚一次无变化）。
            listState.scrollToItem(rows.lastIndex, BOTTOM_SCROLL_OFFSET)
        }
    }
    LaunchedEffect(ui.peerId) {
        stickToBottom = true
        if (rows.isNotEmpty()) listState.scrollToItem(rows.lastIndex, BOTTOM_SCROLL_OFFSET)
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .imePadding(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                ChatTopBar(
                    ui = ui,
                    onOpenFriendInfo = onOpenFriendInfo
                )
            },
            bottomBar = {
                if (ui.peerExists && !expanded) {
                    UserInput(
                        draft = draft,
                        onDraftChange = { draft = it },
                        onPickCamera = takePhoto,
                        onPickImage = { imagePicker.launch("image/*") },
                        onPickVideo = { videoPicker.launch("video/*") },
                        onPickFile = { filePicker.launch("*/*") },
                        onSend = sendDraft,
                        onExpand = { expanded = true }
                    )
                }
            }
        ) { padding ->
            val screenW = LocalConfiguration.current.screenWidthDp.dp
            val mineMax = screenW * 0.80f
            val theirsMax = screenW - 67.dp
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                if (!ui.peerExists) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        EmptyState(
                            title = "还没有好友",
                            description = "在「设备」里通过蓝牙面对面配对添加好友。",
                            primaryText = "添加好友",
                            onPrimary = onOpenFriends,
                            avatarName = "L"
                        )
                    }
                } else if (rows.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        InitialAvatar(
                            name = ui.initial,
                            size = 84.dp,
                            avatarColor = AvatarBlue,
                            contentColor = Color.White,
                            avatarB64 = ui.peerAvatar
                        )
                        Spacer(Modifier.height(18.dp))
                        Text(
                            text = "还没有消息",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "发一条消息，和对方打个招呼吧",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Normal),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(vertical = 4.dp)
                    ) {
                        items(
                            items = rows,
                            key = { it.key },
                            contentType = { it.contentType }
                        ) { row ->
                            when (row) {
                                is ChatRow.Time -> TimeLabel(row.label)
                                is ChatRow.Msg -> MessageRow(
                                    row = row,
                                    ui = ui,
                                    maxBubbleWidth = if (row.msg.mine) mineMax else theirsMax,
                                    onOpenMedia = { m ->
                                        val reason = openChatMedia(context, m)
                                        if (reason != null) showSnackbar(reason)
                                    },
                                    onCopy = { text ->
                                        clipboard.setText(AnnotatedString(text))
                                        showSnackbar("已复制")
                                    }
                                )
                            }
                        }
                    }

                    JumpToBottom(
                        enabled = !atBottom && rows.isNotEmpty(),
                        onClick = {
                            scope.launch {
                                if (rows.isNotEmpty()) {
                                    listState.animateScrollToItem(rows.lastIndex)
                                    listState.scrollToItem(rows.lastIndex, BOTTOM_SCROLL_OFFSET)
                                }
                            }
                        },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 12.dp)
                    )
                }
            }
        }
            if (expanded && ui.peerExists) {
                ExpandedComposer(
                    draft = draft,
                    onDraftChange = { draft = it },
                    onCollapse = { expanded = false },
                    onPickCamera = takePhoto,
                    onPickImage = { imagePicker.launch("image/*") },
                    onPickVideo = { videoPicker.launch("video/*") },
                    onPickFile = { filePicker.launch("*/*") },
                    onSend = sendDraft
                )
            }
        }
    }
}

/** 切成行：微信式时间标签（首条 / 跨天 / 间隔 ≥ 5 分钟）+ 连续同发送者消息分组。 */
private fun buildRows(messages: List<ChatMsg>): List<ChatRow> {
    if (messages.isEmpty()) return emptyList()
    val now = System.currentTimeMillis()
    val out = ArrayList<ChatRow>(messages.size + 4)
    var lastDay = ""
    for (i in messages.indices) {
        val m = messages[i]
        val day = daySeparatorText(m.at, now)
        val prev = if (i > 0) messages[i - 1] else null
        val gap = if (prev != null) m.at - prev.at else Long.MAX_VALUE
        val newTime = i == 0 || day != lastDay || gap >= TIME_GAP_MS || gap < 0
        if (newTime) {
            out.add(ChatRow.Time("t-${m.id}", "${day} ${clockText(m.at)}".trim()))
            lastDay = day
        }
        val prevSame = prev != null && !newTime && prev.mine == m.mine
        val top = when {
            newTime -> 0.dp
            !prevSame -> 16.dp
            else -> 4.dp
        }
        out.add(
            ChatRow.Msg(
                key = "m-${m.id}",
                msg = m,
                isGroupStart = !prevSame,
                topSpacing = top
            )
        )
    }
    return out
}

@Composable
private fun ChatTopBar(
    ui: ChatUi,
    onOpenFriendInfo: () -> Unit
) {
    val statusColor = if (ui.peerExists) toneColor(ui.tone) else MaterialTheme.colorScheme.onSurfaceVariant
    val statusText = if (ui.peerExists) ui.connectionStatus else "还没有好友"

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            shape = RoundedCornerShape(26.dp),
            color = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shadowElevation = 2.dp,
            tonalElevation = 0.dp,
            modifier = Modifier
                .weight(1f)
                .height(52.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = ui.name,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 17.sp,
                        lineHeight = 21.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.sp
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .background(if (ui.tone == StatusTone.CONNECTED) MaterialTheme.colorScheme.primary else statusColor, CircleShape)
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = 11.sp,
                            lineHeight = 14.sp,
                            fontWeight = FontWeight.Normal,
                            letterSpacing = 0.sp
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        Spacer(Modifier.width(8.dp))
        // 三个点：直接进入好友信息页
        Surface(
            onClick = onOpenFriendInfo,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shadowElevation = 2.dp,
            tonalElevation = 0.dp,
            modifier = Modifier.size(52.dp)
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Filled.MoreVert,
                    contentDescription = "好友信息",
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}

@Composable
private fun TimeLabel(label: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp, bottom = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.Normal,
                letterSpacing = 0.sp
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
        )
    }
}

/** 气泡圆角：自己右下 6dp 小尾角，对方左下 6dp 小尾角，其余 24dp。 */
private fun bubbleShape(mine: Boolean): RoundedCornerShape =
    if (mine) {
        RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomEnd = 6.dp, bottomStart = 24.dp)
    } else {
        RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomEnd = 24.dp, bottomStart = 6.dp)
    }

@Composable
private fun bubbleFill(mine: Boolean): Color {
    val dark = LocalIsDarkTheme.current
    return when {
        dark && mine -> MaterialTheme.colorScheme.primaryContainer
        dark -> MaterialTheme.colorScheme.surfaceContainerHigh
        mine -> MineBubbleLight
        else -> MaterialTheme.colorScheme.surface
    }
}

@Composable
private fun bubbleText(mine: Boolean): Color {
    val dark = LocalIsDarkTheme.current
    return when {
        dark && mine -> MaterialTheme.colorScheme.onPrimaryContainer
        mine -> MineBubbleTextLight
        else -> MaterialTheme.colorScheme.onSurface
    }
}

@Composable
private fun NameText(name: String) {
    Text(
        text = name.ifBlank { "我" },
        style = MaterialTheme.typography.labelMedium.copy(
            fontSize = 12.5.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.sp
        ),
        color = MaterialTheme.colorScheme.primary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
private fun MiniAvatar(initial: String, avatarB64: String) {
    Box(
        modifier = Modifier
            .size(28.dp)
            .border(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.30f), CircleShape)
            .padding(1.5.dp),
        contentAlignment = Alignment.Center
    ) {
        InitialAvatar(
            name = initial,
            size = 25.dp,
            avatarColor = AvatarBlue,
            contentColor = Color.White,
            avatarB64 = avatarB64
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageRow(
    row: ChatRow.Msg,
    ui: ChatUi,
    maxBubbleWidth: Dp,
    onOpenMedia: (ChatMsg) -> Unit,
    onCopy: (String) -> Unit
) {
    val msg = row.msg
    val mine = msg.mine
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = row.topSpacing)
    ) {
        if (row.isGroupStart) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (!mine) {
                    MiniAvatar(initial = ui.initial, avatarB64 = ui.peerAvatar)
                    Spacer(Modifier.width(7.dp))
                    NameText(ui.name)
                } else {
                    NameText(ui.myName)
                    Spacer(Modifier.width(7.dp))
                    MiniAvatar(initial = ui.myInitial, avatarB64 = ui.myAvatar)
                }
            }
            Spacer(Modifier.height(5.dp))
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start
        ) {
            if (!mine) Spacer(Modifier.width(51.dp))
            Column(horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
                if (mine && !msg.ok) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.ErrorOutline,
                            contentDescription = "发送失败",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "发送失败",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Normal,
                                letterSpacing = 0.sp
                            ),
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                }
                when (msg.kind) {
                    KIND_IMAGE -> ImageBubble(msg, maxBubbleWidth, onOpenMedia)
                    KIND_FILE -> FileBubble(msg, maxBubbleWidth, onOpenMedia)
                    else -> TextBubble(msg, maxBubbleWidth, onCopy)
                }
            }
            if (mine) Spacer(Modifier.width(16.dp))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TextBubble(msg: ChatMsg, maxWidth: Dp, onCopy: (String) -> Unit) {
    Surface(
        color = bubbleFill(msg.mine),
        contentColor = bubbleText(msg.mine),
        shape = bubbleShape(msg.mine),
        modifier = Modifier
            .widthIn(max = maxWidth)
            .combinedClickable(onClick = {}, onLongClick = { onCopy(msg.text) })
    ) {
        Text(
            text = msg.text,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontSize = 16.sp,
                lineHeight = 24.sp,
                letterSpacing = 0.sp
            ),
            color = bubbleText(msg.mine),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ImageBubble(msg: ChatMsg, maxWidth: Dp, onOpen: (ChatMsg) -> Unit) {
    val ready = msg.state.isEmpty() && msg.ok
    val image = rememberLocalImage(msg.path, ready)
    val maxImageWidth = maxWidth.coerceAtMost(220.dp)

    Surface(
        shape = bubbleShape(msg.mine),
        color = bubbleFill(msg.mine),
        contentColor = bubbleText(msg.mine),
        modifier = Modifier
            .widthIn(max = maxImageWidth + 8.dp)
            .combinedClickable(onClick = { onOpen(msg) }, onLongClick = {})
    ) {
        Box(modifier = Modifier.padding(4.dp)) {
            Crossfade(
                targetState = image,
                animationSpec = tween(150),
                label = "imageIn"
            ) { img ->
                if (img != null) {
                    Image(
                        bitmap = img.bitmap.asImageBitmap(),
                        contentDescription = "图片消息",
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier
                            .size(img.widthDp.dp, img.heightDp.dp)
                            .clip(RoundedCornerShape(20.dp))
                    )
                } else {
                    val placeholderText = when {
                        msg.state.isNotEmpty() -> msg.state
                        !msg.ok -> "发送失败"
                        msg.path.isEmpty() -> "图片不在本机"
                        else -> "图片已不可用"
                    }
                    val failed = !msg.ok
                    Box(
                        modifier = Modifier
                            .width(160.dp)
                            .height(110.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(if (msg.mine) Color.White.copy(alpha = 0.45f)
                            else MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = placeholderText,
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Normal),
                            color = if (failed) MaterialTheme.colorScheme.error
                            else bubbleText(msg.mine).copy(alpha = 0.65f)
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileBubble(msg: ChatMsg, maxWidth: Dp, onOpen: (ChatMsg) -> Unit) {
    val failed = !msg.ok
    val status = when {
        msg.state.isNotEmpty() -> msg.state
        failed -> "发送失败"
        msg.mine -> "已发送"
        else -> "已接收"
    }
    val subtitle = listOf(fileTypeLabel(msg.name), fileSizeText(msg.size), status)
        .filter { it.isNotBlank() }
        .joinToString(" · ")

    Surface(
        shape = bubbleShape(msg.mine),
        color = bubbleFill(msg.mine),
        contentColor = bubbleText(msg.mine),
        modifier = Modifier
            .widthIn(max = maxWidth)
            .combinedClickable(
                onClick = { onOpen(msg) },
                onLongClick = {},
                onClickLabel = "打开文件"
            )
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(
                        if (msg.mine) Color.White.copy(alpha = 0.55f)
                        else MaterialTheme.colorScheme.surfaceVariant,
                        RoundedCornerShape(12.dp)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.InsertDriveFile,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = msg.name.ifEmpty { "文件" },
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.sp
                    ),
                    color = bubbleText(msg.mine),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Normal,
                        letterSpacing = 0.sp
                    ),
                    color = if (failed) MaterialTheme.colorScheme.error
                    else bubbleText(msg.mine).copy(alpha = 0.62f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

private fun fileTypeLabel(name: String): String {
    val ext = name.substringAfterLast('.', "").lowercase()
    return when (ext) {
        "" -> "文件"
        "jpeg" -> "JPG"
        "docx" -> "DOC"
        "xlsx" -> "XLS"
        "pptx" -> "PPT"
        else -> ext.uppercase()
    }
}

@Composable
private fun JumpToBottom(enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    if (!enabled) return
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        shadowElevation = 6.dp,
        modifier = modifier
            .size(40.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.Filled.KeyboardArrowDown,
                contentDescription = "跳到最新消息",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp)
            )
        }
    }
}

/**
 * 收起状态输入栏：固定高度（不随输入内容变高）。
 * 文本区固定 48dp，外层自己滚动；上下各 12dp 渐隐带，首行位于渐隐带下方保持清晰，
 * 多行文字滚动时从渐隐带平滑淡入/淡出。
 */
@Composable
private fun UserInput(
    draft: String,
    onDraftChange: (String) -> Unit,
    onPickCamera: () -> Unit,
    onPickImage: () -> Unit,
    onPickVideo: () -> Unit,
    onPickFile: () -> Unit,
    onSend: () -> Unit,
    onExpand: () -> Unit
) {
    val canSend = draft.isNotBlank()
    var focused by remember { mutableStateOf(false) }
    val scrollState = rememberScrollState()
    val dark = LocalIsDarkTheme.current
    val fieldBg = if (dark) MaterialTheme.colorScheme.surfaceContainerHigh
    else MaterialTheme.colorScheme.surface

    LaunchedEffect(draft) {
        withFrameNanos { }
        if (scrollState.maxValue > 0) scrollState.scrollTo(scrollState.maxValue)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 6.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = fieldBg,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shadowElevation = 10.dp,
            tonalElevation = 0.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 10.dp, top = 12.dp, bottom = 10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(scrollState)
                    ) {
                        if (draft.isEmpty() && !focused) {
                            Text(
                                text = "发消息…",
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    fontSize = 16.sp,
                                    lineHeight = 24.sp,
                                    letterSpacing = 0.sp
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.62f),
                                modifier = Modifier.padding(start = 8.dp, top = 12.dp)
                            )
                        }
                        BasicTextField(
                            value = draft,
                            onValueChange = onDraftChange,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(
                                fontSize = 16.sp,
                                lineHeight = 24.sp,
                                letterSpacing = 0.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            maxLines = Int.MAX_VALUE,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 8.dp, end = 44.dp, top = 12.dp, bottom = 12.dp)
                                .onFocusChanged { focused = it.isFocused }
                        )
                    }
                    // 顶部渐隐带：0~3dp 完全遮住裁切边，随后过渡到透明
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .fillMaxWidth()
                            .padding(start = 8.dp, end = 44.dp)
                            .height(12.dp)
                            .background(
                                Brush.verticalGradient(
                                    0f to fieldBg,
                                    0.25f to fieldBg,
                                    1f to fieldBg.copy(alpha = 0f)
                                )
                            )
                    )
                    // 底部渐隐带
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .padding(start = 8.dp, end = 44.dp)
                            .height(12.dp)
                            .background(
                                Brush.verticalGradient(
                                    0f to fieldBg.copy(alpha = 0f),
                                    0.75f to fieldBg,
                                    1f to fieldBg
                                )
                            )
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .size(40.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onExpand),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.UnfoldMore,
                            contentDescription = "展开输入框",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    AttachButton(
                        onPickCamera = onPickCamera,
                        onPickImage = onPickImage,
                        onPickVideo = onPickVideo,
                        onPickFile = onPickFile
                    )
                    SendButton(canSend = canSend, onSend = onSend)
                }
            }
        }
    }
}

/**
 * 展开状态输入栏：白色输入表面紧贴状态栏下方（只留 4dp 顶边）；
 * 输入区占满剩余高度，使用外层滚动 + 上下 20dp 渐隐带；
 * 收起按钮浮在输入区右上角，底部固定加号/发送按钮。
 */
@Composable
private fun ExpandedComposer(
    draft: String,
    onDraftChange: (String) -> Unit,
    onCollapse: () -> Unit,
    onPickCamera: () -> Unit,
    onPickImage: () -> Unit,
    onPickVideo: () -> Unit,
    onPickFile: () -> Unit,
    onSend: () -> Unit
) {
    val dark = LocalIsDarkTheme.current
    val fieldBg = if (dark) MaterialTheme.colorScheme.surfaceContainerHigh
    else MaterialTheme.colorScheme.surface
    val focusRequester = remember { FocusRequester() }
    val scrollState = rememberScrollState()

    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }
    LaunchedEffect(draft) {
        withFrameNanos { }
        if (scrollState.maxValue > 0) scrollState.scrollTo(scrollState.maxValue)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(10f)
            .background(MaterialTheme.colorScheme.background)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(top = 4.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                color = fieldBg,
                contentColor = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = 10.dp, end = 10.dp, top = 10.dp, bottom = 10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(scrollState)
                        ) {
                            if (draft.isEmpty()) {
                                Text(
                                    text = "发消息…",
                                    style = MaterialTheme.typography.bodyLarge.copy(
                                        fontSize = 16.sp,
                                        lineHeight = 24.sp,
                                        letterSpacing = 0.sp
                                    ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.62f),
                                    modifier = Modifier.padding(start = 8.dp, top = 20.dp)
                                )
                            }
                            BasicTextField(
                                value = draft,
                                onValueChange = onDraftChange,
                                textStyle = MaterialTheme.typography.bodyLarge.copy(
                                    fontSize = 16.sp,
                                    lineHeight = 24.sp,
                                    letterSpacing = 0.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                maxLines = Int.MAX_VALUE,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 8.dp, end = 44.dp, top = 20.dp, bottom = 20.dp)
                                    .focusRequester(focusRequester)
                            )
                        }
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .fillMaxWidth()
                                .padding(start = 8.dp, end = 44.dp)
                                .height(20.dp)
                                .background(
                                    Brush.verticalGradient(
                                        0f to fieldBg,
                                        0.2f to fieldBg,
                                        1f to fieldBg.copy(alpha = 0f)
                                    )
                                )
                        )
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .fillMaxWidth()
                                .padding(start = 8.dp, end = 44.dp)
                                .height(20.dp)
                                .background(
                                    Brush.verticalGradient(
                                        0f to fieldBg.copy(alpha = 0f),
                                        0.8f to fieldBg,
                                        1f to fieldBg
                                    )
                                )
                        )
                        IconButton(
                            onClick = onCollapse,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .size(40.dp)
                                .background(
                                    Brush.radialGradient(
                                        listOf(fieldBg, fieldBg.copy(alpha = 0.5f), Color.Transparent)
                                    ),
                                    CircleShape
                                )
                        ) {
                            Icon(
                                imageVector = Icons.Filled.UnfoldLess,
                                contentDescription = "收起输入框",
                                modifier = Modifier.size(20.dp),
                                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.9f)
                            )
                        }
                    }

                    Spacer(Modifier.height(8.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        AttachButton(
                            onPickCamera = onPickCamera,
                            onPickImage = onPickImage,
                            onPickVideo = onPickVideo,
                            onPickFile = onPickFile
                        )
                        SendButton(canSend = draft.isNotBlank(), onSend = onSend)
                    }
                }
            }
        }
    }
}

/**
 * 左下加号 + 附件菜单（与 Agora 相同的 Material3 方案）：
 * 使用 ExposedDropdownMenuBox + ExposedDropdownMenu，菜单的开合过渡动画由 Material3 内置提供，
 * 展开 / 收起完全对称；24dp 圆角、surfaceContainer 底色、124dp 宽胶囊项，四项：照相 / 照片 / 视频 / 文件。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AttachButton(
    onPickCamera: () -> Unit,
    onPickImage: () -> Unit,
    onPickVideo: () -> Unit,
    onPickFile: () -> Unit,
    modifier: Modifier = Modifier
) {
    var open by remember { mutableStateOf(false) }
    // 菜单是 focusable Popup：点加号关闭时，触摸会先触发 onDismissRequest，再穿透到加号的 clickable，
    // 若不记录关闭时间就会立刻被重新打开。与 Agora 相同，用 250ms 去抖避免“关了又开”。
    var lastDismissAt by remember { mutableStateOf(0L) }

    ExposedDropdownMenuBox(
        expanded = open,
        onExpandedChange = {},
        modifier = modifier
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled = true)
                .clickable {
                    if (open) {
                        open = false
                    } else if (System.currentTimeMillis() - lastDismissAt > 250L) {
                        open = true
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = "添加附件",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp)
            )
        }
        ExposedDropdownMenu(
            expanded = open,
            onDismissRequest = {
                if (open) {
                    open = false
                    lastDismissAt = System.currentTimeMillis()
                }
            },
            matchAnchorWidth = false,
            shape = RoundedCornerShape(24.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            tonalElevation = 2.dp,
            shadowElevation = 8.dp
        ) {
            AttachMenuItem(Icons.Rounded.PhotoCamera, "照相") {
                open = false
                onPickCamera()
            }
            AttachMenuItem(Icons.Rounded.Image, "照片") {
                open = false
                onPickImage()
            }
            AttachMenuItem(Icons.Rounded.Videocam, "视频") {
                open = false
                onPickVideo()
            }
            AttachMenuItem(Icons.Rounded.AttachFile, "文件") {
                open = false
                onPickFile()
            }
        }
    }
}

@Composable
private fun AttachMenuItem(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .height(48.dp)
            .width(124.dp)
            .clip(RoundedCornerShape(24.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp)
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontSize = 15.sp,
                lineHeight = 20.sp,
                letterSpacing = 0.sp
            ),
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun SendButton(canSend: Boolean, onSend: () -> Unit) {
    val dark = LocalIsDarkTheme.current
    FilledIconButton(
        onClick = onSend,
        enabled = canSend,
        shape = CircleShape,
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            disabledContainerColor = if (dark) MaterialTheme.colorScheme.surfaceVariant
            else Color(0xFFC5D4DF),
            disabledContentColor = if (dark) MaterialTheme.colorScheme.onSurfaceVariant
            else Color(0xFF6B8396)
        ),
        modifier = Modifier.size(48.dp)
    ) {
        Icon(
            imageVector = Icons.Filled.ArrowUpward,
            contentDescription = "发送",
            modifier = Modifier.size(22.dp)
        )
    }
}

/** 为系统相机准备一个临时输出文件（cache/camera/photo_*.jpg），并通过 FileProvider 暴露可写 Uri。 */
private fun createCameraPhotoUri(context: Context): Uri? = try {
    val dir = File(context.cacheDir, "camera").apply { mkdirs() }
    // 顺手清理一天前的旧拍照临时文件
    val cutoff = System.currentTimeMillis() - 24L * 60 * 60 * 1000
    dir.listFiles()?.forEach { f -> if (f.isFile && f.lastModified() < cutoff) f.delete() }
    val file = File(dir, "photo_${System.currentTimeMillis()}.jpg")
    FileProvider.getUriForFile(context, context.packageName + ".files", file)
} catch (_: Throwable) {
    null
}

@Composable
private fun rememberLocalImage(path: String, enabled: Boolean): LocalImage? {
    val density = LocalDensity.current.density
    val image by produceState<LocalImage?>(
        initialValue = null,
        path,
        density,
        enabled
    ) {
        value = if (enabled && path.isNotEmpty()) {
            withContext(Dispatchers.IO) { ImageCache.load(path, density) }
        } else {
            null
        }
    }
    return image
}
