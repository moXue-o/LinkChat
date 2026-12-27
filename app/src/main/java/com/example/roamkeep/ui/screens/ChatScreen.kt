package com.example.roamkeep.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.roamkeep.Chat
import com.example.roamkeep.ChatMsg
import com.example.roamkeep.FileTransfer
import com.example.roamkeep.KIND_FILE
import com.example.roamkeep.KIND_IMAGE
import com.example.roamkeep.R
import com.example.roamkeep.ui.components.EmptyState
import com.example.roamkeep.ui.components.InitialAvatar
import com.example.roamkeep.ui.components.JetchatLogo
import com.example.roamkeep.ui.components.toneColor
import com.example.roamkeep.ui.state.ChatUi
import com.example.roamkeep.ui.state.buildActiveChatUi
import com.example.roamkeep.ui.state.rememberPolledState
import com.example.roamkeep.ui.util.ImageCache
import com.example.roamkeep.ui.util.LocalImage
import com.example.roamkeep.ui.util.clockText
import com.example.roamkeep.ui.util.daySeparatorText
import com.example.roamkeep.ui.util.fileSendBlockReason
import com.example.roamkeep.ui.util.fileSizeText
import com.example.roamkeep.ui.util.openChatMedia
import com.example.roamkeep.ui.theme.LocalIsDarkTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 消息流的行：日期分隔或一条消息（已算好是否分组尾部、上间距）。 */
private sealed interface ChatRow {
    val key: String
    val contentType: String

    data class Day(override val key: String, val label: String) : ChatRow {
        override val contentType: String get() = "day"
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

/**
 * 聊天主页（Jetchat Conversation 照搬 + 本 App 数据适配）。
 * 背景为 surfaceContainer（蓝灰底），顶栏是圆角频道胶囊 + 主色圆按钮，
 * 中间为分组气泡流（自己 inversePrimary / 对方 primaryContainer），底部是 Jetchat 卡片式输入栏。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatScreen(
    onOpenDrawer: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenFriends: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val clipboard = LocalClipboardManager.current

    // 主页始终跟随当前好友；700ms 轮询，消息列表按 Chat.version 缓存
    val ui = rememberPolledState(key = "chat", intervalMs = 700L) { buildActiveChatUi() }
    var draft by rememberSaveable(ui.peerId) { mutableStateOf("") }
    val listState = rememberLazyListState()

    fun showSnackbar(msg: String) {
        scope.launch { snackbarHostState.showSnackbar(msg) }
    }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) FileTransfer.sendAsync(context, uri)
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) FileTransfer.sendAsync(context, uri)
    }

    // 只有消息列表或好友变化时才重新分组，轮询 tick 不重算
    val rows = remember(ui.messages, ui.peerId) { buildRows(ui.messages) }

    // 新消息到达且用户就在底部时才自动滚动
    LaunchedEffect(rows.size) {
        if (rows.isEmpty()) return@LaunchedEffect
        if (!listState.canScrollForward) listState.animateScrollToItem(rows.lastIndex)
    }
    // 进入主页/切换好友后直接落在最新消息
    LaunchedEffect(ui.peerId) {
        if (rows.isNotEmpty()) listState.scrollToItem(rows.lastIndex)
    }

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

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.surfaceContainer
    ) {
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .imePadding(),
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                ChatTopBar(
                    ui = ui,
                    onOpenDrawer = onOpenDrawer,
                    onOpenFriends = onOpenFriends
                )
            },
            bottomBar = {
                // 没有好友时不显示输入栏
                if (ui.peerExists) {
                    UserInput(
                        draft = draft,
                        onDraftChange = { draft = it },
                        onPickImage = {
                            val reason = fileSendBlockReason()
                            if (reason != null) showSnackbar(reason) else imagePicker.launch("image/*")
                        },
                        onPickFile = {
                            val reason = fileSendBlockReason()
                            if (reason != null) showSnackbar(reason) else filePicker.launch("*/*")
                        },
                        onSend = {
                            val text = draft.trim()
                            if (text.isNotEmpty()) {
                                val err = Chat.send(text)
                                if (err == null) draft = "" else showSnackbar(err)
                            }
                        }
                    )
                }
            }
        ) { padding ->
            val maxBubble = (LocalConfiguration.current.screenWidthDp * 0.72f).dp
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                if (!ui.peerExists) {
                    // 没有好友的空状态（Jetchat 风格：居中头像 + 标题 + 说明 + 扫码按钮）
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        EmptyState(
                            title = "还没有好友",
                            description = "面对面打开添加好友：一方出示二维码，另一方扫一扫，通过蓝牙安全配对。",
                            primaryText = "添加好友",
                            onPrimary = onOpenFriends,
                            avatarName = "L"
                        )
                    }
                } else if (rows.isEmpty()) {
                    // 有好友但还没有任何消息：轻量空状态，不虚构聊天记录
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(92.dp)
                                .background(MaterialTheme.colorScheme.surface, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            InitialAvatar(name = ui.initial, size = 80.dp, avatarB64 = ui.peerAvatar)
                        }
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
                        contentPadding = PaddingValues(horizontal = 0.dp, vertical = 8.dp)
                    ) {
                        items(
                            items = rows,
                            key = { it.key },
                            contentType = { it.contentType }
                        ) { row ->
                            when (row) {
                                is ChatRow.Day -> DayHeader(row.label)
                                is ChatRow.Msg -> MessageRow(
                                    row = row,
                                    ui = ui,
                                    maxBubbleWidth = maxBubble,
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

                    // 离开底部时底部居中浮起 Jetchat JumpToBottom 按钮
                    JumpToBottom(
                        enabled = !atBottom && rows.isNotEmpty(),
                        onClick = {
                            scope.launch {
                                if (rows.isNotEmpty()) listState.animateScrollToItem(rows.lastIndex)
                            }
                        },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 16.dp)
                    )
                }
            }
        }
    }
}

/** 把消息列表切成行：日期分隔 + 连续同发送者合并成组，并算好每条的上间距。 */
private fun buildRows(messages: List<ChatMsg>): List<ChatRow> {
    if (messages.isEmpty()) return emptyList()
    // 每条消息的日期标签只格式化一次
    val labels = Array(messages.size) { daySeparatorText(messages[it].at) }
    val out = ArrayList<ChatRow>(messages.size + 4)
    var lastLabel = ""
    for (i in messages.indices) {
        val m = messages[i]
        val label = labels[i]
        val newDay = label != lastLabel
        if (newDay) {
            out.add(ChatRow.Day("day-${m.id}", label))
            lastLabel = label
        }
        // 连续同一发送者的第一条（组首）显示头像与作者名/时间，后面的连发消息不再重复
        val prevSame = !newDay && i > 0 && messages[i - 1].mine == m.mine
        val top = when {
            newDay -> 4.dp
            !prevSame -> 20.dp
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

/**
 * 顶栏（Jetchat 最新 ChannelNameBar 风格）：
 * 左侧品牌 Logo 打开抽屉；中间是半透明圆角频道胶囊（名字 + 真实连接状态 + 状态圆点）；
 * 右侧只有一个主色圆形按钮：进入独立的“添加好友”页。
 */
@Composable
private fun ChatTopBar(
    ui: ChatUi,
    onOpenDrawer: () -> Unit,
    onOpenFriends: () -> Unit
) {
    val statusColor = if (ui.peerExists) toneColor(ui.tone) else MaterialTheme.colorScheme.onSurfaceVariant
    val statusText = if (ui.peerExists) ui.connectionStatus else "还没有好友"
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .height(64.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onOpenDrawer, modifier = Modifier.size(48.dp)) {
                JetchatLogo(size = 30.dp)
            }
            Spacer(Modifier.width(2.dp))
            Surface(
                onClick = onOpenDrawer,
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                contentColor = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = ui.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .background(statusColor, CircleShape)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontWeight = FontWeight.Normal
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            FilledIconButton(
                onClick = onOpenFriends,
                modifier = Modifier.size(40.dp),
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                )
            ) {
                Icon(
                    imageVector = Icons.Filled.PersonAdd,
                    contentDescription = "添加好友",
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

/** 日期分隔（Jetchat 最新 DayHeader）：两侧细线，中间日期文字。 */
@Composable
private fun DayHeader(label: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .heightIn(min = 24.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 16.dp)
        )
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
        )
    }
}

/** 气泡圆角（Jetchat 最新）：自己右上 4dp，对方左上 4dp，其余 20dp。 */
private fun bubbleShape(mine: Boolean): RoundedCornerShape =
    if (mine) {
        RoundedCornerShape(topStart = 20.dp, topEnd = 4.dp, bottomEnd = 20.dp, bottomStart = 20.dp)
    } else {
        RoundedCornerShape(topStart = 4.dp, topEnd = 20.dp, bottomEnd = 20.dp, bottomStart = 20.dp)
    }

/**
 * 气泡底色：
 * 浅色照搬 Jetchat 最新（自己 inversePrimary，对方 primaryContainer）；
 * 深色下改用低饱和的深蓝 / 深灰蓝，避免两种高饱和亮蓝糊成一片。
 */
@Composable
private fun bubbleFill(mine: Boolean): Color {
    val dark = LocalIsDarkTheme.current
    return when {
        dark && mine -> Color(0xFF243B84)
        dark -> MaterialTheme.colorScheme.surfaceContainerHighest
        mine -> MaterialTheme.colorScheme.inversePrimary
        else -> MaterialTheme.colorScheme.primaryContainer
    }
}

@Composable
private fun bubbleText(): Color = MaterialTheme.colorScheme.onSurface

/** 聊天流头像（Jetchat 最新 AuthorAvatar）：42dp，彩色外环 + 页面底色内环；有自定义头像时显示图片。 */
@Composable
private fun MessageAvatar(initial: String, borderColor: Color, avatarB64: String = "") {
    Box(
        modifier = Modifier
            .padding(horizontal = 16.dp)
            .size(42.dp)
            .border(2.dp, borderColor, CircleShape)
            .padding(3.dp)
            .border(2.dp, MaterialTheme.colorScheme.surfaceContainer, CircleShape)
            .padding(2.dp),
        contentAlignment = Alignment.Center
    ) {
        InitialAvatar(name = initial, size = 32.dp, avatarB64 = avatarB64)
    }
}

/**
 * 一条消息（Jetchat 最新 Message 布局）：
 * 连续同一发送者的消息只在第一条（最早的一条）显示头像与作者胶囊，后续连发消息不再重复；
 * 作者胶囊在气泡上方，头像顶部对齐。
 */
@Composable
private fun MessageRow(
    row: ChatRow.Msg,
    ui: ChatUi,
    maxBubbleWidth: Dp,
    onOpenMedia: (ChatMsg) -> Unit,
    onCopy: (String) -> Unit
) {
    val msg = row.msg
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = row.topSpacing),
        horizontalArrangement = if (msg.mine) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Top
    ) {
        if (!msg.mine) {
            if (row.isGroupStart) {
                MessageAvatar(
                    initial = ui.initial,
                    borderColor = MaterialTheme.colorScheme.tertiary,
                    avatarB64 = ui.peerAvatar
                )
            } else {
                // 非组首消息占位：头像 42dp + 左右各 16dp，保证整组对齐
                Spacer(Modifier.width(74.dp))
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            horizontalAlignment = if (msg.mine) Alignment.End else Alignment.Start
        ) {
            if (row.isGroupStart) {
                AuthorPill(
                    name = if (msg.mine) ui.myName else ui.name,
                    msg = msg
                )
                Spacer(Modifier.height(6.dp))
            }
            // 连发消息里的失败项：组首胶囊上已有红色感叹号，其余失败的单独在气泡上方提示
            if (msg.mine && !msg.ok && !row.isGroupStart) {
                Icon(
                    imageVector = Icons.Filled.ErrorOutline,
                    contentDescription = "发送失败",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(Modifier.height(2.dp))
            }
            when (msg.kind) {
                KIND_IMAGE -> ImageBubble(msg, maxBubbleWidth, onOpenMedia)
                KIND_FILE -> FileBubble(msg, maxBubbleWidth, onOpenMedia)
                else -> TextBubble(msg, maxBubbleWidth, onCopy)
            }
        }
        if (msg.mine) {
            if (row.isGroupStart) {
                MessageAvatar(
                    initial = ui.myInitial,
                    borderColor = MaterialTheme.colorScheme.primary,
                    avatarB64 = ui.myAvatar
                )
            } else {
                Spacer(Modifier.width(74.dp))
            }
        }
    }
}

/**
 * 作者名 + 时间胶囊（Jetchat 最新 AuthorNameTimestamp）。
 * 浅色 secondaryContainer 底；深色改用深灰容器，避免整屏高饱和蓝。
 * 自己的消息在胶囊尾部显示发送结果：成功 ✓，失败红色感叹号。
 */
@Composable
private fun AuthorPill(name: String, msg: ChatMsg) {
    val dark = LocalIsDarkTheme.current
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = if (dark) MaterialTheme.colorScheme.surfaceContainerHigh
        else MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = name.ifBlank { if (msg.mine) "我" else "对方" },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = clockText(msg.at),
                style = MaterialTheme.typography.bodySmall,
                color = if (dark) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.onSecondaryContainer
            )
            if (msg.mine && msg.ok) {
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = "已发送",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(14.dp)
                )
            } else if (msg.mine && !msg.ok) {
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Filled.ErrorOutline,
                    contentDescription = "发送失败",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TextBubble(msg: ChatMsg, maxWidth: Dp, onCopy: (String) -> Unit) {
    Surface(
        color = bubbleFill(msg.mine),
        contentColor = bubbleText(),
        shape = bubbleShape(msg.mine),
        modifier = Modifier
            .widthIn(max = maxWidth)
            .combinedClickable(onClick = {}, onLongClick = { onCopy(msg.text) })
    ) {
        Text(
            text = msg.text,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ImageBubble(msg: ChatMsg, maxWidth: Dp, onOpen: (ChatMsg) -> Unit) {
    // 传输中/失败时不读半截文件，避免把残缺图片解出来
    val ready = msg.state.isEmpty() && msg.ok
    val image = rememberLocalImage(msg.path, ready)
    val maxImageWidth = maxWidth.coerceAtMost(220.dp)

    Surface(
        shape = bubbleShape(msg.mine),
        color = bubbleFill(msg.mine),
        contentColor = bubbleText(),
        modifier = Modifier
            .widthIn(max = maxImageWidth + 8.dp)
            .combinedClickable(onClick = { onOpen(msg) }, onLongClick = {})
    ) {
        Box(modifier = Modifier.padding(4.dp)) {
            // 加载完成短淡入，避免闪烁
            Crossfade(
                targetState = image,
                animationSpec = tween(150),
                label = "imageIn"
            ) { img ->
                if (img != null) {
                    // 尺寸严格按原图比例，边框与图片严丝合缝
                    Image(
                        bitmap = img.bitmap.asImageBitmap(),
                        contentDescription = "图片消息",
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier
                            .size(img.widthDp.dp, img.heightDp.dp)
                            .clip(RoundedCornerShape(16.dp))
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
                            .clip(RoundedCornerShape(16.dp))
                            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = placeholderText,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (failed) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant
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
        contentColor = bubbleText(),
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
                        MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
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
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (failed) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/** 扩展名 → 用户看得懂的类型标签。 */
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

/** Jetchat JumpToBottom：离开底部时底部居中浮起的小圆按钮。 */
@Composable
private fun JumpToBottom(enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val alpha by animateFloatAsState(if (enabled) 1f else 0f, label = "jumpAlpha")
    val scale by animateFloatAsState(if (enabled) 1f else 0.6f, label = "jumpScale")
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        shadowElevation = 6.dp,
        modifier = modifier
            .size(40.dp)
            .graphicsLayer {
                this.alpha = alpha
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .clickable(enabled = enabled, onClick = onClick)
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
 * Jetchat 最新 UserInput 风格输入栏：
 * 32dp 大圆角卡片，聚焦时底色加深并出现 primary 边框与阴影；
 * 上半部是多行文本，下半部是 primary 着色工具图标 + 右下角宽版主色发送圆钮。
 */
@Composable
private fun UserInput(
    draft: String,
    onDraftChange: (String) -> Unit,
    onPickImage: () -> Unit,
    onPickFile: () -> Unit,
    onSend: () -> Unit
) {
    val canSend = draft.isNotBlank()
    var focused by remember { mutableStateOf(false) }
    val dark = LocalIsDarkTheme.current
    val cardShape = RoundedCornerShape(32.dp)

    val idleCardColor = if (dark) MaterialTheme.colorScheme.surfaceContainerHigh
    else MaterialTheme.colorScheme.surfaceContainer
    val surfaceColor by animateColorAsState(
        targetValue = if (focused) MaterialTheme.colorScheme.surfaceContainerHighest
        else idleCardColor,
        animationSpec = tween(250),
        label = "inputSurfaceColor"
    )
    val borderColor by animateColorAsState(
        targetValue = if (focused) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.primary.copy(alpha = 0f),
        animationSpec = tween(250),
        label = "inputBorderColor"
    )
    val shadowElevation by animateDpAsState(
        targetValue = if (focused) 10.dp else 3.dp,
        animationSpec = tween(250),
        label = "inputShadow"
    )
    val sendAlpha by animateFloatAsState(
        targetValue = if (canSend) 1f else 0.9f,
        animationSpec = tween(180),
        label = "sendAlpha"
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 8.dp)
    ) {
        Surface(
            shape = cardShape,
            color = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .fillMaxWidth()
                .shadow(
                    elevation = shadowElevation,
                    shape = cardShape,
                    clip = false,
                    ambientColor = MaterialTheme.colorScheme.primary,
                    spotColor = MaterialTheme.colorScheme.primary
                )
                .background(surfaceColor, cardShape)
                .border(1.dp, borderColor, cardShape)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // 上半部：多行输入（Jetchat titleLarge 字号）
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 24.dp, top = 20.dp, end = 24.dp, bottom = 8.dp)
                        .heightIn(min = 32.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (draft.isEmpty() && !focused) {
                        Text(
                            text = "发消息…",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    BasicTextField(
                        value = draft,
                        onValueChange = onDraftChange,
                        textStyle = MaterialTheme.typography.titleLarge.copy(
                            color = MaterialTheme.colorScheme.onSurface
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        maxLines = 4,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { focused = it.isFocused }
                    )
                }
                // 下半部：工具按钮 + 宽版发送按钮
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                        .padding(start = 12.dp, end = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onPickImage, modifier = Modifier.size(48.dp)) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_insert_photo),
                            contentDescription = "发送图片",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                    IconButton(onClick = onPickFile, modifier = Modifier.size(48.dp)) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.InsertDriveFile,
                            contentDescription = "发送文件",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    FilledIconButton(
                        onClick = onSend,
                        enabled = canSend,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            disabledContainerColor = Color.Transparent,
                            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                                alpha = 0.54f
                            )
                        ),
                        modifier = Modifier
                            .width(60.dp)
                            .height(44.dp)
                            .graphicsLayer { this.alpha = sendAlpha }
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_send),
                            contentDescription = "发送",
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
            }
        }
    }
}

/** 本地图片异步加载（IO 线程 + 内存缓存），主线程不解码。 */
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
