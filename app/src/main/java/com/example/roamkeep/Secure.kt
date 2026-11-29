package com.example.roamkeep

import android.util.Base64
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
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