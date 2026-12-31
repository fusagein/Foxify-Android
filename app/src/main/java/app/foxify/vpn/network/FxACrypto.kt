package app.foxify.vpn.network

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.min

/**
 * Pure JVM/Kotlin implementation of Mozilla Firefox Accounts (`onepw`) cryptography:
 * - PBKDF2-HMAC-SHA256 (`quickStretch`) + RFC 5869 HKDF-SHA256 (`authPW`, `sessionToken`)
 * - Hawk HTTP authentication header (`hawk.1.header` + `hawk.1.payload`)
 * - RFC 7636 OAuth 2.0 PKCE (`S256`)
 * - Safe JWT `exp` claim extraction
 */
object FxACrypto {

    private const val PICL_NAMESPACE = "identity.mozilla.com/picl/v1/"
    private val secureRandom = SecureRandom()
    private val json = Json { ignoreUnknownKeys = true }

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        // SecretKeySpec rejects zero-length keys on some JVMs; RFC 2104 pads keys with 0x00
        val effectiveKey = if (key.isEmpty()) ByteArray(32) else key
        mac.init(SecretKeySpec(effectiveKey, "HmacSHA256"))
        return mac.doFinal(data)
    }

    fun sha256(data: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(data)

    fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: String, length: Int): ByteArray {
        val effectiveSalt = if (salt.isEmpty()) ByteArray(32) else salt
        val prk = hmacSha256(effectiveSalt, ikm)
        val infoBytes = info.toByteArray(StandardCharsets.UTF_8)
        val output = ByteArray(length)
        var prev = ByteArray(0)
        var pos = 0
        var counter = 1
        while (pos < length) {
            val blockInput = ByteArray(prev.size + infoBytes.size + 1)
            System.arraycopy(prev, 0, blockInput, 0, prev.size)
            System.arraycopy(infoBytes, 0, blockInput, prev.size, infoBytes.size)
            blockInput[blockInput.lastIndex] = counter.toByte()
            prev = hmacSha256(prk, blockInput)
            val copyLen = min(prev.size, length - pos)
            System.arraycopy(prev, 0, output, pos, copyLen)
            pos += copyLen
            counter++
        }
        return output
    }

    fun deriveAuthPwHex(email: String, password: String): String {
        val normalizedEmail = email.trim().lowercase(Locale.ROOT)
        val salt = (PICL_NAMESPACE + "quickStretch:" + normalizedEmail)
            .toByteArray(StandardCharsets.UTF_8)
        val spec = PBEKeySpec(password.toCharArray(), salt, 1000, 32 * 8)
        val stretched = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
        val authPw = hkdfSha256(stretched, ByteArray(32), PICL_NAMESPACE + "authPW", 32)
        return toHexLower(authPw)
    }

    data class HawkSessionCredentials(
        val tokenIdHex: String,
        val reqHmacKey: ByteArray
    )

    fun deriveHawkSessionCredentials(sessionTokenHex: String): HawkSessionCredentials {
        val raw = fromHex(sessionTokenHex.trim())
        val expanded = hkdfSha256(raw, ByteArray(32), PICL_NAMESPACE + "sessionToken", 64)
        val idHex = toHexLower(expanded.copyOfRange(0, 32))
        val key = expanded.copyOfRange(32, 64)
        return HawkSessionCredentials(idHex, key)
    }

    fun buildHawkAuthorizationHeader(
        method: String,
        rawUrl: String,
        tokenIdHex: String,
        reqHmacKey: ByteArray,
        jsonPayloadUtf8: ByteArray?,
        timestampEpochSec: Long = System.currentTimeMillis() / 1000L,
        nonceOverride: String? = null
    ): String {
        val uri = URI(rawUrl)
        val nonce = nonceOverride ?: run {
            val nonceBytes = ByteArray(6).also { secureRandom.nextBytes(it) }
            base64UrlNoPad(nonceBytes)
        }

        val payloadHash = if (jsonPayloadUtf8 != null && jsonPayloadUtf8.isNotEmpty()) {
            val prefix = "hawk.1.payload\napplication/json\n".toByteArray(StandardCharsets.UTF_8)
            val material = ByteArray(prefix.size + jsonPayloadUtf8.size + 1)
            System.arraycopy(prefix, 0, material, 0, prefix.size)
            System.arraycopy(jsonPayloadUtf8, 0, material, prefix.size, jsonPayloadUtf8.size)
            material[material.lastIndex] = '\n'.code.toByte()
            base64StandardEncode(sha256(material))
        } else {
            ""
        }

        val rawPath = uri.rawPath.ifEmpty { "/" }
        val resource = if (!uri.rawQuery.isNullOrEmpty()) "$rawPath?${uri.rawQuery}" else rawPath
        val port = when {
            uri.port > 0 -> uri.port.toString()
            uri.scheme.equals("https", ignoreCase = true) -> "443"
            else -> "80"
        }
        val normalized = buildString {
            append("hawk.1.header\n")
            append(timestampEpochSec).append('\n')
            append(nonce).append('\n')
            append(method.uppercase(Locale.ROOT)).append('\n')
            append(resource).append('\n')
            append(uri.host.lowercase(Locale.ROOT)).append('\n')
            append(port).append('\n')
            append(payloadHash).append('\n')
            append('\n')
        }
        val mac = base64StandardEncode(
            hmacSha256(reqHmacKey, normalized.toByteArray(StandardCharsets.UTF_8))
        )
        return if (payloadHash.isNotEmpty()) {
            """Hawk id="$tokenIdHex", ts="$timestampEpochSec", nonce="$nonce", mac="$mac", hash="$payloadHash""""
        } else {
            """Hawk id="$tokenIdHex", ts="$timestampEpochSec", nonce="$nonce", mac="$mac""""
        }
    }

    data class PkcePair(val verifier: String, val challenge: String, val state: String)

    fun generatePkcePair(): PkcePair {
        val verifierBytes = ByteArray(32).also { secureRandom.nextBytes(it) }
        val stateBytes = ByteArray(16).also { secureRandom.nextBytes(it) }
        val verifier = base64UrlNoPad(verifierBytes)
        val challenge = base64UrlNoPad(sha256(verifier.toByteArray(StandardCharsets.UTF_8)))
        val state = base64UrlNoPad(stateBytes)
        return PkcePair(verifier = verifier, challenge = challenge, state = state)
    }

    fun extractJwtExpiryEpochSec(jwt: String): Long {
        return try {
            val parts = jwt.trim().split('.')
            if (parts.size < 2) return 0L
            val payloadBytes = base64UrlDecode(parts[1])
            val obj = json.parseToJsonElement(String(payloadBytes, StandardCharsets.UTF_8)).jsonObject
            obj["exp"]?.jsonPrimitive?.longOrNull ?: 0L
        } catch (_: Exception) {
            0L
        }
    }

    fun base64UrlNoPad(bytes: ByteArray): String =
        encodeBase64(bytes, urlSafe = true, padded = false)

    fun base64StandardEncode(bytes: ByteArray): String =
        encodeBase64(bytes, urlSafe = false, padded = true)

    fun base64UrlDecode(input: String): ByteArray {
        val clean = input.trim().trimEnd('=')
        if (clean.isEmpty()) return ByteArray(0)
        val out = ByteArray((clean.length * 3) / 4)
        var outIdx = 0
        var buf = 0
        var bits = 0
        for (ch in clean) {
            val v = when (ch) {
                in 'A'..'Z' -> ch.code - 'A'.code
                in 'a'..'z' -> ch.code - 'a'.code + 26
                in '0'..'9' -> ch.code - '0'.code + 52
                '-', '+' -> 62
                '_', '/' -> 63
                else -> throw IllegalArgumentException("Invalid Base64 character: '$ch'")
            }
            buf = (buf shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out[outIdx++] = ((buf ushr bits) and 0xFF).toByte()
            }
        }
        return if (outIdx == out.size) out else out.copyOf(outIdx)
    }

    private fun encodeBase64(bytes: ByteArray, urlSafe: Boolean, padded: Boolean): String {
        if (bytes.isEmpty()) return ""
        val alphabet = if (urlSafe) {
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        } else {
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        }
        val sb = StringBuilder(((bytes.size + 2) / 3) * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val hasB1 = i + 1 < bytes.size
            val hasB2 = i + 2 < bytes.size
            val b1 = if (hasB1) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (hasB2) bytes[i + 2].toInt() and 0xFF else 0

            val triple = (b0 shl 16) or (b1 shl 8) or b2
            sb.append(alphabet[(triple ushr 18) and 0x3F])
            sb.append(alphabet[(triple ushr 12) and 0x3F])
            if (hasB1) {
                sb.append(alphabet[(triple ushr 6) and 0x3F])
            } else if (padded) {
                sb.append('=')
            }
            if (hasB2) {
                sb.append(alphabet[triple and 0x3F])
            } else if (padded) {
                sb.append('=')
            }
            i += 3
        }
        return sb.toString()
    }

    fun toHexLower(bytes: ByteArray): String {
        val chars = CharArray(bytes.size * 2)
        val hex = "0123456789abcdef"
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            chars[i * 2] = hex[v ushr 4]
            chars[i * 2 + 1] = hex[v and 0x0F]
        }
        return String(chars)
    }

    fun fromHex(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "Invalid hex token length" }
        return ByteArray(hex.length / 2) { idx ->
            val hi = Character.digit(hex[idx * 2], 16)
            val lo = Character.digit(hex[idx * 2 + 1], 16)
            require(hi >= 0 && lo >= 0) { "Invalid hex character" }
            ((hi shl 4) or lo).toByte()
        }
    }
}
