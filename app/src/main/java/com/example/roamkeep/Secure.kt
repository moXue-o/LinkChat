package com.example.roamkeep

import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * 加解密工具（消息与会合文件共用）。
 *
 * 规则：
 *  1. 密钥只由「配对码」推出来，密钥本身不存、不传；
 *  2. 聊天用「双方配对码拼起来」的会话密钥，两台手机算出来完全一样；
 *  3. 会合文件用「发布者自己的配对码」，谁扫了发布者的码谁就能解开；
 *  4. AES-GCM 自带防篡改，内容被改过会直接解不开。
 */
object Secure {

    private const val SALT = "RoamKeep-secret-v1"
    private const val ITER = 60_000
    private const val BITS = 256
    private const val IV_LEN = 12
    private const val TAG_BITS = 128

    private val cache = ConcurrentHashMap<String, SecretKey>()
    private val rnd = SecureRandom()

    @Volatile private var current: SecretKey? = null
    @Volatile private var candidates: List<SecretKey> = emptyList()
    /** 按好友维护的会话密钥：peerId → chatSecret 派生密钥。多对端 UDP 用来识别发送者/认证 HELLO。 */
    @Volatile private var peerKeys: Map<String, SecretKey> = emptyMap()
    @Volatile private var preferredPeerId: String = ""

    /** 20 位随机配对码，去掉了容易看错的 0/O/1/l。 */
    fun newSecret(len: Int = 20): String {
        val chars = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"
        val sb = StringBuilder(len)
        repeat(len) { sb.append(chars[rnd.nextInt(chars.length)]) }
        return sb.toString()
    }

    /** 8 位十六进制设备号，用来给仓库里的文件命名。 */
    fun newDeviceId(): String {
        val chars = "0123456789abcdef"
        val sb = StringBuilder(8)
        repeat(8) { sb.append(chars[rnd.nextInt(16)]) }
        return sb.toString()
    }

    /** 双方各自的配对码 → 同一把会话密钥（排序后拼接，先后顺序不影响结果）。 */
    fun chatSecret(own: String, peer: String): String {
        val a: String
        val b: String
        if (own <= peer) {
            a = own
            b = peer
        } else {
            a = peer
            b = own
        }
        return "chat|$a|$b"
    }

    private fun keyOf(material: String): SecretKey = cache.getOrPut(material) {
        val factory = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        } catch (_: Exception) {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
        }
        val spec = PBEKeySpec(
            material.toCharArray(),
            SALT.toByteArray(Charsets.UTF_8),
            ITER,
            BITS
        )
        SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
    }

    /** 由会合线程刷新可用的会话密钥；all 是所有配对对象的组合密钥。 */
    fun updateChatKeys(all: List<String>, preferred: String?) {
        val keys = ArrayList<SecretKey>()
        for (m in all.distinct()) keys.add(keyOf(m))
        candidates = keys
        val pick = preferred?.takeIf { all.contains(it) } ?: all.firstOrNull()
        current = pick?.let { keyOf(it) }
    }

    fun hasChatKey(): Boolean = current != null

    // ---------------- 多对端：按好友维护密钥 ----------------

    /** 一次性刷新全部好友的会话密钥；preferredPeer 是当前聊天好友。 */
    @Synchronized
    fun updatePeerKeys(materials: Map<String, String>, preferredPeer: String?) {
        val keys = LinkedHashMap<String, SecretKey>()
        for ((id, m) in materials) keys[id] = keyOf(m)
        peerKeys = keys
        val pick = preferredPeer?.takeIf { keys.containsKey(it) } ?: keys.keys.firstOrNull()
        preferredPeerId = pick ?: ""
        current = pick?.let { keys[it] }
        candidates = keys.values.toList()
    }

    /** 切换当前聊天好友：只换首选密钥，不影响其他好友的密钥。 */
    @Synchronized
    fun setPreferredPeer(peerId: String) {
        val k = peerKeys[peerId] ?: return
        preferredPeerId = peerId
        current = k
    }

    fun hasKeyFor(peerId: String): Boolean = peerKeys.containsKey(peerId)

    fun encryptTextForPeer(peerId: String, plain: String): String? {
        val k = peerKeys[peerId] ?: return null
        return try {
            Base64.encodeToString(seal(k, plain.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        } catch (_: Exception) {
            null
        }
    }

    fun encryptBytesForPeer(peerId: String, data: ByteArray): String? {
        val k = peerKeys[peerId] ?: return null
        return try {
            Base64.encodeToString(seal(k, data), Base64.NO_WRAP)
        } catch (_: Exception) {
            null
        }
    }

    /** 依次用首选密钥 + 其他好友密钥尝试解密，返回 (发送者 peerId, 明文)；解不开返回 null。 */
    fun decryptForPeer(token: String): Pair<String, String>? {
        val data = decodeToken(token) ?: return null
        for ((peerId, key) in orderedPeerKeys()) {
            val plain = open(key, data) ?: continue
            return peerId to String(plain, Charsets.UTF_8)
        }
        return null
    }

    fun decryptBytesForPeer(token: String): Pair<String, ByteArray>? {
        val data = decodeToken(token) ?: return null
        for ((peerId, key) in orderedPeerKeys()) {
            val plain = open(key, data) ?: continue
            return peerId to plain
        }
        return null
    }

    private fun decodeToken(token: String): ByteArray? = try {
        Base64.decode(token, Base64.NO_WRAP)
    } catch (_: Exception) {
        null
    }

    private fun orderedPeerKeys(): List<Pair<String, SecretKey>> {
        val keys = peerKeys
        if (keys.isEmpty()) return emptyList()
        val out = ArrayList<Pair<String, SecretKey>>(keys.size)
        val pref = preferredPeerId
        keys[pref]?.let { out.add(pref to it) }
        for ((id, k) in keys) {
            if (id != pref) out.add(id to k)
        }
        return out
    }

    // ---------------- HELLO 心跳认证 ----------------

    /** 用和该好友的会话密钥对 HELLO 做 HMAC-SHA256，取前 16 个十六进制字符。 */
    fun helloTag(peerId: String, ts: String, devId: String): String? {
        val k = peerKeys[peerId] ?: return null
        return hmacHex(k, "hello|$ts|$devId")
    }

    fun verifyHelloTag(peerId: String, ts: String, devId: String, tag: String): Boolean {
        val k = peerKeys[peerId] ?: return false
        val want = hmacHex(k, "hello|$ts|$devId") ?: return false
        return MessageDigest.isEqual(
            want.toByteArray(Charsets.UTF_8),
            tag.toByteArray(Charsets.UTF_8)
        )
    }

    private fun hmacHex(key: SecretKey, msg: String): String? = try {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key.encoded, "HmacSHA256"))
        val out = mac.doFinal(msg.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(16)
        for (i in 0 until 8) sb.append("%02x".format(out[i].toInt() and 0xFF))
        sb.toString()
    } catch (_: Exception) {
        null
    }

    // ---------------- 聊天消息 ----------------

    /** 加密成一行可放进 TCP / UDP 的文本；没有会话密钥时返回 null。 */
    fun encryptText(plain: String): String? {
        val k = current ?: return null
        return try {
            Base64.encodeToString(seal(k, plain.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        } catch (_: Exception) {
            null
        }
    }

    /** 依次用「当前密钥 + 所有已知密钥」尝试解密，都解不开返回 null。 */
    fun decryptText(token: String): String? {
        val data = try {
            Base64.decode(token, Base64.NO_WRAP)
        } catch (_: Exception) {
            return null
        }
        val order = ArrayList<SecretKey>()
        current?.let { order.add(it) }
        order.addAll(candidates)
        for (k in order) {
            val plain = open(k, data) ?: continue
            return String(plain, Charsets.UTF_8)
        }
        return null
    }

    // ---------------- 图片 / 文件分块 ----------------

    /** 加密一段二进制，结果是一行可放进 TCP 的 base64 文本。 */
    fun encryptBytes(data: ByteArray): String? {
        val k = current ?: return null
        return try {
            Base64.encodeToString(seal(k, data), Base64.NO_WRAP)
        } catch (_: Exception) {
            null
        }
    }

    /** 解密一段二进制；密钥不对或数据被改过都返回 null。 */
    fun decryptBytes(token: String): ByteArray? {
        val data = try {
            Base64.decode(token, Base64.NO_WRAP)
        } catch (_: Exception) {
            return null
        }
        val order = ArrayList<SecretKey>()
        current?.let { order.add(it) }
        order.addAll(candidates)
        for (k in order) {
            open(k, data)?.let { return it }
        }
        return null
    }

    // ---------------- 会合文件 ----------------

    fun sealFile(secret: String, plain: String): ByteArray? = try {
        seal(keyOf("file|$secret"), plain.toByteArray(Charsets.UTF_8))
    } catch (_: Exception) {
        null
    }

    fun openFile(secret: String, data: ByteArray): String? {
        val plain = open(keyOf("file|$secret"), data) ?: return null
        return String(plain, Charsets.UTF_8)
    }

    // ---------------- 底层 ----------------

    private fun seal(k: SecretKey, plain: ByteArray): ByteArray {
        val iv = ByteArray(IV_LEN)
        rnd.nextBytes(iv)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, k, GCMParameterSpec(TAG_BITS, iv))
        return iv + c.doFinal(plain)
    }

    private fun open(k: SecretKey, data: ByteArray): ByteArray? {
        if (data.size <= IV_LEN) return null
        return try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(TAG_BITS, data, 0, IV_LEN))
            c.doFinal(data, IV_LEN, data.size - IV_LEN)
        } catch (_: Exception) {
            null
        }
    }
}