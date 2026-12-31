package com.example.roamkeep

import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 面对面蓝牙配对的密码学与二维码协议（LC3）。
 *
 * 安全要点：
 *  1. 二维码里只放一次性邀请编号 + 被扫方本次临时生成的 ECDH 公钥，不放长期 secret / 令牌；
 *  2. 扫码方生成自己的临时 ECDH 密钥对；双方用 ECDH(P-256) 算出只有两台手机知道的共享密钥；
 *  3. 蓝牙上跑的所有资料都用该共享密钥做 AES-256-GCM 加密，并绑定本次二维码的“会话文本”防篡改；
 *  4. 屏幕上显示的 6 位配对码由同一把密钥派生，被扫方必须输入对方手机上的码才允许配对，
 *     中间人换钥匙会导致两边算出的码不同，从而被人工发现并拒绝。
 */
object Pairing {

    const val PREFIX = "LC3"
    const val TTL_MS = 120_000L
    private const val IV_LEN = 12
    private const val TAG_BITS = 128
    private val rnd = SecureRandom()

    /** 被扫方（展示二维码的一方）的一次性邀请。 */
    data class Invite(
        val inviteId: String,
        val keyPair: KeyPair,
        val pubB64: String,
        val nonce: String,
        val expiresAt: Long,
        val qr: String
    )

    /** 扫到的对方邀请（已校验格式）。 */
    data class Scanned(
        val inviteId: String,
        val deviceId: String,
        val name: String,
        val pubB64: String,
        val nonce: String,
        val expiresAt: Long
    )

    /** 配对时交换的对方资料（当前最新值，以握手为准）。 */
    data class PeerInfo(
        val deviceId: String,
        val name: String,
        val svc: String,
        val repo: String,
        val secret: String,
        val nonce: String
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("dev", deviceId)
            .put("name", name)
            .put("svc", svc)
            .put("repo", repo)
            .put("secret", secret)
            .put("n", nonce)

        companion object {
            fun from(o: JSONObject): PeerInfo? {
                val dev = o.optString("dev").trim()
                val name = o.optString("name").trim()
                val svc = o.optString("svc").trim()
                val repo = o.optString("repo").trim()
                val secret = o.optString("secret").trim()
                val nonce = o.optString("n").trim()
                if (dev.isEmpty() || svc.isEmpty() || repo.isEmpty() || secret.isEmpty()) return null
                return PeerInfo(dev, name.ifEmpty { "对方手机" }, svc, repo, secret, nonce)
            }
        }
    }

    // ---------------- 邀请 / 二维码 ----------------

    fun newInvite(deviceId: String, deviceName: String): Invite {
        val idBytes = ByteArray(8).also { rnd.nextBytes(it) }
        val inviteId = hex(idBytes)
        val kp = newKeyPair()
        val pub = encodePublic(kp.public)
        val nonce = b64(ByteArray(16).also { rnd.nextBytes(it) })
        val expiresAt = System.currentTimeMillis() + TTL_MS
        val name = try {
            URLEncoder.encode(deviceName, "UTF-8")
        } catch (_: Exception) {
            "phone"
        }
        val qr = "$PREFIX|inv=$inviteId|dev=$deviceId|name=$name" +
            "|pk=$pub|n=$nonce|exp=${expiresAt / 1000}"
        return Invite(inviteId, kp, pub, nonce, expiresAt, qr)
    }

    fun parseQr(raw: String): Scanned? {
        val text = raw.trim()
        if (!text.startsWith("$PREFIX|")) return null
        val map = HashMap<String, String>()
        for (part in text.split("|").drop(1)) {
            val i = part.indexOf('=')
            if (i <= 0) return null
            map[part.substring(0, i)] = part.substring(i + 1)
        }
        val inv = map["inv"] ?: return null
        val dev = map["dev"]?.trim().orEmpty()
        val pkB64 = map["pk"] ?: return null
        val nonce = map["n"] ?: return null
        val expSec = map["exp"]?.toLongOrNull() ?: return null
        val name = try {
            URLDecoder.decode(map["name"].orEmpty(), "UTF-8")
        } catch (_: Exception) {
            "对方手机"
        }
        if (!Regex("^[0-9a-f]{16}$").matches(inv)) return null
        if (dev.isEmpty()) return null
        if (expSec <= 0L) return null
        try {
            decodePublic(pkB64)
        } catch (_: Exception) {
            return null
        }
        return Scanned(inv, dev, name.ifBlank { "对方手机" }, pkB64, nonce, expSec * 1000L)
    }

    fun inviteIdBytes(inviteId: String): ByteArray {
        val out = ByteArray(inviteId.length / 2)
        for (i in out.indices) {
            out[i] = ((inviteId[i * 2].digitToInt(16) shl 4) or inviteId[i * 2 + 1].digitToInt(16)).toByte()
        }
        return out
    }

    // ---------------- 临时密钥 ----------------

    fun newKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"), rnd)
        }.generateKeyPair()

    fun encodePublic(key: PublicKey): String = b64(key.encoded)

    fun decodePublic(b64Spki: String): PublicKey =
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(unB64(b64Spki)))

    /** 由 ECDH 共享秘密 + 本次会话文本派生出 32 字节 AES 密钥。 */
    fun deriveKey(
        priv: PrivateKey,
        peerPubB64: String,
        aPubB64: String,
        bPubB64: String,
        inviteId: String
    ): ByteArray {
        val peer = decodePublic(peerPubB64)
        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(priv)
        ka.doPhase(peer, true)
        val shared = ka.generateSecret()
        return hkdf(shared, inviteIdBytes(inviteId), transcript(inviteId, aPubB64, bPubB64), 32)
    }

    /** 本次配对的会话文本：绑定邀请编号与双方临时公钥，防止消息被替换。 */
    fun transcript(inviteId: String, aPubB64: String, bPubB64: String): ByteArray =
        "LC3|v1|$inviteId|$aPubB64|$bPubB64".toByteArray(Charsets.UTF_8)

    /** 6 位数字配对码（两端应完全一致；中间人换钥匙会不一致）。 */
    fun verifyCode(key: ByteArray, inviteId: String, aPubB64: String, bPubB64: String): String {
        val mac = hmac(
            key,
            "code|$inviteId|$aPubB64|$bPubB64".toByteArray(Charsets.UTF_8)
        )
        val n = ((mac[0].toLong() and 0xFF) shl 24) or
            ((mac[1].toLong() and 0xFF) shl 16) or
            ((mac[2].toLong() and 0xFF) shl 8) or
            (mac[3].toLong() and 0xFF)
        return "%06d".format(n % 1_000_000L)
    }

    // ---------------- 加密信封 ----------------

    /** 扫码方 → 被扫方：HELLO（明文信封里带 B 的临时公钥，正文用会话密钥加密）。 */
    fun buildHello(
        inviteId: String,
        bPubB64: String,
        key: ByteArray,
        aad: ByteArray,
        payload: JSONObject
    ): ByteArray {
        val enc = b64(seal(key, aad, payload.toString().toByteArray(Charsets.UTF_8)))
        val env = JSONObject()
            .put("v", 1)
            .put("t", "hello")
            .put("inv", inviteId)
            .put("pub", b64(bPubB64.toByteArray(Charsets.UTF_8)))
            .put("enc", enc)
        return env.toString().toByteArray(Charsets.UTF_8)
    }

    /** 被扫方 → 扫码方：OK（同意配对后回传自己的当前资料）。 */
    fun buildOk(inviteId: String, key: ByteArray, aad: ByteArray, payload: JSONObject): ByteArray {
        val enc = b64(seal(key, aad, payload.toString().toByteArray(Charsets.UTF_8)))
        val env = JSONObject()
            .put("v", 1)
            .put("t", "ok")
            .put("inv", inviteId)
            .put("enc", enc)
        return env.toString().toByteArray(Charsets.UTF_8)
    }

    fun parseEnvelope(data: ByteArray): JSONObject? = try {
        JSONObject(String(data, Charsets.UTF_8))
    } catch (_: Exception) {
        null
    }

    /** 取出 HELLO 信封里扫码方的临时公钥（base64 的 SPKI）。 */
    fun helloPub(env: JSONObject): String? = try {
        String(unB64(env.optString("pub")), Charsets.UTF_8)
    } catch (_: Exception) {
        null
    }

    /** 验证明文信封类型/邀请编号，并用会话密钥解开正文。 */
    fun openPayload(key: ByteArray, aad: ByteArray, env: JSONObject, type: String, inviteId: String): JSONObject? {
        if (env.optString("t") != type) return null
        if (env.optString("inv") != inviteId) return null
        val enc = try {
            unB64(env.optString("enc"))
        } catch (_: Exception) {
            return null
        }
        val plain = open(key, aad, enc) ?: return null
        return try {
            JSONObject(String(plain, Charsets.UTF_8))
        } catch (_: Exception) {
            null
        }
    }

    // ---------------- 底层算法 ----------------

    fun seal(key: ByteArray, aad: ByteArray, plain: ByteArray): ByteArray {
        val iv = ByteArray(IV_LEN).also { rnd.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
        c.updateAAD(aad)
        val ct = c.doFinal(plain)
        return iv + ct
    }

    fun open(key: ByteArray, aad: ByteArray, data: ByteArray): ByteArray? {
        if (data.size <= IV_LEN + 4) return null
        return try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(key, "AES"),
                GCMParameterSpec(TAG_BITS, data, 0, IV_LEN)
            )
            c.updateAAD(aad)
            c.doFinal(data, IV_LEN, data.size - IV_LEN)
        } catch (_: Exception) {
            null
        }
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    /** RFC 5869 HKDF-SHA256。 */
    private fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, len: Int): ByteArray {
        val prk = hmac(if (salt.isEmpty()) ByteArray(32) else salt, ikm)
        val out = ByteArrayOutputStream()
        var t = ByteArray(0)
        var counter = 1
        while (out.size() < len) {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            mac.update(t)
            mac.update(info)
            mac.update(counter.toByte())
            t = mac.doFinal()
            out.write(t)
            counter++
        }
        return out.toByteArray().copyOf(len)
    }

    fun b64(data: ByteArray): String =
        Base64.encodeToString(data, Base64.URL_SAFE or Base64.NO_WRAP)

    fun unB64(text: String): ByteArray =
        Base64.decode(text, Base64.URL_SAFE or Base64.NO_WRAP)

    fun hex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) sb.append("%02x".format(b.toInt() and 0xFF))
        return sb.toString()
    }
}
