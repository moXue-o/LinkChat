package com.example.roamkeep

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets

/**
 * TCP 直连通道，与 UDP 漫游通道并行，谁先通用谁。
 *
 *  - 服务启动即监听 ::（IPv6 全地址）的 9000 端口，对方随时可以连入；
 *  - 只要通过 UDP 心跳知道对方地址，就每 3 秒尝试主动连一次；
 *  - 双方同时互连时会出现两条连接，用「发起方地址较大者胜」的规则，
 *    保证两台手机最终留下同一条连接；
 *  - 5 秒一次心跳，20 秒收不到任何数据就判定断线并自动重建。
 */
class TcpChat(private val port: Int = Core.PORT) {

    companion object {
        private const val PING = "##K##"
        private const val PONG = "##P##"
        private const val PING_EVERY_MS = 5_000L
        private const val IDLE_CLOSE_MS = 20_000L
        private const val RETRY_MS = 3_000L
        private const val CONNECT_TIMEOUT_MS = 1_500
        private const val MAX_CANDIDATES = 4
    }

    @Volatile var connected = false
        private set

    @Volatile private var socket: Socket? = null
    @Volatile private var writer: PrintWriter? = null
    @Volatile private var initiator = ""
    @Volatile private var running = false
    @Volatile private var lastInbound = 0L
    @Volatile private var lastPing = 0L
    @Volatile private var lastAttempt = 0L
    private var server: ServerSocket? = null

    @Synchronized
    fun start() {
        if (running) return
        running = true
        try {
            val s = ServerSocket()
            s.reuseAddress = true
            s.bind(InetSocketAddress(InetAddress.getByName("::"), port))
            server = s
            Core.updateTcp("监听 $port 端口，等待对方连入", false)
            Core.log("TCP 端口 $port 已开放（与 UDP 并行，谁通用谁）")
            Thread({ acceptLoop(s) }, "tcp-accept").apply { isDaemon = true; start() }
        } catch (e: Exception) {
            Core.log("TCP 端口 $port 打不开：${e.message}")
            Core.updateTcp("端口 $port 打不开", false)
        }
        Thread({ watchLoop() }, "tcp-watch").apply { isDaemon = true; start() }
    }

    @Synchronized
    fun stop() {
        running = false
        try {
            server?.close()
        } catch (_: Exception) {
        }
        server = null
        val cur = socket
        socket = null
        writer = null
        connected = false
        if (cur != null) closeQuiet(cur)
    }

    /** 用户点了「开始连接」：立刻发起一次 TCP 尝试。 */
    fun retryNow() {
        lastAttempt = 0L
    }

    /**
     * 会合读到对端新地址后调用：如果当前连的还是旧地址，直接断开，
     * 让后台循环去连新的那批地址。
     */
    fun reconnectIfStale(addrs: List<String>) {
        val cur = socket ?: return
        val remote = cur.inetAddress?.hostAddress?.substringBefore('%') ?: return
        if (addrs.any { it.equals(remote, ignoreCase = true) }) return
        Core.log("对端地址已变，断开旧连接 $remote，改连 ${addrs.firstOrNull()}")
        closeSocket(cur)
    }

    @Synchronized
    fun send(text: String): Boolean {
        val w = writer ?: return false
        val enc = Secure.encryptText(text) ?: run {
            Core.log("没有会话密钥，这条消息无法加密，已取消发送")
            return false
        }
        return writeLine(w, enc)
    }

    /** 发送一行已经是密文的帧（图片/文件分块用）。 */
    @Synchronized
    fun sendRaw(line: String): Boolean {
        val w = writer ?: return false
        return writeLine(w, line)
    }

    private fun writeLine(w: PrintWriter, line: String): Boolean = try {
        w.println(line)
        w.flush()
        if (w.checkError()) {
            dropBroken()
            false
        } else {
            true
        }
    } catch (e: Exception) {
        Core.log("TCP 发送异常：${e.message}")
        dropBroken()
        false
    }

    /** 收发失败说明这条连接已经死了：立刻摘掉，后台循环马上会重连。 */
    fun dropBroken() {
        val cur = socket ?: return
        synchronized(this) {
            if (socket === cur) {
                socket = null
                writer = null
                connected = false
                initiator = ""
            }
        }
        try {
            cur.shutdownInput()
        } catch (_: Exception) {
        }
        closeQuiet(cur)
        Core.updateTcp("连接异常，正在重连", false)
        Core.log("TCP 连接异常，已立即断开并开始重连")
    }

    // ---------------- 内部 ----------------

    private fun acceptLoop(s: ServerSocket) {
        while (running) {
            val c = try {
                s.accept()
            } catch (_: Exception) {
                if (running) sleepQuiet(300)
                continue
            }
            adopt(c, inbound = true)
        }
    }

    private fun watchLoop() {
        while (running) {
            sleepQuiet(1000)
            val now = System.currentTimeMillis()
            val cur = socket
            if (cur != null) {
                if (now - lastInbound > IDLE_CLOSE_MS) {
                    Core.log("TCP 超过 20 秒没收到对方数据，判定断线，准备重建连接")
                    closeSocket(cur)
                    continue
                }
                if (now - lastPing >= PING_EVERY_MS) {
                    lastPing = now
                    val w = writer
                    try {
                        w?.println(PING)
                        w?.flush()
                        if (w?.checkError() == true) closeSocket(cur)
                    } catch (_: Exception) {
                        closeSocket(cur)
                    }
                }
            } else if (now - lastAttempt >= RETRY_MS) {
                lastAttempt = now
                val candidates = Core.engine?.peerCandidates().orEmpty()
                if (candidates.isNotEmpty()) tryConnect(candidates)
            }
        }
    }

    private fun tryConnect(hosts: List<String>) {
        for (h in hosts.take(MAX_CANDIDATES)) {
            if (!running || socket != null) return
            val c = Socket()
            try {
                // 移动网络多网络环境下，出站 TCP 也显式绑定当前默认网络，否则可能 ENETUNREACH
                Core.appContext?.getSystemService(android.net.ConnectivityManager::class.java)
                    ?.activeNetwork?.let { net -> runCatching { net.bindSocket(c) } }
                c.connect(InetSocketAddress(InetAddress.getByName(h), port), CONNECT_TIMEOUT_MS)
            } catch (_: Exception) {
                closeQuiet(c)
                continue
            }
            if (!running || socket != null) {
                closeQuiet(c)
                return
            }
            adopt(c, inbound = false)
            return
        }
    }

    private fun adopt(c: Socket, inbound: Boolean) {
        try {
            c.tcpNoDelay = true
            c.keepAlive = true
        } catch (_: Exception) {
        }

        val remoteHost = c.inetAddress?.hostAddress?.substringBefore('%') ?: "?"
        val selfHost = c.localAddress?.hostAddress?.substringBefore('%') ?: ""
        // 同一条连接两侧算出的 initiator 必须一致：都是「发起方」的地址
        val newInit = (if (inbound) remoteHost else selfHost).lowercase()

        val reader: BufferedReader
        val pw: PrintWriter
        try {
            reader = BufferedReader(InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))
            pw = PrintWriter(OutputStreamWriter(c.getOutputStream(), StandardCharsets.UTF_8), true)
        } catch (_: Exception) {
            closeQuiet(c)
            return
        }

        var replaced: Socket? = null
        synchronized(this) {
            if (!running) {
                closeQuiet(c)
                return
            }
            val cur = socket
            if (cur != null && cur !== c) {
                // 两条交叉连接里，保留发起方地址较大的一条；两侧判断结果一致
                if (newInit <= initiator) {
                    closeQuiet(c)
                    return
                }
                replaced = cur
            }
            socket = c
            writer = pw
            initiator = newInit
            connected = true
            lastInbound = System.currentTimeMillis()
            lastPing = 0L
        }
        replaced?.let { closeQuiet(it) }

        Core.updateTcp((if (inbound) "对方连入 " else "已连到对方 ") + remoteHost, true)
        Core.log("TCP 直连已建立（${if (inbound) "对方连入" else "本机主动"}）：$remoteHost")
        // 立刻探活：对方回 PONG 才算真的通
        try {
            pw.println(PING)
            pw.flush()
        } catch (_: Exception) {
        }
        Thread({ readLoop(c, reader) }, "tcp-read").apply { isDaemon = true; start() }
    }

    private fun readLoop(c: Socket, r: BufferedReader) {
        try {
            while (running) {
                val line = r.readLine() ?: break
                lastInbound = System.currentTimeMillis()
                if (line == PING) {
                    // 对方在探活，回一个 PONG，证明这条连接两侧都还活着
                    val w = writer
                    try {
                        w?.println(PONG)
                        w?.flush()
                    } catch (_: Exception) {
                    }
                    continue
                }
                if (line.isEmpty() || line == PONG) continue
                // 图片/文件的分块帧，交给 FileTransfer 拼装
                if (line.startsWith("##F##") || line.startsWith("##D##") || line.startsWith("##E##")) {
                    FileTransfer.onLine(line)
                    continue
                }
                if (line.startsWith("##")) continue
                val plain = Secure.decryptText(line)
                if (plain == null) {
                    Core.log("[对方] 收到一条解密不了的消息（可能两边配对码不一致）")
                    Chat.add(false, "（收到一条无法解密的加密消息，请检查两边是否互扫过）", "TCP", false)
                    continue
                }
                // \u0001 开头是控制帧（昵称/头像更新通知与确认），不显示为聊天消息
                if (plain.startsWith("\u0001") && Rendezvous.onProfileControl(plain)) continue
                Chat.add(false, plain, "TCP")
                Core.log("[对方] $plain")
            }
        } catch (_: Exception) {
        } finally {
            var current = false
            synchronized(this) {
                if (socket === c) {
                    socket = null
                    writer = null
                    connected = false
                    initiator = ""
                    current = true
                }
            }
            closeQuiet(c)
            // 这条就是当前连接，正在传的文件肯定断了
            if (current) FileTransfer.abortAll()
            if (current && running) {
                Core.updateTcp("已断开，正在重试（UDP 通道不受影响）", false)
                Core.log("TCP 通道断开，稍后自动重连")
            }
        }
    }

    private fun closeSocket(c: Socket) {
        try {
            c.shutdownInput()
        } catch (_: Exception) {
        }
        closeQuiet(c)
    }

    private fun closeQuiet(c: Socket) {
        try {
            c.close()
        } catch (_: Exception) {
        }
    }

    private fun sleepQuiet(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
        }
    }
}