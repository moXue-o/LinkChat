package com.example.roamkeep

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.ArrayAdapter
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.example.roamkeep.databinding.ActivitySettingsBinding
import com.google.android.material.snackbar.Snackbar
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

/** 设置页：同步账号、好友、后台运行，以及收起来的「问题排查」。 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var b: ActivitySettingsBinding
    private val handler = Handler(Looper.getMainLooper())
    private var tick = 0
    private var peerKey = ""

    private val refresh = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 1000)
        }
    }

    private val scanLauncher = registerForActivityResult(ScanContract()) { result ->
        val contents = result.contents
        if (contents.isNullOrBlank()) {
            toast("已取消")
        } else {
            handleScanned(contents)
        }
    }

    private fun handleScanned(raw: String) {
        val msg = Rendezvous.addPeerFromQr(raw.trim())
        Core.log(msg)
        toast(msg)
        Rendezvous.syncNow()
        render()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(b.root)
        Core.init(this)
        Rendezvous.init(this)

        val items = listOf("Gitee", "GitHub", "自建 Gitea")
        b.spService.adapter =
            ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, items)
        b.spService.setSelection(
            when (Rendezvous.service) {
                Rendezvous.SERVICE_GITHUB -> 1
                Rendezvous.SERVICE_CUSTOM -> 2
                else -> 0
            }
        )

        b.etName.setText(Rendezvous.deviceName)
        b.etRepo.setText(Rendezvous.repo)
        b.etToken.setText(Rendezvous.token)
        b.etApi.setText(Rendezvous.apiBase)
        b.etPeer.setText(Core.savedPeers().joinToString("\n"))
        b.cbNotify.isChecked = Core.showNotification
        b.cbGuard.isChecked = Core.guardEnabled
        b.cbHideTask.isChecked = Core.hideFromRecents

        b.btnBack.setOnClickListener { finish() }

        b.btnSaveRdv.setOnClickListener { saveAll() }
        b.btnMyQr.setOnClickListener { showMyQr() }
        b.btnScan.setOnClickListener { startScan() }
        b.btnClearPair.setOnClickListener { confirmClearPeers() }

        b.btnApply.setOnClickListener { applyKeepAlive() }
        b.btnShizukuAuth.setOnClickListener {
            ShizukuManager.requestPermission()
            handler.postDelayed({ ShizukuManager.refresh(); render() }, 1500)
        }
        b.btnBatteryOpt.setOnClickListener { requestBatteryWhitelist() }

        b.tvDiagTitle.setOnClickListener {
            val show = b.llDiag.visibility != View.VISIBLE
            b.llDiag.visibility = if (show) View.VISIBLE else View.GONE
            b.tvDiagTitle.text = if (show) "问题排查  ▴" else "问题排查  ▾"
            render()
        }

        b.btnPaste.setOnClickListener { pastePeer() }
        b.btnLink.setOnClickListener { manualLink() }
        b.btnClearLog.setOnClickListener {
            Core.clearLog()
            b.tvLog.text = ""
            toast("日志已清空")
        }

        ShizukuManager.refresh()
        handler.post(refresh)
    }

    override fun onDestroy() {
        handler.removeCallbacks(refresh)
        super.onDestroy()
    }

    // ---------------- 保存 ----------------

    private fun saveAll() {
        Rendezvous.saveDeviceName(b.etName.text.toString())
        val svc = when (b.spService.selectedItemPosition) {
            1 -> Rendezvous.SERVICE_GITHUB
            2 -> Rendezvous.SERVICE_CUSTOM
            else -> Rendezvous.SERVICE_GITEE
        }
        Rendezvous.save(
            svc,
            b.etRepo.text.toString(),
            b.etToken.text.toString(),
            b.etApi.text.toString()
        )
        val problem = Rendezvous.configProblem()
        if (problem != null) {
            toast(problem)
        } else {
            Rendezvous.syncNow()
            toast("已保存，正在同步…")
        }
        render()
    }

    private fun applyKeepAlive() {
        Core.saveShowNotification(b.cbNotify.isChecked)
        Core.saveGuardEnabled(b.cbGuard.isChecked)
        Core.saveHideFromRecents(b.cbHideTask.isChecked)
        BackgroundVisibility.apply(this, Core.hideFromRecents)

        ShizukuManager.refresh()
        val useShizuku = ShizukuManager.available && ShizukuManager.granted
        Core.saveMode(if (useShizuku) Core.MODE_SHIZUKU else Core.MODE_BASIC)

        if (useShizuku) {
            val ok = ShizukuManager.applyKeepAlive(packageName)
            Core.log("Shizuku 强化保活成功 $ok/3 条")
            if (Core.guardEnabled) ShizukuManager.startShellGuard(packageName)
            else ShizukuManager.stopShellGuard()
        } else {
            ShizukuManager.stopShellGuard()
        }

        RoamService.start(this)
        Snackbar.make(b.root, "已应用", Snackbar.LENGTH_SHORT).show()
        render()
    }

    private fun requestBatteryWhitelist() {
        val direct = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:$packageName")
        )
        try {
            startActivity(direct)
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (_: Exception) {
                toast("当前系统没有提供该设置页")
            }
        }
    }

    // ---------------- 二维码 ----------------

    private fun showMyQr() {
        val payload = Rendezvous.qrPayload()
        if (payload == null) {
            toast("先填好同步账号：${Rendezvous.configProblem() ?: "设置不完整"}")
            return
        }
        QrCode.showDialog(
            this,
            payload,
            "让对方扫这个码",
            "对方扫完后，还请你再扫一次对方的码，两边都扫过才能聊天。"
        )
    }

    private fun startScan() {
        // 有 Google Play 服务就用系统扫码，没有或失败再退回内置界面
        if (QrScanner.playServicesReady(this)) {
            QrScanner.scan(
                this,
                onResult = { handleScanned(it) },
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

    private fun confirmClearPeers() {
        if (!Rendezvous.hasPeers()) {
            toast("当前没有好友")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("清除所有好友？")
            .setMessage("清除后需要重新互相扫码才能聊天。")
            .setPositiveButton("清除") { _, _ ->
                Rendezvous.clearPeers()
                Core.log("已清除所有好友")
                render()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ---------------- 排查 ----------------

    private fun pastePeer() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        if (text.isBlank()) {
            toast("剪贴板是空的")
            return
        }
        b.etPeer.setText(text.trim())
    }

    private fun manualLink() {
        val engine = Core.engine
        if (engine == null) {
            toast("服务还没就绪，请稍候")
            return
        }
        val hosts = b.etPeer.text.toString()
            .split(Regex("[\\s,;]+"))
            .map { it.trim().removeSurrounding("[", "]").trim() }
            .filter { it.isNotEmpty() }
        if (hosts.isEmpty()) {
            toast("先填对方地址")
            return
        }
        engine.setPeers(hosts)
        Core.savePeers(hosts)
        Core.tcpChat?.retryNow()
        toast("已开始连接")
    }

    // ---------------- 好友列表 ----------------

    private fun renderPeers() {
        val list = Rendezvous.peersSnapshot()
        b.tvPeerEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        val key = list.joinToString(";") { it.deviceId + it.name + it.lastError }
        if (key == peerKey) return
        peerKey = key
        b.llPeers.removeAllViews()
        for (p in list) {
            val row = layoutInflater.inflate(R.layout.item_peer_setting, b.llPeers, false)
            val title = row.findViewById<TextView>(R.id.tvPeerName)
            title.text = if (p.deviceId == Core.activePeerId) "${p.name}（当前聊天）" else p.name
            row.findViewById<TextView>(R.id.tvPeerState).text = peerStateText(p)
            row.findViewById<View>(R.id.btnPeerDelete).setOnClickListener {
                confirmDeletePeer(p)
            }
            b.llPeers.addView(row)
        }
    }

    private fun peerStateText(p: Peer): String {
        if (p.deviceId == Core.activePeerId && (Core.tcpOk || Core.stateOk)) return "已连接"
        if (p.lastError.isNotEmpty()) return p.lastError
        if (p.lastSeen == 0L) return "还没读到对方的地址"
        val sec = (System.currentTimeMillis() - p.lastSeen) / 1000
        val where = if (p.lastAddrs.isEmpty()) "" else " · ${p.lastAddrs.first()}"
        return "${sec} 秒前更新$where"
    }

    private fun confirmDeletePeer(p: Peer) {
        AlertDialog.Builder(this)
            .setTitle("删除好友「${p.name}」？")
            .setMessage("只删这一位，其他好友不受影响。聊天记录会保留，重新扫码就能再连上。")
            .setPositiveButton("删除") { _, _ ->
                val ok = Rendezvous.removePeer(p.deviceId)
                peerKey = ""
                toast(if (ok) "已删除「${p.name}」" else "删除失败")
                Rendezvous.syncNow()
                render()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ---------------- 渲染 ----------------

    private fun render() {
        tick++
        b.tvRdvState.text = Rendezvous.statusText()
        renderPeers()

        b.tvShizuku.text = when {
            !ShizukuManager.available -> "Shizuku：未安装或未启动。装好后可以让后台更不容易被系统清理。"
            ShizukuManager.granted -> "Shizuku：已授权，后台更稳。"
            else -> "Shizuku：已连接，等待授权。"
        }

        if (b.llDiag.visibility == View.VISIBLE) {
            val now = System.currentTimeMillis()
            b.tvDiagInfo.text = buildString {
                append("TCP：").append(Core.tcpState).append('\n')
                append("UDP：").append(Core.stateText).append('\n')
                append("对端：").append(Core.peerText).append('\n')
                append("心跳 ").append(Core.heartbeat)
                append("　换网 ").append(Core.localChanges)
                append("　恢复 ").append(Core.recoverOk).append('\n')
                append("服务已运行 ").append(Core.uptimeText(now)).append('\n')
                append("最后收到对方：")
                append(
                    if (Core.lastHeardAt == 0L) "从未"
                    else ((now - Core.lastHeardAt) / 1000).toString() + " 秒前"
                )
            }
            b.tvLocal.text = Core.localText
            val logText = Core.logSnapshot()
            if (b.tvLog.text.toString() != logText) {
                val sv = b.svLog
                // 只有本来就在底部时才自动滚动，用户在往上翻看历史时不打断
                val atBottom = sv.scrollY + sv.height >= (sv.getChildAt(0)?.height ?: 0) - 8
                b.tvLog.text = logText
                if (atBottom) {
                    sv.post { sv.fullScroll(android.view.View.FOCUS_DOWN) }
                }
            }
        }

        if (tick % 5 == 0) ShizukuManager.refresh()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}