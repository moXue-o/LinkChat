package com.example.roamkeep

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/**
 * 运行在独立进程（:guard）里的守护服务。
 *
 * 与 RoamService 互相绑定：任一方被系统回收，另一方会立刻感知并把它拉回来。
 * 这是不依赖任何外部工具的「双进程互守」，也是 Stellar 里同名机制的简化版。
 */
class GuardService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private var bound = false

    private val mainConn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            bound = true
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bound = false
            Core.log("守护进程：主服务断连，2 秒后拉起")
            handler.postDelayed({ revive() }, 2000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        Core.init(this)
        bindMain()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        bindMain()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        try {
            if (bound) unbindService(mainConn)
        } catch (_: Exception) {
        }
        bound = false
        super.onDestroy()
    }

    private fun revive() {
        try {
            RoamService.startFromBackground(this)
        } catch (_: Exception) {
        }
        bindMain()
    }

    private fun bindMain() {
        if (bound) return
        try {
            bindService(Intent(this, RoamService::class.java), mainConn, Context.BIND_AUTO_CREATE)
        } catch (_: Exception) {
        }
    }
}