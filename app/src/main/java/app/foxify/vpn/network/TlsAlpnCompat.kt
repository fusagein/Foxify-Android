package app.foxify.vpn.network

import android.os.Build
import androidx.annotation.RequiresApi
import java.nio.charset.StandardCharsets
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket

/**
 * API-safe TLS SNI + ALPN (`h2`) configuration and inspection across Android 7.0+ (API 24–35).
 *
 * `SSLParameters.setApplicationProtocols` and `SSLSocket.getApplicationProtocol` were only added
 * in Android 10 (API 29). On Android 7–9 (API 24–28), calling them directly throws
 * `NoSuchMethodError` (a `LinkageError`, which `catch (_: Exception)` does not catch).
 *
 * - API 29+: uses standard `SSLParameters.setApplicationProtocols` & `SSLSocket.getApplicationProtocol`
 *   isolated inside a `@RequiresApi(Build.VERSION_CODES.Q)` helper.
 * - API 24–28: uses Conscrypt's `setUseSessionTickets`, `setHostname`, `setAlpnProtocols`, and
 *   `getAlpnSelectedProtocol` via reflection (matching OkHttp's AndroidPlatform).
 */
internal object TlsAlpnCompat {

    data class AlpnReadResult(
        val protocol: String?,
        val supported: Boolean
    )

    fun encodeAlpnProtocolList(vararg protocols: String): ByteArray {
        val out = ArrayList<Byte>(16)
        for (proto in protocols) {
            val bytes = proto.toByteArray(StandardCharsets.UTF_8)
            require(bytes.isNotEmpty() && bytes.size <= 255) {
                "Invalid ALPN protocol length for '$proto'"
            }
            out.add(bytes.size.toByte())
            for (b in bytes) out.add(b)
        }
        return out.toByteArray()
    }

    fun configureTlsAndAlpnH2(ssl: SSLSocket, sniHost: String) {
        val params: SSLParameters = ssl.sslParameters
        runCatching {
            params.endpointIdentificationAlgorithm = "HTTPS"
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Api29TlsAlpn.setApplicationProtocols(params, arrayOf("h2"))
            ssl.sslParameters = params
        } else {
            ssl.sslParameters = params
            configureConscryptPreApi29(ssl, sniHost)
        }
    }

    fun readNegotiatedAlpn(ssl: SSLSocket): AlpnReadResult {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val proto = runCatching { Api29TlsAlpn.getApplicationProtocol(ssl) }
                .getOrNull()
                ?.takeIf { it.isNotEmpty() }
            return AlpnReadResult(protocol = proto, supported = true)
        }
        return readConscryptAlpnPreApi29(ssl)
    }

    private fun configureConscryptPreApi29(ssl: SSLSocket, sniHost: String) {
        val cls = ssl.javaClass
        runCatching {
            cls.getMethod("setUseSessionTickets", Boolean::class.javaPrimitiveType)
                .invoke(ssl, true)
        }
        runCatching {
            cls.getMethod("setHostname", String::class.java)
                .invoke(ssl, sniHost)
        }
        runCatching {
            val wireBytes = encodeAlpnProtocolList("h2")
            cls.getMethod("setAlpnProtocols", ByteArray::class.java)
                .invoke(ssl, wireBytes)
        }
    }

    private fun readConscryptAlpnPreApi29(ssl: SSLSocket): AlpnReadResult {
        val method = runCatching {
            ssl.javaClass.getMethod("getAlpnSelectedProtocol")
        }.getOrNull() ?: return AlpnReadResult(protocol = null, supported = false)

        val raw = runCatching { method.invoke(ssl) as? ByteArray }.getOrNull()
        val proto = raw?.takeIf { it.isNotEmpty() }?.let { String(it, StandardCharsets.UTF_8) }
        return AlpnReadResult(protocol = proto, supported = true)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private object Api29TlsAlpn {
        fun setApplicationProtocols(params: SSLParameters, protocols: Array<String>) {
            params.applicationProtocols = protocols
        }

        fun getApplicationProtocol(ssl: SSLSocket): String? {
            return ssl.applicationProtocol
        }
    }
}
