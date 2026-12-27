package com.example.roamkeep.ui.screens

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.roamkeep.BleCentral
import com.example.roamkeep.BlePeripheral
import com.example.roamkeep.BlePermissions
import com.example.roamkeep.Core
import com.example.roamkeep.Pairing
import com.example.roamkeep.Rendezvous
import com.example.roamkeep.ui.components.InitialAvatar
import com.example.roamkeep.ui.components.SectionCard
import com.example.roamkeep.ui.components.SectionTitle
import com.example.roamkeep.ui.components.ThinDivider
import com.example.roamkeep.ui.state.rememberPolledState
import com.example.roamkeep.ui.util.toast
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.ResultPoint
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.journeyapps.barcodescanner.BarcodeCallback
import com.journeyapps.barcodescanner.BarcodeResult
import com.journeyapps.barcodescanner.BarcodeView
import com.journeyapps.barcodescanner.DefaultDecoderFactory
import java.security.KeyPair
import java.util.concurrent.atomic.AtomicBoolean

private enum class FriendsTab { PRESENT, SCAN }

/** 交友页状态机。 */
private sealed interface PairPhase {
    /** 等待用户点“出示二维码”或“打开扫一扫” */
    data object Idle : PairPhase

    /** 被扫方：正在展示二维码等待对方扫码。 */
    data class Waiting(val invite: Pairing.Invite) : PairPhase

    /** 被扫方：已收到对方请求，等待输入对方屏幕上的配对码。 */
    data class EnterCode(
        val invite: Pairing.Invite,
        val key: ByteArray,
        val aad: ByteArray,
        val peerPub: String,
        val peer: Pairing.PeerInfo
    ) : PairPhase

    /** 扫码方：正在通过蓝牙找对方 / 建立安全连接 / 等对方允许。 */
    data class Connecting(val scanned: Pairing.Scanned, val code: String, val detail: String) : PairPhase
    data class AwaitPermission(val scanned: Pairing.Scanned, val code: String) : PairPhase

    data class Success(val peerId: String, val peerName: String) : PairPhase
    data class Failed(val message: String, val tab: FriendsTab) : PairPhase
}

private data class FriendItem(
    val deviceId: String,
    val name: String,
    val repo: String,
    val status: String,
    val bad: Boolean,
    val avatar: String = ""
)

private fun friendList(): List<FriendItem> = Rendezvous.peersSnapshot().map { p ->
    val status = when {
        p.deviceId == Core.activePeerId && (Core.tcpOk || Core.stateOk) -> "已连接"
        p.lastError.isNotEmpty() -> p.lastError
        p.lastSeen > 0L -> "已配对"
        else -> "已配对，等待第一次同步"
    }
    FriendItem(p.deviceId, p.name, p.repo, status, p.lastError.isNotEmpty(), p.avatarB64)
}

/**
 * 交友页：一方出示二维码，另一方扫一扫，两台手机通过蓝牙完成安全配对。
 * 二维码只含一次性邀请 + 临时公钥；蓝牙上交换的资料全部用 ECDH + AES-256-GCM 加密；
 * 被扫方必须输入对方手机上的 6 位配对码才允许配对。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FriendsScreen(
    onBack: () -> Unit,
    onOpenChat: (String) -> Unit,
    onOpenSettings: () -> Unit
) {
    val context = LocalContext.current
    val appContext = context.applicationContext

    var tab by rememberSaveable { mutableStateOf(FriendsTab.PRESENT) }
    var phase by remember { mutableStateOf<PairPhase>(PairPhase.Idle) }
    var hint by remember { mutableStateOf<String?>(null) }
    var codeInput by remember { mutableStateOf("") }
    var codeError by remember { mutableStateOf<String?>(null) }
    var wrongAttempts by remember { mutableStateOf(0) }
    var sending by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<FriendItem?>(null) }
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    var pendingAfterPermission by remember { mutableStateOf<(() -> Unit)?>(null) }
    var pendingAfterEnable by remember { mutableStateOf<(() -> Unit)?>(null) }
    var scanPermTick by remember { mutableStateOf(0) }

    val peripheral = remember { BlePeripheral(appContext) }
    val central = remember { BleCentral(appContext) }
    val configProblem = rememberPolledState(key = "friends_cfg", intervalMs = 1500L) {
        Rendezvous.configProblem().orEmpty()
    }
    val friends = rememberPolledState(key = "friends_list", intervalMs = 1200L) { friendList() }

    DisposableEffect(Unit) {
        onDispose {
            peripheral.stop()
            central.stop()
        }
    }

    // ---------------- 扫码方：收到对方允许后的回执 ----------------

    fun handleOk(s: Pairing.Scanned, key: ByteArray, aad: ByteArray, data: ByteArray) {
        val env = Pairing.parseEnvelope(data) ?: run {
            central.stop()
            phase = PairPhase.Failed("配对回执无法解析，请重试", FriendsTab.SCAN)
            return
        }
        val payload = try {
            Pairing.openPayload(key, aad, env, "ok", s.inviteId)
        } catch (_: Throwable) {
            null
        } ?: run {
            central.stop()
            phase = PairPhase.Failed("配对校验失败：对方回执无法验证", FriendsTab.SCAN)
            return
        }
        val peer = Pairing.PeerInfo.from(payload) ?: run {
            central.stop()
            phase = PairPhase.Failed("对方的回执不完整", FriendsTab.SCAN)
            return
        }
        val err = Rendezvous.addPairedPeer(peer.svc, peer.repo, peer.secret, peer.deviceId, peer.name)
        central.stop()
        if (err != null) {
            phase = PairPhase.Failed(err, FriendsTab.SCAN)
        } else {
            phase = PairPhase.Success(peer.deviceId, peer.name)
        }
    }

    // ---------------- 扫码方：扫到二维码后开始蓝牙配对 ----------------

    fun onQrRaw(raw: String) {
        val text = raw.trim()
        hint = null
        tab = FriendsTab.SCAN
        if (text.startsWith("RK2|") || text.startsWith("P2P|")) {
            phase = PairPhase.Failed("这是旧版二维码，不再用于新配对；请让对方打开「添加好友」出示新的交友码", FriendsTab.SCAN)
            return
        }
        val s = Pairing.parseQr(text)
        if (s == null) {
            phase = PairPhase.Failed("这不是 LinkChat 的交友二维码", FriendsTab.SCAN)
            return
        }
        if (s.deviceId == Rendezvous.deviceId) {
            phase = PairPhase.Failed("这是你自己的二维码，请扫对方的码", FriendsTab.SCAN)
            return
        }
        if (System.currentTimeMillis() > s.expiresAt) {
            phase = PairPhase.Failed("二维码已过期，请让对方点“换一张二维码”后再扫", FriendsTab.SCAN)
            return
        }
        val kp: KeyPair
        val bPub: String
        val key: ByteArray
        val aad: ByteArray
        val code: String
        try {
            kp = Pairing.newKeyPair()
            bPub = Pairing.encodePublic(kp.public)
            aad = Pairing.transcript(s.inviteId, s.pubB64, bPub)
            key = Pairing.deriveKey(kp.private, s.pubB64, s.pubB64, bPub, s.inviteId)
            code = Pairing.verifyCode(key, s.inviteId, s.pubB64, bPub)
        } catch (_: Throwable) {
            phase = PairPhase.Failed("本机安全握手初始化失败，请重试", FriendsTab.SCAN)
            return
        }
        val me = Pairing.PeerInfo(
            Rendezvous.deviceId,
            Rendezvous.deviceName,
            Rendezvous.selfServiceTag(),
            Rendezvous.repo,
            Rendezvous.secret,
            ""
        ).toJson().put("nonce", s.nonce)
        val hello = try {
            Pairing.buildHello(s.inviteId, bPub, key, aad, me)
        } catch (_: Throwable) {
            phase = PairPhase.Failed("配对资料加密失败，请重试", FriendsTab.SCAN)
            return
        }
        phase = PairPhase.Connecting(s, code, "正在通过蓝牙寻找对方…")
        central.start(s.inviteId, hello, object : BleCentral.Listener {
            override fun onStatus(text: String) {
                if (text == "WAIT_PERMISSION") {
                    if (phase is PairPhase.Connecting) phase = PairPhase.AwaitPermission(s, code)
                } else {
                    val cur = phase
                    if (cur is PairPhase.Connecting) phase = cur.copy(detail = text)
                }
            }

            override fun onMessage(data: ByteArray) {
                handleOk(s, key, aad, data)
            }

            override fun onError(message: String) {
                val cur = phase
                if (cur is PairPhase.Connecting || cur is PairPhase.AwaitPermission) {
                    phase = PairPhase.Failed(message, FriendsTab.SCAN)
                }
            }
        })
    }

    // ---------------- 被扫方：收到加密请求，等待输入配对码 ----------------

    fun handleHello(invite: Pairing.Invite, data: ByteArray) {
        if (phase !is PairPhase.Waiting) return
        val env = Pairing.parseEnvelope(data) ?: return
        if (env.optString("t") != "hello" || env.optString("inv") != invite.inviteId) return
        val bPub = Pairing.helloPub(env) ?: return
        val key: ByteArray
        val aad: ByteArray
        try {
            aad = Pairing.transcript(invite.inviteId, invite.pubB64, bPub)
            key = Pairing.deriveKey(invite.keyPair.private, bPub, invite.pubB64, bPub, invite.inviteId)
        } catch (_: Throwable) {
            Core.log("配对：收到无法验证的请求，已忽略")
            return
        }
        val payload = Pairing.openPayload(key, aad, env, "hello", invite.inviteId) ?: run {
            Core.log("配对：收到无法解密的请求，已忽略")
            return
        }
        val peer = Pairing.PeerInfo.from(payload) ?: return
        val problem = Rendezvous.pairProblem(peer.svc, peer.repo, peer.secret, peer.deviceId)
        if (problem != null) {
            peripheral.dropPeer()
            phase = PairPhase.Failed(problem, FriendsTab.PRESENT)
            return
        }
        codeInput = ""
        codeError = null
        wrongAttempts = 0
        sending = false
        phase = PairPhase.EnterCode(invite, key, aad, bPub, peer)
    }

    // ---------------- 被扫方：生成 / 刷新一次性邀请并开始蓝牙广播 ----------------

    fun startPresent() {
        central.stop()
        codeInput = ""
        codeError = null
        wrongAttempts = 0
        sending = false
        val msg = BlePermissions.ready(context)
        if (msg != null) {
            phase = PairPhase.Failed(msg, FriendsTab.PRESENT)
            return
        }
        val invite = try {
            Pairing.newInvite()
        } catch (_: Throwable) {
            phase = PairPhase.Failed("无法生成配对二维码，请重试", FriendsTab.PRESENT)
            return
        }
        nowMs = System.currentTimeMillis()
        val ok = peripheral.start(invite.inviteId, object : BlePeripheral.Listener {
            override fun onReady() {}
            override fun onMessage(data: ByteArray) {
                handleHello(invite, data)
            }

            override fun onError(message: String) {
                if (tab == FriendsTab.PRESENT && phase is PairPhase.Waiting) {
                    phase = PairPhase.Failed(message, FriendsTab.PRESENT)
                }
            }

            override fun onPeerGone() {
                // 对方在输入配对码前断开：回到等待扫码，同一个二维码还能再用
                if (phase is PairPhase.EnterCode) {
                    phase = PairPhase.Waiting(invite)
                    codeInput = ""
                    codeError = null
                    sending = false
                }
            }
        })
        if (ok) phase = PairPhase.Waiting(invite)
    }

    // ---------------- 权限 ----------------

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val action = pendingAfterPermission
        pendingAfterPermission = null
        val allGranted = result.isNotEmpty() && result.values.all { it }
        if (allGranted) {
            action?.invoke()
        } else {
            hint = "需要允许相机 / 附近的设备（蓝牙）权限才能配对和扫码"
        }
    }

    val enableBtLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { _ ->
        val action = pendingAfterEnable
        pendingAfterEnable = null
        if (BlePermissions.ready(context) == null) {
            action?.invoke()
        } else {
            hint = "请打开蓝牙后重试"
        }
    }

    fun withPermissions(perms: Array<String>, action: () -> Unit) {
        if (perms.isEmpty() || BlePermissions.granted(context, perms)) {
            action()
            return
        }
        pendingAfterPermission = action
        try {
            permLauncher.launch(perms)
        } catch (_: Throwable) {
            pendingAfterPermission = null
            hint = "无法申请蓝牙权限，请到系统设置里允许"
        }
    }

    @SuppressLint("MissingPermission")
    fun withBluetooth(action: () -> Unit) {
        val msg = BlePermissions.ready(context)
        if (msg == null) {
            action()
            return
        }
        if (msg == "请先打开蓝牙") {
            pendingAfterEnable = action
            try {
                enableBtLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            } catch (_: Throwable) {
                pendingAfterEnable = null
                hint = "请手动打开蓝牙后重试"
            }
        } else {
            hint = msg
        }
    }

    fun openPresent() {
        hint = null
        if (configProblem.isNotEmpty()) {
            phase = PairPhase.Idle
            return
        }
        withPermissions(BlePermissions.forPresent()) {
            withBluetooth { startPresent() }
        }
    }

    /** 打开蓝牙（走系统确认框），底部已开则直接回调。 */
    @SuppressLint("MissingPermission")
    fun ensureBluetooth(action: () -> Unit) {
        val msg = BlePermissions.ready(context)
        if (msg == null) {
            action()
            return
        }
        if (msg == "请先打开蓝牙") {
            pendingAfterEnable = action
            try {
                enableBtLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            } catch (_: Throwable) {
                pendingAfterEnable = null
                hint = "请手动打开蓝牙后重试"
            }
        } else {
            hint = msg
        }
    }

    /**
     * 扫一扫页签：申请相机 + 蓝牙权限；若蓝牙没开就弹系统开启框。
     * 相机预览直接内嵌在页面里，不再跳转任何扫码界面。
     */
    fun prepareScan() {
        hint = null
        val perms = arrayOf(Manifest.permission.CAMERA) + BlePermissions.forScan()
        if (BlePermissions.granted(context, perms)) {
            scanPermTick++
            ensureBluetooth { scanPermTick++ }
            return
        }
        pendingAfterPermission = {
            scanPermTick++
            ensureBluetooth { scanPermTick++ }
        }
        try {
            permLauncher.launch(perms)
        } catch (_: Throwable) {
            pendingAfterPermission = null
            hint = "无法申请相机/蓝牙权限，请到系统设置里允许"
        }
    }

    // ---------------- 被扫方：核对配对码并允许 / 拒绝 ----------------

    fun submitCode() {
        val st = phase as? PairPhase.EnterCode ?: return
        if (sending) return
        val digits = codeInput.filter { it.isDigit() }
        if (digits.length != 6) {
            codeError = "请输入对方手机上的 6 位配对码"
            return
        }
        val expect = try {
            Pairing.verifyCode(st.key, st.invite.inviteId, st.invite.pubB64, st.peerPub)
        } catch (_: Throwable) {
            ""
        }
        if (digits != expect) {
            wrongAttempts++
            codeInput = ""
            if (wrongAttempts >= 3) {
                peripheral.dropPeer()
                phase = PairPhase.Failed("配对码连续输错 3 次，本次配对已取消", FriendsTab.PRESENT)
            } else {
                codeError = "配对码不对，请重新核对（还可以试 ${3 - wrongAttempts} 次）"
            }
            return
        }
        val me = Pairing.PeerInfo(
            Rendezvous.deviceId,
            Rendezvous.deviceName,
            Rendezvous.selfServiceTag(),
            Rendezvous.repo,
            Rendezvous.secret,
            ""
        ).toJson()
        val okBytes = try {
            Pairing.buildOk(st.invite.inviteId, st.key, st.aad, me)
        } catch (_: Throwable) {
            codeError = "配对资料加密失败，请重试"
            return
        }
        sending = true
        codeError = null
        peripheral.send(okBytes) { ok ->
            sending = false
            if (ok) {
                val err = Rendezvous.addPairedPeer(
                    st.peer.svc, st.peer.repo, st.peer.secret, st.peer.deviceId, st.peer.name
                )
                if (err == null) {
                    peripheral.stop()
                    phase = PairPhase.Success(st.peer.deviceId, st.peer.name)
                } else {
                    phase = PairPhase.Failed(err, FriendsTab.PRESENT)
                }
            } else if (phase is PairPhase.EnterCode) {
                codeError = "蓝牙发送失败，请重试或让对方重新扫码"
            }
        }
    }

    fun rejectIncoming() {
        phase = PairPhase.Idle
        codeInput = ""
        codeError = null
        wrongAttempts = 0
        sending = false
        openPresent()
    }

    // ---------------- 切换页签 ----------------

    fun selectTab(t: FriendsTab) {
        if (t == tab && phase !is PairPhase.Failed) return
        peripheral.stop()
        central.stop()
        tab = t
        phase = PairPhase.Idle
        hint = null
        codeInput = ""
        codeError = null
        wrongAttempts = 0
        sending = false
    }

    // 每次都按当前权限/蓝牙状态重新计算；scanPermTick 用于权限回调后触发重组
    val cameraGranted = scanPermTick >= 0 &&
        BlePermissions.granted(context, arrayOf(Manifest.permission.CAMERA))
    val btProblem = if (scanPermTick >= 0) BlePermissions.ready(context) else null

    // 切到“扫一扫”页签：申请权限并准备内嵌相机预览
    LaunchedEffect(tab) {
        if (tab == FriendsTab.SCAN && phase is PairPhase.Idle) {
            prepareScan()
        }
    }

    // 进入“我的码”且条件都就绪时自动出示二维码
    LaunchedEffect(tab, configProblem) {
        if (tab == FriendsTab.PRESENT && phase is PairPhase.Idle && configProblem.isEmpty() &&
            BlePermissions.granted(context, BlePermissions.forPresent()) &&
            BlePermissions.ready(context) == null
        ) {
            startPresent()
        }
    }

    // DEBUG 构建专用：联调时把交友码写进应用私有目录 files/pair_debug.txt 即可触发扫码流程；
    // 正式 release 包 debuggable=false，不会启用这个入口。
    LaunchedEffect(Unit) {
        val debuggable = (appContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (!debuggable) return@LaunchedEffect
        while (true) {
            val f = java.io.File(appContext.filesDir, "pair_debug.txt")
            if (f.exists()) {
                val text = runCatching { f.readText() }.getOrNull().orEmpty().trim()
                runCatching { f.delete() }
                if (text.isNotEmpty()) {
                    tab = FriendsTab.SCAN
                    onQrRaw(text)
                }
            }
            kotlinx.coroutines.delay(600L)
        }
    }

    // 二维码 2 分钟倒计时：每秒刷新界面，到期自动换新码
    val waitingInviteId = (phase as? PairPhase.Waiting)?.invite?.inviteId
    LaunchedEffect(waitingInviteId) {
        val inv = (phase as? PairPhase.Waiting)?.invite ?: return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(500L)
            nowMs = System.currentTimeMillis()
            if (nowMs >= inv.expiresAt) {
                if (phase is PairPhase.Waiting) {
                    if (tab == FriendsTab.PRESENT) startPresent()
                }
                break
            }
        }
    }

    Scaffold(
        modifier = Modifier.navigationBarsPadding(),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "添加好友",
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
            // 同步服务没配置好时：先提示去设置
            if (configProblem.isNotEmpty() && phase !is PairPhase.Success) {
                SectionCard {
                    Column(modifier = Modifier.padding(20.dp)) {
                        Text(
                            text = "先完成同步服务设置",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "配对前需要先配好自己的仓库和访问令牌：$configProblem",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Normal),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(14.dp))
                        Button(
                            onClick = onOpenSettings,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                        ) { Text("去设置") }
                    }
                }
                Spacer(Modifier.height(14.dp))
            }

            // 页签：我的码 / 扫一扫
            TabPills(tab = tab, onSelect = { selectTab(it) })
            Spacer(Modifier.height(14.dp))

            when (tab) {
                FriendsTab.PRESENT -> {
                    when (val p = phase) {
                        is PairPhase.Idle -> PresentIdleCard(onPresent = { openPresent() })
                        is PairPhase.Waiting -> {
                            val leftMs = (p.invite.expiresAt - nowMs).coerceAtLeast(0L)
                            QrWaitingCard(
                                invite = p.invite,
                                leftSec = (leftMs / 1000L).toInt(),
                                onRefresh = { openPresent() }
                            )
                        }

                        is PairPhase.EnterCode -> EnterCodeCard(
                            peerName = p.peer.name,
                            codeInput = codeInput,
                            onCodeChange = { codeInput = it },
                            codeError = codeError,
                            sending = sending,
                            onAllow = { submitCode() },
                            onReject = { rejectIncoming() }
                        )

                        is PairPhase.Success -> SuccessCard(
                            peerName = p.peerName,
                            onChat = { onOpenChat(p.peerId) },
                            onContinue = {
                                phase = PairPhase.Idle
                                openPresent()
                            }
                        )

                        is PairPhase.Failed -> FailedCard(
                            message = p.message,
                            retryLabel = "重新生成二维码",
                            onRetry = { openPresent() }
                        )

                        // 其他页签的状态不会在 PRESENT 页签里显示
                        else -> PresentIdleCard(onPresent = { openPresent() })
                    }
                }

                FriendsTab.SCAN -> {
                    when (val p = phase) {
                        is PairPhase.Idle -> ScanCameraCard(
                            cameraGranted = cameraGranted,
                            btProblem = btProblem,
                            onRequestPermission = { prepareScan() },
                            onFixBluetooth = { prepareScan() },
                            onQr = { raw -> onQrRaw(raw) }
                        )

                        is PairPhase.Connecting -> ScanConnectingCard(
                            scanned = p.scanned,
                            code = p.code,
                            detail = p.detail
                        )

                        is PairPhase.AwaitPermission -> AwaitPermissionCard(
                            scanned = p.scanned,
                            code = p.code,
                            onCancel = {
                                central.stop()
                                phase = PairPhase.Idle
                                prepareScan()
                            }
                        )

                        is PairPhase.Success -> SuccessCard(
                            peerName = p.peerName,
                            onChat = { onOpenChat(p.peerId) },
                            onContinue = {
                                phase = PairPhase.Idle
                                prepareScan()
                            }
                        )

                        is PairPhase.Failed -> FailedCard(
                            message = p.message,
                            retryLabel = "重新扫码",
                            onRetry = {
                                phase = PairPhase.Idle
                                prepareScan()
                            }
                        )

                        // 其他页签的状态不会在 SCAN 页签里显示
                        else -> ScanCameraCard(
                            cameraGranted = cameraGranted,
                            btProblem = btProblem,
                            onRequestPermission = { prepareScan() },
                            onFixBluetooth = { prepareScan() },
                            onQr = { raw -> onQrRaw(raw) }
                        )
                    }
                }
            }

            hint?.let { msg ->
                Spacer(Modifier.height(10.dp))
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Normal),
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp)
                )
            }

            Spacer(Modifier.height(22.dp))
            SectionTitle(text = "我的好友")
            Spacer(Modifier.height(8.dp))
            if (friends.isEmpty()) {
                SectionCard {
                    Text(
                        text = "还没有好友。让朋友也打开这个页面，一方出示二维码、一方扫一扫即可。",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Normal),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(20.dp)
                    )
                }
            } else {
                SectionCard {
                    friends.forEachIndexed { index, f ->
                        if (index > 0) ThinDivider(modifier = Modifier.padding(horizontal = 16.dp))
                        FriendRow(
                            friend = f,
                            onRepair = {
                                selectTab(FriendsTab.PRESENT)
                                openPresent()
                            },
                            onDelete = { deleteTarget = f }
                        )
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除好友「${target.name}」？") },
            text = { Text("只删这一位，其他好友不受影响。聊天记录会保留。") },
            confirmButton = {
                TextButton(onClick = {
                    val ok = Rendezvous.removePeer(target.deviceId)
                    deleteTarget = null
                    context.toast(if (ok) "已删除「${target.name}」" else "删除失败")
                    Rendezvous.syncNow()
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("取消") }
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        )
    }
}

// ======================= 页面组件 =======================

@Composable
private fun TabPills(tab: FriendsTab, onSelect: (FriendsTab) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        TabPill(
            text = "我的码",
            selected = tab == FriendsTab.PRESENT,
            modifier = Modifier.weight(1f),
            onClick = { onSelect(FriendsTab.PRESENT) }
        )
        TabPill(
            text = "扫一扫",
            selected = tab == FriendsTab.SCAN,
            modifier = Modifier.weight(1f),
            onClick = { onSelect(FriendsTab.SCAN) }
        )
    }
}

@Composable
private fun TabPill(text: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .heightIn(min = 46.dp)
            .clip(CircleShape)
            .background(
                if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.surface
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) MaterialTheme.colorScheme.onPrimary
            else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun PresentIdleCard(onPresent: () -> Unit) {
    SectionCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(76.dp)
                    .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.QrCodeScanner,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(36.dp)
                )
            }
            Spacer(Modifier.height(16.dp))
            Text(
                text = "让对方扫我的二维码",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "两台手机靠近一点。对方扫码后，把对方手机上的 6 位配对码输入到你的手机上，即可安全配对。",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Normal),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(18.dp))
            Button(
                onClick = onPresent,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            ) { Text("开启蓝牙并出示二维码") }
        }
    }
}

@Composable
private fun QrWaitingCard(invite: Pairing.Invite, leftSec: Int, onRefresh: () -> Unit) {
    val bitmap = remember(invite.qr) { makeQrBitmap(invite.qr) }
    SectionCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "让对方扫这个码",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "请对方打开 LinkChat → 添加好友 → 扫一扫",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Normal),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(16.dp))
            // 二维码必须白底黑块才能被扫出来，不跟随主题色
            Surface(shape = RoundedCornerShape(24.dp), color = Color.White) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = "我的交友二维码",
                        modifier = Modifier
                            .padding(14.dp)
                            .size(244.dp)
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .padding(14.dp)
                            .size(244.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "二维码生成失败，请点下方换一张",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.Black
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = "二维码 ${leftSec / 60}:${"%02d".format(leftSec % 60)} 后自动刷新",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    color = MaterialTheme.colorScheme.primary,
                    strokeWidth = 2.dp
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "正在等待对方扫码…",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Normal),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(onClick = onRefresh) { Text("换一张二维码") }
        }
    }
}

@Composable
private fun EnterCodeCard(
    peerName: String,
    codeInput: String,
    onCodeChange: (String) -> Unit,
    codeError: String?,
    sending: Boolean,
    onAllow: () -> Unit,
    onReject: () -> Unit
) {
    SectionCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            InitialAvatar(name = peerName, size = 72.dp)
            Spacer(Modifier.height(14.dp))
            Text(
                text = "「$peerName」请求配对",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "请输入对方手机屏幕上显示的 6 位配对码",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Normal),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(16.dp))
            OutlinedTextField(
                value = codeInput,
                onValueChange = { onCodeChange(it.filter { ch -> ch.isDigit() }.take(6)) },
                modifier = Modifier.fillMaxWidth(),
                enabled = !sending,
                singleLine = true,
                isError = codeError != null,
                placeholder = {
                    Text(
                        text = "6 位数字",
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = TextAlign.Center
                    )
                },
                textStyle = MaterialTheme.typography.headlineMedium.copy(
                    textAlign = TextAlign.Center,
                    letterSpacing = 6.sp,
                    color = MaterialTheme.colorScheme.onSurface
                ),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                shape = RoundedCornerShape(20.dp)
            )
            if (codeError != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = codeError,
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Normal),
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                TextButton(
                    onClick = onReject,
                    enabled = !sending,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                ) { Text("拒绝") }
                Button(
                    onClick = onAllow,
                    enabled = codeInput.length == 6 && !sending,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                ) { Text(if (sending) "正在完成…" else "允许配对") }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = "配对码只对本次二维码有效；对方手机上显示的数字必须与这里输入的一致。",
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Normal),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun ScanCameraCard(
    cameraGranted: Boolean,
    btProblem: String?,
    onRequestPermission: () -> Unit,
    onFixBluetooth: () -> Unit,
    onQr: (String) -> Unit
) {
    SectionCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "扫对方的二维码",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "让对方打开「添加好友 → 我的码」，把二维码放进画面即可；识别后自动通过蓝牙连接。",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Normal),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(14.dp))
            if (cameraGranted) {
                // 相机预览直接内嵌在本页，不跳转任何扫码界面
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = Color.Black,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    InlineQrScanner(
                        onResult = onQr,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(300.dp)
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "只识别二维码，画面不会保存或上传",
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Normal),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                if (btProblem != null) {
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = btProblem,
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Normal),
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = onFixBluetooth) { Text("去处理") }
                        }
                    }
                }
            } else {
                Spacer(Modifier.height(6.dp))
                Box(
                    modifier = Modifier
                        .size(76.dp)
                        .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.QrCodeScanner,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(36.dp)
                    )
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    text = "需要相机权限才能扫码",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "相机画面只在本页内用于识别二维码，不会保存或上传。",
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Normal),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = onRequestPermission,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) { Text("允许使用相机并开始扫码") }
            }
        }
    }
}

/** 内嵌在本页的相机扫码视图（ZXing BarcodeView），识别到第一个二维码后暂停相机并回调。 */
@Composable
private fun InlineQrScanner(onResult: (String) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val currentOnResult by rememberUpdatedState(onResult)
    val armed = remember { AtomicBoolean(true) }
    val view = remember {
        BarcodeView(context).apply {
            setDecoderFactory(DefaultDecoderFactory(listOf(BarcodeFormat.QR_CODE)))
            keepScreenOn = true
        }
    }
    DisposableEffect(view) {
        view.decodeContinuous(object : BarcodeCallback {
            override fun barcodeResult(result: BarcodeResult?) {
                val text = result?.text?.trim().orEmpty()
                if (text.isEmpty()) return
                if (armed.compareAndSet(true, false)) {
                    try {
                        view.pause()
                    } catch (_: Throwable) {
                    }
                    view.post { currentOnResult(text) }
                }
            }

            override fun possibleResultPoints(resultPoints: List<ResultPoint>?) {}
        })
        try {
            view.resume()
        } catch (_: Throwable) {
        }
        onDispose {
            try {
                view.pause()
            } catch (_: Throwable) {
            }
            try {
                view.stopDecoding()
            } catch (_: Throwable) {
            }
        }
    }
    AndroidView(factory = { view }, modifier = modifier)
}

@Composable
private fun ScanConnectingCard(scanned: Pairing.Scanned, code: String, detail: String) {
    SectionCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            InitialAvatar(name = scanned.name, size = 64.dp)
            Spacer(Modifier.height(12.dp))
            Text(
                text = "正在连接「${scanned.name}」",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(14.dp))
            PairCode(
                code = code,
                caption = "把下面这个配对码告诉对方 / 让对方输入"
            )
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    color = MaterialTheme.colorScheme.primary,
                    strokeWidth = 2.dp
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Normal),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
private fun AwaitPermissionCard(scanned: Pairing.Scanned, code: String, onCancel: () -> Unit) {
    SectionCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            InitialAvatar(name = scanned.name, size = 64.dp)
            Spacer(Modifier.height(12.dp))
            Text(
                text = "已连接「${scanned.name}」",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(14.dp))
            PairCode(
                code = code,
                caption = "请把下面这个配对码输入到对方手机上"
            )
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    color = MaterialTheme.colorScheme.primary,
                    strokeWidth = 2.dp
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "等待对方输入配对码并允许…",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Normal),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
            TextButton(onClick = onCancel) { Text("取消") }
        }
    }
}

/** 大号配对码胶囊，例如 472 913。 */
@Composable
private fun PairCode(code: String, caption: String) {
    Text(
        text = caption,
        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Normal),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center
    )
    Spacer(Modifier.height(8.dp))
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
    ) {
        Text(
            text = formatCode(code),
            style = MaterialTheme.typography.headlineMedium,
            letterSpacing = 5.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 22.dp, vertical = 10.dp)
        )
    }
}

@Composable
private fun SuccessCard(peerName: String, onChat: () -> Unit, onContinue: () -> Unit) {
    SectionCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(100.dp)
                    .background(MaterialTheme.colorScheme.surface, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                InitialAvatar(name = peerName, size = 88.dp)
            }
            Spacer(Modifier.height(16.dp))
            Text(
                text = "配对成功",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "已和「$peerName」成为好友，现在可以开始聊天了。",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Normal),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(18.dp))
            Button(
                onClick = onChat,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            ) { Text("开始聊天") }
            TextButton(onClick = onContinue) { Text("继续添加") }
        }
    }
}

@Composable
private fun FailedCard(message: String, retryLabel: String, onRetry: () -> Unit) {
    SectionCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = Icons.Filled.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(44.dp)
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = "配对没有完成",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Normal),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(18.dp))
            Button(
                onClick = onRetry,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            ) { Text(retryLabel) }
        }
    }
}

@Composable
private fun FriendRow(friend: FriendItem, onRepair: () -> Unit, onDelete: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        InitialAvatar(name = friend.name, size = 40.dp, avatarB64 = friend.avatar)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = friend.name,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = friend.repo,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Normal),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = friend.status,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Normal),
                color = if (friend.bad) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        TextButton(onClick = onRepair) { Text("重新配对") }
        IconButton(onClick = onDelete, modifier = Modifier.size(44.dp)) {
            Icon(
                imageVector = Icons.Filled.Delete,
                contentDescription = "删除好友 ${friend.name}",
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

// ======================= 工具 =======================

private fun formatCode(code: String): String =
    if (code.length == 6) "${code.substring(0, 3)} ${code.substring(3)}" else code

/** 把邀请文本编码成二维码位图；失败返回 null。 */
private fun makeQrBitmap(text: String, size: Int = 720): Bitmap? = try {
    val hints = mapOf(
        EncodeHintType.MARGIN to 1,
        EncodeHintType.CHARACTER_SET to "UTF-8",
        EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M
    )
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
    val pixels = IntArray(size * size)
    for (y in 0 until size) {
        val offset = y * size
        for (x in 0 until size) {
            pixels[offset + x] = if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
        }
    }
    Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply {
        setPixels(pixels, 0, size, 0, 0, size, size)
    }
} catch (_: Throwable) {
    null
}
