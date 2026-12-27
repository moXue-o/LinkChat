package com.example.roamkeep

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import java.util.UUID

/**
 * 蓝牙配对的权限与就绪检查。
 * Android 12+ 用「附近的设备」权限；Android 11 及以下扫 BLE 需要定位权限。
 */
object BlePermissions {
    fun forPresent(): Array<String> = if (Build.VERSION.SDK_INT >= 31) {
        arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE)
    } else emptyArray()

    fun forScan(): Array<String> = if (Build.VERSION.SDK_INT >= 31) {
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    fun granted(ctx: Context, perms: Array<String>): Boolean =
        perms.all { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }

    /** 蓝牙是否可用；不可用时给出给用户看的原因。 */
    fun ready(ctx: Context): String? {
        val manager = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = try {
            manager?.adapter
        } catch (_: SecurityException) {
            null
        } ?: return "这台手机没有蓝牙"
        return try {
            if (!adapter.isEnabled) "请先打开蓝牙" else null
        } catch (_: SecurityException) {
            "需要允许使用附近设备（蓝牙）权限"
        }
    }
}

/** BLE 分片协议：[seqLo][seqHi][flags][payload...]，flags 最低位 = 最后一片。 */
internal object BleChunks {
    fun split(data: ByteArray, maxPayload: Int): List<ByteArray> {
        val size = maxOf(8, maxPayload)
        val out = ArrayList<ByteArray>()
        var off = 0
        var seq = 0
        do {
            val n = minOf(size, data.size - off)
            val last = off + n >= data.size
            val chunk = ByteArray(3 + n)
            chunk[0] = (seq and 0xFF).toByte()
            chunk[1] = ((seq shr 8) and 0xFF).toByte()
            chunk[2] = if (last) 1 else 0
            System.arraycopy(data, off, chunk, 3, n)
            out.add(chunk)
            off += n
            seq++
        } while (off < data.size)
        return out
    }
}

/** 分片重组（按到达顺序；同一时间只服务一个对端）。 */
internal class ChunkAssembler {
    private val buf = java.io.ByteArrayOutputStream()
    private var nextSeq = 0

    fun reset() {
        buf.reset()
        nextSeq = 0
    }

    fun feed(chunk: ByteArray): ByteArray? {
        if (chunk.size < 3) return null
        val seq = (chunk[0].toInt() and 0xFF) or ((chunk[1].toInt() and 0xFF) shl 8)
        val flags = chunk[2].toInt() and 0xFF
        if (seq != nextSeq) {
            // 重复片或乱序：丢弃；若回到 0 则从新消息开始
            if (seq == 0) {
                reset()
            } else {
                return null
            }
        }
        buf.write(chunk, 3, chunk.size - 3)
        nextSeq = seq + 1
        if (buf.size() > 8192) {
            reset()
            return null
        }
        if ((flags and 1) != 0) {
            val out = buf.toByteArray()
            reset()
            return out
        }
        return null
    }
}

/**
 * 被扫方（展示二维码的一方）：BLE 广播 + GATT 服务。
 * 只接受一个对端的连接，收完一条完整消息回调 onMessage，回复用 send()。
 */
class BlePeripheral(private val context: Context) {

    interface Listener {
        fun onReady()
        fun onMessage(data: ByteArray)
        fun onError(message: String)
        fun onPeerGone()
    }

    companion object {
        private const val MANUF_COMPANY = 0xFFFF
        private val ADV_MAGIC = byteArrayOf(0x4C, 0x43, 0x03) // "LC" + v3
        val SERVICE_UUID: UUID = UUID.fromString("6c9f0001-4b1a-4f0e-9a57-6c6861743031")
        val RX_UUID: UUID = UUID.fromString("6c9f0002-4b1a-4f0e-9a57-6c6861743031")
        val TX_UUID: UUID = UUID.fromString("6c9f0003-4b1a-4f0e-9a57-6c6861743031")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }

    private val main = Handler(Looper.getMainLooper())
    private var server: BluetoothGattServer? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var txChar: BluetoothGattCharacteristic? = null
    private var device: BluetoothDevice? = null
    private var mtu = 23
    private val assembler = ChunkAssembler()
    private var listener: Listener? = null
    private var advertiseStarted = false
    private var advertiseRequested = false
    private var currentInviteId = ""
    private var pendingChunks: List<ByteArray> = emptyList()
    private var pendingIndex = 0
    private var sendCallback: ((Boolean) -> Unit)? = null
    private var sendTimeout: Runnable? = null

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            main.post {
                if (advertiseStarted) return@post
                advertiseStarted = true
                listener?.onReady()
            }
        }

        override fun onStartFailure(errorCode: Int) {
            main.post {
                if (errorCode == AdvertiseCallback.ADVERTISE_FAILED_ALREADY_STARTED) {
                    advertiseStarted = true
                    listener?.onReady()
                } else {
                    advertiseRequested = false
                    listener?.onError("蓝牙广播失败（错误码 $errorCode），请重试或重启蓝牙")
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun start(inviteId: String, listener: Listener): Boolean {
        stop()
        this.listener = listener
        this.mtu = 23
        this.assembler.reset()
        this.advertiseStarted = false
        this.advertiseRequested = false
        this.currentInviteId = inviteId
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = try {
            manager?.adapter
        } catch (_: SecurityException) {
            null
        }
        if (adapter == null) {
            listener.onError("这台手机没有蓝牙")
            return false
        }
        if (try { !adapter.isEnabled } catch (_: SecurityException) { true }) {
            listener.onError("请先打开蓝牙")
            return false
        }
        val adv = try {
            adapter.bluetoothLeAdvertiser
        } catch (_: SecurityException) {
            null
        }
        if (adv == null) {
            listener.onError("这台手机的蓝牙不支持广播，无法出示配对码")
            return false
        }
        val srv = try {
            manager?.openGattServer(context, serverCallback)
        } catch (_: Exception) {
            null
        }
        if (srv == null) {
            listener.onError("蓝牙服务启动失败，请重试")
            return false
        }
        val service = BluetoothGattService(SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val rx = BluetoothGattCharacteristic(
            RX_UUID,
            BluetoothGattCharacteristic.PROPERTY_WRITE or
                BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE
        )
        val tx = BluetoothGattCharacteristic(
            TX_UUID,
            BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ
        )
        tx.addDescriptor(
            BluetoothGattDescriptor(
                CCCD_UUID,
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE
            )
        )
        service.addCharacteristic(rx)
        service.addCharacteristic(tx)
        txChar = tx
        server = srv
        advertiser = adv
        if (!srv.addService(service)) {
            stop()
            listener.onError("蓝牙服务添加失败，请重试")
            return false
        }
        // 通常 onServiceAdded 会先到；再兜底延时启动一次
        main.postDelayed({ startAdvertise(adapter, inviteId) }, 300)
        return true
    }

    @SuppressLint("MissingPermission")
    private fun startAdvertise(adapter: BluetoothAdapter, inviteId: String) {
        if (advertiseStarted || advertiseRequested) return
        val adv = advertiser ?: return
        advertiseRequested = true
        val idBytes = try {
            Pairing.inviteIdBytes(inviteId)
        } catch (_: Exception) {
            return
        }
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addManufacturerData(MANUF_COMPANY, ADV_MAGIC + idBytes)
            .build()
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setConnectable(true)
            .setTimeout(0)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .build()
        try {
            adv.startAdvertising(settings, data, advertiseCallback)
        } catch (_: Exception) {
            listener?.onError("蓝牙广播启动失败，请重试")
        }
    }

    private val serverCallback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService?) {
            main.post {
                if (listener == null || advertiseStarted || advertiseRequested) return@post
                if (currentInviteId.isEmpty()) return@post
                val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
                val adapter = try {
                    manager?.adapter
                } catch (_: SecurityException) {
                    null
                } ?: return@post
                startAdvertise(adapter, currentInviteId)
            }
        }

        override fun onConnectionStateChange(dev: BluetoothDevice?, status: Int, newState: Int) {
            main.post {
                if (dev == null) return@post
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    device = dev
                    mtu = 23
                    assembler.reset()
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    if (device == dev) {
                        device = null
                        assembler.reset()
                        finishSend(false)
                        listener?.onPeerGone()
                    }
                }
            }
        }

        override fun onMtuChanged(dev: BluetoothDevice?, mtuValue: Int) {
            main.post {
                if (dev != null && device == dev) mtu = mtuValue
            }
        }

        override fun onDescriptorWriteRequest(
            dev: BluetoothDevice?,
            requestId: Int,
            descriptor: BluetoothGattDescriptor?,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?
        ) {
            if (responseNeeded && dev != null) {
                try {
                    server?.sendResponse(dev, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
                } catch (_: Exception) {
                }
            }
        }

        override fun onCharacteristicWriteRequest(
            dev: BluetoothDevice?,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic?,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?
        ) {
            if (dev == null || characteristic == null) return
            if (characteristic.uuid != RX_UUID) {
                if (responseNeeded) {
                    try {
                        server?.sendResponse(dev, requestId, BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, 0, null)
                    } catch (_: Exception) {
                    }
                }
                return
            }
            if (responseNeeded) {
                try {
                    server?.sendResponse(dev, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
                } catch (_: Exception) {
                }
            }
            val chunk = value?.copyOf() ?: return
            main.post {
                device = dev
                val complete = assembler.feed(chunk)
                if (complete != null) listener?.onMessage(complete)
            }
        }

        override fun onNotificationSent(dev: BluetoothDevice?, status: Int) {
            main.post {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    sendNext()
                } else {
                    finishSend(false)
                }
            }
        }
    }

    /** 回复对端一条完整消息（分片 notify）。 */
    @SuppressLint("MissingPermission")
    fun send(payload: ByteArray, onDone: (Boolean) -> Unit) {
        val dev = device
        if (dev == null) {
            onDone(false)
            return
        }
        finishSend(false)
        val maxPayload = maxOf(8, mtu - 3 - 3)
        pendingChunks = BleChunks.split(payload, maxPayload)
        pendingIndex = 0
        sendCallback = onDone
        val timeout = Runnable { finishSend(false) }
        sendTimeout = timeout
        main.postDelayed(timeout, 8000L)
        sendNext()
    }

    @SuppressLint("MissingPermission")
    private fun sendNext() {
        val dev = device
        val tx = txChar
        val srv = server
        if (dev == null || tx == null || srv == null) {
            finishSend(false)
            return
        }
        if (pendingIndex >= pendingChunks.size) {
            finishSend(true)
            return
        }
        val chunk = pendingChunks[pendingIndex++]
        val ok = try {
            if (Build.VERSION.SDK_INT >= 33) {
                srv.notifyCharacteristicChanged(dev, tx, false, chunk) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                run {
                    tx.value = chunk
                    srv.notifyCharacteristicChanged(dev, tx, false)
                }
            }
        } catch (_: Exception) {
            false
        }
        if (!ok) finishSend(false)
    }

    private fun finishSend(ok: Boolean) {
        sendTimeout?.let { main.removeCallbacks(it) }
        sendTimeout = null
        val cb = sendCallback
        sendCallback = null
        pendingChunks = emptyList()
        pendingIndex = 0
        cb?.invoke(ok)
    }

    /** 拒绝/断开当前对端，但保留广播继续等待（或由调用方 stop 后换新码）。 */
    @SuppressLint("MissingPermission")
    fun dropPeer() {
        val dev = device
        device = null
        assembler.reset()
        finishSend(false)
        if (dev != null) {
            try {
                server?.cancelConnection(dev)
            } catch (_: Exception) {
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        listener = null
        device = null
        assembler.reset()
        finishSend(false)
        try {
            advertiser?.stopAdvertising(advertiseCallback)
        } catch (_: Exception) {
        }
        advertiser = null
        try {
            server?.clearServices()
            server?.close()
        } catch (_: Exception) {
        }
        server = null
        txChar = null
        advertiseStarted = false
        advertiseRequested = false
        currentInviteId = ""
        main.removeCallbacksAndMessages(null)
    }
}

/**
 * 扫码方（去扫别人码的一方）：BLE 扫描 → 连接 → 写入 HELLO → 等 OK 通知。
 * 所有回调都切回主线程。
 */
class BleCentral(private val context: Context) {

    interface Listener {
        fun onStatus(text: String)
        fun onMessage(data: ByteArray)
        fun onError(message: String)
    }

    private val main = Handler(Looper.getMainLooper())
    private var adapter: BluetoothAdapter? = null
    private var scanner: BluetoothLeScanner? = null
    private var gatt: BluetoothGatt? = null
    private var rxChar: BluetoothGattCharacteristic? = null
    private var txChar: BluetoothGattCharacteristic? = null
    private var listener: Listener? = null
    private var inviteId = ""
    private var helloPayload: ByteArray? = null
    private var mtu = 23
    private val assembler = ChunkAssembler()
    private var completed = false
    private var closed = false
    private var scanning = false
    private var connecting = false
    private var notifyStarted = false
    private var chunks: List<ByteArray> = emptyList()
    private var chunkIndex = 0
    private var timeout: Runnable? = null

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult?) {
            if (result == null) return
            val r = result
            main.post { handleScan(r) }
        }

        override fun onScanFailed(errorCode: Int) {
            main.post {
                if (!scanning || completed) return@post
                if (!connecting) fail("蓝牙扫描失败（错误码 $errorCode），请重试")
            }
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt?, status: Int, newState: Int) {
            main.post {
                if (g == null || completed) return@post
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    listener?.onStatus("已找到对方，正在建立安全连接…")
                    try {
                        g.discoverServices()
                    } catch (_: Exception) {
                        fail("蓝牙服务发现失败")
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    fail("蓝牙连接已断开，请靠近一点重试")
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt?, status: Int) {
            main.post {
                if (g == null || completed) return@post
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    fail("蓝牙服务发现失败")
                    return@post
                }
                val svc = g.getService(BlePeripheral.SERVICE_UUID)
                val rx = svc?.getCharacteristic(BlePeripheral.RX_UUID)
                val tx = svc?.getCharacteristic(BlePeripheral.TX_UUID)
                if (svc == null || rx == null || tx == null) {
                    fail("对方的蓝牙配对服务不匹配，请双方都升级到最新版")
                    return@post
                }
                rxChar = rx
                txChar = tx
                val requested = try {
                    g.requestMtu(247)
                } catch (_: Exception) {
                    false
                }
                if (requested) {
                    main.postDelayed({ continueAfterMtu() }, 700L)
                } else {
                    continueAfterMtu()
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt?, mtuValue: Int, status: Int) {
            main.post {
                if (status == BluetoothGatt.GATT_SUCCESS) mtu = mtuValue
                continueAfterMtu()
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt?, descriptor: BluetoothGattDescriptor?, status: Int) {
            main.post {
                if (completed) return@post
                if (descriptor?.uuid != BlePeripheral.CCCD_UUID) return@post
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    startWriteHello()
                } else {
                    fail("蓝牙通道开启失败，请重试")
                }
            }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt?, characteristic: BluetoothGattCharacteristic?, status: Int) {
            main.post {
                if (completed) return@post
                if (characteristic?.uuid != BlePeripheral.RX_UUID) return@post
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    fail("配对资料发送失败，请重试")
                    return@post
                }
                writeNextHelloChunk()
            }
        }

        // Android 13+ 的新回调
        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            val copy = value.copyOf()
            main.post { handleIncoming(copy) }
        }

        // Android 12 及以下的旧回调
        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(g: BluetoothGatt?, characteristic: BluetoothGattCharacteristic?) {
            if (Build.VERSION.SDK_INT >= 33) return
            @Suppress("DEPRECATION")
            val value = characteristic?.value?.copyOf() ?: return
            main.post { handleIncoming(value) }
        }
    }

    private fun handleIncoming(chunk: ByteArray) {
        if (completed) return
        val complete = assembler.feed(chunk) ?: return
        completed = true
        timeout?.let { main.removeCallbacks(it) }
        timeout = null
        listener?.onMessage(complete)
        // 让通知走完再断开
        main.postDelayed({ closeGatt() }, 250L)
    }

    private fun continueAfterMtu() {
        if (notifyStarted || completed) return
        notifyStarted = true
        val g = gatt
        val tx = txChar
        if (g == null || tx == null) {
            fail("蓝牙连接已断开，请重试")
            return
        }
        val ok = try {
            g.setCharacteristicNotification(tx, true)
            val d = tx.getDescriptor(BlePeripheral.CCCD_UUID)
            if (d == null) {
                fail("对方的蓝牙通道不完整，请双方都升级到最新版")
                return
            }
            val value = byteArrayOf(0x01, 0x00)
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeDescriptor(d, value) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                run {
                    d.value = value
                    g.writeDescriptor(d)
                }
            }
        } catch (_: Exception) {
            false
        }
        if (!ok) fail("蓝牙通道开启失败，请重试")
    }

    private fun startWriteHello() {
        val payload = helloPayload
        if (payload == null) {
            fail("配对资料为空")
            return
        }
        val size = maxOf(8, mtu - 3 - 3)
        chunks = BleChunks.split(payload, size)
        chunkIndex = 0
        writeNextHelloChunk()
    }

    @SuppressLint("MissingPermission")
    private fun writeNextHelloChunk() {
        if (completed) return
        if (chunkIndex >= chunks.size) {
            // HELLO 已全部发出，接下来等对方输入配对码并允许
            listener?.onStatus("WAIT_PERMISSION")
            timeout?.let { main.removeCallbacks(it) }
            val t = Runnable { fail("等待对方确认超时，请重试") }
            timeout = t
            main.postDelayed(t, 90_000L)
            return
        }
        val g = gatt
        val rx = rxChar
        if (g == null || rx == null) {
            fail("蓝牙连接已断开，请重试")
            return
        }
        val chunk = chunks[chunkIndex++]
        val ok = try {
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(
                    rx,
                    chunk,
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                ) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                run {
                    rx.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    rx.value = chunk
                    g.writeCharacteristic(rx)
                }
            }
        } catch (_: Exception) {
            false
        }
        if (!ok) fail("配对资料发送失败，请重试")
    }

    private fun handleScan(result: ScanResult) {
        if (completed || connecting) return
        val data = result.scanRecord?.getManufacturerSpecificData(0xFFFF) ?: return
        if (data.size < 11) return
        if (data[0] != 0x4C.toByte() || data[1] != 0x43.toByte() || data[2] != 0x03.toByte()) return
        val expected = try {
            Pairing.inviteIdBytes(inviteId)
        } catch (_: Exception) {
            return
        }
        for (i in expected.indices) {
            if (data[3 + i] != expected[i]) return
        }
        // 匹配到了本次邀请的广播
        connecting = true
        stopScan()
        listener?.onStatus("已找到对方，正在建立蓝牙连接…")
        try {
            gatt = result.device.connectGatt(
                context,
                false,
                gattCallback,
                BluetoothDevice.TRANSPORT_LE
            )
            if (gatt == null) fail("蓝牙连接失败，请重试")
        } catch (_: SecurityException) {
            fail("需要允许使用附近设备（蓝牙）权限")
        } catch (_: Exception) {
            fail("蓝牙连接失败，请重试")
        }
    }

    @SuppressLint("MissingPermission")
    private fun startScan(filtered: Boolean) {
        val sc = scanner ?: return
        if (completed) return
        stopScan()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        val filters: List<ScanFilter> = if (filtered) {
            val pattern = byteArrayOf(0x4C, 0x43, 0x03) + try {
                Pairing.inviteIdBytes(inviteId)
            } catch (_: Exception) {
                ByteArray(0)
            }
            val mask = ByteArray(pattern.size) { 0xFF.toByte() }
            listOf(
                ScanFilter.Builder()
                    .setManufacturerData(0xFFFF, pattern, mask)
                    .build()
            )
        } else {
            emptyList()
        }
        try {
            sc.startScan(filters, settings, scanCallback)
            scanning = true
        } catch (_: SecurityException) {
            fail("需要允许使用附近设备（蓝牙）权限")
        } catch (_: Exception) {
            fail("蓝牙扫描启动失败，请重试")
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        if (!scanning) return
        scanning = false
        try {
            scanner?.stopScan(scanCallback)
        } catch (_: Exception) {
        }
    }

    /**
     * 开始查找并配对。
     * @param inviteId 被扫方二维码里的一次性邀请编号
     * @param helloPayload 已用会话密钥加密的 HELLO 信封
     */
    @SuppressLint("MissingPermission")
    fun start(inviteId: String, helloPayload: ByteArray, listener: Listener): Boolean {
        stop()
        this.listener = listener
        this.inviteId = inviteId
        this.helloPayload = helloPayload
        this.mtu = 23
        this.assembler.reset()
        completed = false
        closed = false
        scanning = false
        connecting = false
        notifyStarted = false
        val msg = BlePermissions.ready(context)
        if (msg != null) {
            listener.onError(msg)
            return false
        }
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val a = try {
            manager?.adapter
        } catch (_: SecurityException) {
            null
        } ?: run {
            listener.onError("这台手机没有蓝牙")
            return false
        }
        val sc = try {
            a.bluetoothLeScanner
        } catch (_: SecurityException) {
            null
        }
        if (sc == null) {
            listener.onError("蓝牙扫描不可用，请检查蓝牙是否打开")
            return false
        }
        adapter = a
        scanner = sc
        listener.onStatus("正在通过蓝牙寻找对方…")
        startScan(true)
        // 4 秒后还没找到，改用无过滤扫描（自己按广播内容匹配），兼容部分机型
        main.postDelayed({
            if (!scanning && !connecting && !completed) startScan(false)
        }, 4000L)
        val t = Runnable { if (!completed && !connecting) fail("没有找到对方的蓝牙信号，请靠近一点并确认对方停留在二维码页面") }
        timeout = t
        main.postDelayed(t, 22_000L)
        return true
    }

    private fun fail(message: String) {
        if (completed) return
        completed = true
        timeout?.let { main.removeCallbacks(it) }
        timeout = null
        val l = listener
        cleanup()
        l?.onError(message)
    }

    @SuppressLint("MissingPermission")
    private fun closeGatt() {
        val g = gatt
        gatt = null
        rxChar = null
        txChar = null
        try {
            g?.disconnect()
        } catch (_: Exception) {
        }
        try {
            g?.close()
        } catch (_: Exception) {
        }
    }

    @SuppressLint("MissingPermission")
    private fun cleanup() {
        stopScan()
        closeGatt()
        chunks = emptyList()
        chunkIndex = 0
        helloPayload = null
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        completed = true
        timeout?.let { main.removeCallbacks(it) }
        timeout = null
        cleanup()
        listener = null
        main.removeCallbacksAndMessages(null)
    }
}
