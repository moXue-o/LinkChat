package com.example.roamkeep

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.roamkeep.databinding.ActivityMainBinding
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 主界面：聊天 + 左侧好友抽屉。
 * 所有设置、诊断信息都收进了 SettingsActivity，保持这里干净。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private val handler = Handler(Looper.getMainLooper())
    private val adapter = ChatAdapter()
    private var chatVersion = -1
    private var lastCount = 0
    private var drawerKey = ""
    private var attachOpen = false
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())

    /** 抽屉未打开时，从左边缘往右一划就打开（比系统默认的 20dp 宽一些，好划）。 */
    private var swipeArmed = false
    private var downX = 0f
    private var downY = 0f

    private val refresh = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 700)
        }
    }

    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val scanLauncher = registerForActivityResult(ScanContract()) { result ->
        val contents = result.contents
        if (contents.isNullOrBlank()) toast("已取消") else handleQrPayload(contents)
    }

    private val imagePicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) FileTransfer.sendAsync(this, uri)
    }

    private val filePicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) FileTransfer.sendAsync(this, uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        Core.init(this)
        Rendezvous.init(this)
        BackgroundVisibility.apply(this, Core.hideFromRecents)

        b.rvChat.layoutManager = LinearLayoutManager(this)
        b.rvChat.adapter = adapter
        b.rvChat.itemAnimator = null
        adapter.onOpen = { openMedia(it) }

        b.btnSettings.setOnClickListener { openSettings() }
        b.btnScanTop.setOnClickListener { startScan() }
        b.btnSend.setOnClickListener { sendMessage() }
        b.btnAttach.setOnClickListener { toggleAttach() }
        b.cardPickImage.setOnClickListener { pickImage() }
        b.cardPickFile.setOnClickListener { pickFile() }
        b.etMsg.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) closeAttach()
        }
        // 点头像或名字打开好友列表；也可以从屏幕左边缘往右划
        b.tvAvatar.setOnClickListener { openDrawer() }
        b.tvTitle.setOnClickListener { openDrawer() }
        b.btnDrawerQr.setOnClickListener {
            closeDrawer()
            showMyQr()
        }
        b.btnDrawerSettings.setOnClickListener {
            closeDrawer()
            openSettings()
        }
        b.btnBanner.setOnClickListener {
            if (Rendezvous.configProblem() != null) openSettings() else startScan()
        }
        b.btnEmptyAction.setOnClickListener {
            if (Rendezvous.configProblem() != null) openSettings() else startScan()
        }

        RoamService.start(this)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        handler.post(refresh)
    }

    override fun onResume() {
        super.onResume()
        Core.appForeground = true
        Notifier.clearAll(this)
        chatVersion = -1
        render()
    }

    override fun onPause() {
        super.onPause()
        Core.appForeground = false
    }

    override fun onDestroy() {
        handler.removeCallbacks(refresh)
        super.onDestroy()
    }

    override fun onBackPressed() {
        if (attachOpen) {
            closeAttach()
            return
        }
        if (b.drawer.isDrawerOpen(b.drawerPanel)) {
            closeDrawer()
            return
        }
        super.onBackPressed()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                swipeArmed = !b.drawer.isDrawerOpen(b.drawerPanel) && ev.x < dp(56)
                downX = ev.x
                downY = ev.y
            }
            MotionEvent.ACTION_MOVE -> if (swipeArmed) {
                val dx = ev.x - downX
                val dy = Math.abs(ev.y - downY)
                if (dx > dp(44) && dx > dy * 1.5f) {
                    swipeArmed = false
                    b.drawer.openDrawer(b.drawerPanel)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> swipeArmed = false
        }
        return super.dispatchTouchEvent(ev)
    }

    // ---------------- 抽屉 ----------------

    private fun openDrawer() = b.drawer.openDrawer(b.drawerPanel)

    private fun closeDrawer() = b.drawer.closeDrawer(b.drawerPanel)

    private fun renderDrawer(peers: List<Peer>) {
        val active = Core.activePeerId
        val key = buildString {
            append(active).append('|')
            append(Chat.version).append('|')
            for (p in peers) append(p.deviceId).append(p.name).append(p.lastError).append(';')
            append(Core.tcpOk).append(Core.stateOk)
        }
        b.tvDrawerName.text = Rendezvous.deviceName.ifEmpty { "我的设备" }
        b.tvDrawerAvatar.text = Rendezvous.deviceName.ifEmpty { "我" }.take(1)
        b.tvDrawerState.text = when {
            Rendezvous.configProblem() != null -> "同步账号还没设置"
            peers.isEmpty() -> "还没有好友"
            else -> "${peers.size} 位好友"
        }
        if (key == drawerKey) return
        drawerKey = key

        b.llPeers.removeAllViews()
        b.tvDrawerEmpty.visibility = if (peers.isEmpty()) View.VISIBLE else View.GONE
        for (p in peers) {
            val row = layoutInflater.inflate(R.layout.item_peer_drawer, b.llPeers, false)
            val isActive = p.deviceId == active
            val last = Chat.lastOf(p.deviceId)
            row.findViewById<TextView>(R.id.tvPeerAvatar).text =
                p.name.take(1).ifEmpty { "友" }
            row.findViewById<TextView>(R.id.tvPeerName).text = p.name
            val preview = row.findViewById<TextView>(R.id.tvPeerPreview)
            preview.text = when {
                last == null -> "还没有消息"
                else -> if (last.mine) "我：${last.text}" else last.text
            }
            row.findViewById<TextView>(R.id.tvPeerTime).text =
                last?.let { timeFmt.format(Date(it.at)) } ?: ""
            val dot = row.findViewById<View>(R.id.vPeerActive)
            dot.visibility = if (isActive) View.VISIBLE else View.GONE
            dot.backgroundTintList = ColorStateList.valueOf(0xFF4F6BFF.toInt())
            row.setBackgroundResource(
                if (isActive) R.drawable.bg_drawer_item_on else R.drawable.bg_drawer_item
            )
            row.findViewById<TextView>(R.id.tvPeerName).setTextColor(
                if (isActive) 0xFF1B2A63.toInt() else 0xFF111827.toInt()
            )
            row.setOnClickListener { switchTo(p.deviceId) }
            b.llPeers.addView(row)
        }
    }

    private fun switchTo(deviceId: String) {
        if (deviceId != Core.activePeerId) {
            Rendezvous.activate(deviceId)
            chatVersion = -1
            lastCount = 0
        }
        closeDrawer()
        render()
    }

    // ---------------- 交互 ----------------

    private fun openSettings() {
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    /** 抽屉里「出示我的二维码」：让对方扫这一张。 */
    private fun showMyQr() {
        val payload = Rendezvous.qrPayload()
        if (payload == null) {
            toast("先填好同步账号：${Rendezvous.configProblem() ?: "设置不完整"}")
            openSettings()
            return
        }
        QrCode.showDialog(
            this,
            payload,
            "让对方扫这个码",
            "对方扫完后，还请你再扫一次对方的码，两边都扫过才能聊天。"
        )
    }

    private fun sendMessage() {
        val text = b.etMsg.text.toString().trim()
        if (text.isEmpty()) return
        closeAttach()
        val err = Chat.send(text)
        if (err == null) {
            b.etMsg.setText("")
            b.etMsg.clearFocus()
        } else {
            toast(err)
        }
        render()
    }

    // ---------------- 附件面板（点「＋」从输入框下面升起） ----------------

    private fun toggleAttach() {
        if (attachOpen) closeAttach() else openAttach()
    }

    private fun openAttach() {
        if (attachOpen) return
        attachOpen = true
        b.etMsg.clearFocus()
        val imm = getSystemService(android.view.inputmethod.InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(b.etMsg.windowToken, 0)

        val h = b.llAttachPanel.layoutParams.height
        b.llAttachPanel.visibility = View.VISIBLE
        b.llAttachPanel.translationY = h.toFloat()
        b.llAttachPanel.animate().translationY(0f).setDuration(180).start()
        b.btnAttach.animate().rotation(45f).setDuration(180).start()

        b.llAttachPanel.post {
            if (adapter.itemCount > 0) b.rvChat.scrollToPosition(adapter.itemCount - 1)
        }
    }

    private fun closeAttach() {
        if (!attachOpen) return
        attachOpen = false
        val h = b.llAttachPanel.layoutParams.height
        b.llAttachPanel.animate().translationY(h.toFloat()).setDuration(150)
            .withEndAction { b.llAttachPanel.visibility = View.GONE }
            .start()
        b.btnAttach.animate().rotation(0f).setDuration(150).start()
    }

    private fun pickImage() {
        closeAttach()
        if (!ensureCanSendFiles()) return
        imagePicker.launch("image/*")
    }

    private fun pickFile() {
        closeAttach()
        if (!ensureCanSendFiles()) return
        filePicker.launch("*/*")
    }

    private fun ensureCanSendFiles(): Boolean {
        if (Core.activePeerId.isEmpty()) {
            toast("先添加好友，再发图片或文件")
            return false
        }
        val tcp = Core.tcpChat?.connected == true
        val udp = Core.engine?.hasPeer() == true
        if (!tcp && !udp) {
            toast("还没连上对方，等连接建立后再发")
            Core.tcpChat?.retryNow()
            return false
        }
        return true
    }

    /** 点开图片/文件：交给系统里对应的应用。 */
    private fun openMedia(m: ChatMsg) {
        if (m.state.isNotEmpty()) {
            toast("还在传输中：${m.state}")
            return
        }
        if (m.path.isEmpty()) {
            toast("这个文件没有存在本机")
            return
        }
        val f = File(m.path)
        if (!f.exists()) {
            toast("文件已经被清理掉了")
            return
        }
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.files", f)
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, FileTransfer.mimeOf(m.name.ifEmpty { f.name }))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(intent)
        } catch (e: Exception) {
            Core.log("打开文件失败：${e.message}")
            toast("手机上没有能打开它的应用")
        }
    }

    private fun startScan() {
        // 有 Google Play 服务就用系统扫码，识别更稳；没有或失败就用自己的界面
        if (QrScanner.playServicesReady(this)) {
            QrScanner.scan(
                this,
                onResult = { handleQrPayload(it) },
                onUnavailable = { startZxingScan() }
            )
            return
        }
        startZxingScan()
    }

    private fun startZxingScan() {
        val options = ScanOptions().apply {
            setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            setBeepEnabled(false)
            setOrientationLocked(true)
            setCaptureActivity(PortraitCaptureActivity::class.java)
        }
        scanLauncher.launch(options)
    }

    private fun handleQrPayload(raw: String) {
        val text = raw.trim()
        if (text.startsWith("RK2|")) {
            val msg = Rendezvous.addPeerFromQr(text)
            Core.log(msg)
            toast(msg)
            Rendezvous.syncNow()
            chatVersion = -1
            render()
            return
        }
        // 兼容旧版的直连码
        val parts = text.split("|")
        val rawHosts = if (parts.size >= 3 && text.startsWith("P2P|")) parts.drop(2)
        else text.split(Regex("[\\s,;]+"))
        val hosts = rawHosts.map { it.trim().removeSurrounding("[", "]") }.filter { it.isNotEmpty() }
        if (hosts.isEmpty()) {
            toast("这个码不是好友码")
            return
        }
        Core.engine?.setPeers(hosts)
        Core.savePeers(hosts)
        Core.tcpChat?.retryNow()
        toast("已开始连接")
    }

    // ---------------- 渲染 ----------------

    private fun render() {
        val problem = Rendezvous.configProblem()
        val peers = Rendezvous.peersSnapshot()
        val active = peers.firstOrNull { it.deviceId == Core.activePeerId } ?: peers.firstOrNull()
        renderDrawer(peers)

        val who = active?.name
        b.tvTitle.text = who ?: "LinkChat"
        b.tvAvatar.text = (who ?: "近").take(1)

        val status: String
        val color: Int
        when {
            problem != null -> {
                status = "还没设置同步账号"
                color = 0xFFF59E0B.toInt()
            }
            active == null -> {
                status = "还没有好友"
                color = 0xFF9CA3AF.toInt()
            }
            Core.tcpOk || Core.stateOk -> {
                status = "已连接 · 消息已加密"
                color = 0xFF16A34A.toInt()
            }
            else -> {
                status = "正在连接…"
                color = 0xFFF59E0B.toInt()
            }
        }
        b.tvStatus.text = status
        b.vDot.backgroundTintList = ColorStateList.valueOf(color)

        val msgs = Chat.snapshot()
        val empty = msgs.isEmpty()
        b.llEmpty.visibility = if (empty) View.VISIBLE else View.GONE

        if (empty) {
            when {
                problem != null -> {
                    b.tvEmptyTitle.text = "先完成两步设置"
                    b.tvEmptySub.text = "填好你的同步账号，再和朋友互相扫一次二维码，就能开始聊天。"
                    b.btnEmptyAction.text = "开始设置"
                    b.btnEmptyAction.visibility = View.VISIBLE
                }
                active == null -> {
                    b.tvEmptyTitle.text = "还没有好友"
                    b.tvEmptySub.text = "和朋友互相扫一次二维码，以后换网也能自动找到对方。"
                    b.btnEmptyAction.text = "扫一扫添加好友"
                    b.btnEmptyAction.visibility = View.VISIBLE
                }
                else -> {
                    b.tvEmptyTitle.text = "还没有消息"
                    b.tvEmptySub.text = "发一句试试。消息会自动加密，中途没有第三方能看到。"
                    b.btnEmptyAction.visibility = View.GONE
                }
            }
        }

        val showBanner = !empty && (problem != null || active == null)
        b.llBanner.visibility = if (showBanner) View.VISIBLE else View.GONE
        if (showBanner) {
            b.tvBanner.text = if (problem != null) "同步账号还没设置好" else "还没有好友"
            b.btnBanner.text = if (problem != null) "去设置" else "扫码"
        }

        if (Chat.version != chatVersion) {
            chatVersion = Chat.version
            adapter.submit(msgs)
            if (msgs.size != lastCount) {
                lastCount = msgs.size
                if (msgs.isNotEmpty()) b.rvChat.scrollToPosition(msgs.size - 1)
            }
        }
    }

    private fun dp(v: Int): Float = v * resources.displayMetrics.density

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}