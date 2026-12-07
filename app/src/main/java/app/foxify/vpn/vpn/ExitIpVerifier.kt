package app.foxify.vpn.vpn

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Authenticator
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

/**
 * End-to-end tunnel liveness verifier over the authenticated `127.0.0.1` loopback port
 * so `EdgeFallback` confirms real HTTP/2 CONNECT tunnel forwarding before reporting `CONNECTED`.
 */
class ExitIpVerifier {

    data class VerificationResult(
        val ok: Boolean,
        val detail: String
    )

    private fun buildLoopbackTunnelClient(port: Int, password: String, timeoutSec: Long): OkHttpClient {
        val proxyAuth = Authenticator { _, response ->
            if (response.request.header("Proxy-Authorization") != null) {
                null
            } else {
                val cred = Credentials.basic("foxify-probe", password)
                response.request.newBuilder()
                    .header("Proxy-Authorization", cred)
                    .build()
            }
        }
        return OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", port)))
            .proxyAuthenticator(proxyAuth)
            .connectTimeout(timeoutSec, TimeUnit.SECONDS)
            .readTimeout(timeoutSec, TimeUnit.SECONDS)
            .writeTimeout(timeoutSec, TimeUnit.SECONDS)
            .followRedirects(false)
            .build()
    }

    /**
     * Verifies that the active `sing-box` HTTP/2 CONNECT tunnel actually forwards traffic
     * by completing a minimal HTTPS connectivity check through the tunnel.
     */
    suspend fun verifyTunnelConnectivity(
        loopbackPort: Int,
        loopbackPassword: String,
        timeoutSec: Long = 8L
    ): VerificationResult = withContext(Dispatchers.IO) {
        if (loopbackPort !in 1024..65535 || loopbackPassword.isBlank()) {
            return@withContext VerificationResult(false, "Invalid loopback probe configuration")
        }
        val tunnelClient = buildLoopbackTunnelClient(loopbackPort, loopbackPassword, timeoutSec = timeoutSec.coerceIn(3L, 15L))
        val probeUrls = listOf(
            "https://cp.cloudflare.com/cdn-cgi/trace",
            "https://detectportal.firefox.com/canonical.html",
            "https://1.1.1.1/cdn-cgi/trace",
            "https://cp.cloudflare.com/generate_204",
            "https://connectivitycheck.gstatic.com/generate_204"
        )
        val failures = mutableListOf<String>()
        try {
            for (url in probeUrls) {
                try {
                    val startMs = System.currentTimeMillis()
                    val req = Request.Builder()
                        .url(url)
                        .header("User-Agent", "FoxifyConnectivityProbe/1.0")
                        .get()
                        .build()
                    tunnelClient.newCall(req).execute().use { resp ->
                        val bodyBytes = runCatching { resp.body?.bytes() }.getOrNull()
                        val elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                        if (resp.code in 200..299 && bodyBytes != null) {
                            return@withContext VerificationResult(
                                true,
                                "$url -> HTTP ${resp.code} (${bodyBytes.size}B in ${elapsedMs}ms)"
                            )
                        }
                        failures.add("${hostOf(url)}=HTTP ${resp.code}")
                    }
                } catch (e: Exception) {
                    val msg = e.message?.take(120).orEmpty()
                    failures.add("${hostOf(url)}=${e.javaClass.simpleName}${if (msg.isNotEmpty()) ": $msg" else ""}")
                }
            }
            VerificationResult(
                ok = false,
                detail = failures.joinToString("; ").ifBlank { "All probes failed" }
            )
        } finally {
            runCatching { tunnelClient.connectionPool.evictAll() }
            runCatching { tunnelClient.dispatcher.executorService.shutdown() }
        }
    }

    private fun hostOf(url: String): String =
        url.removePrefix("https://").substringBefore('/')
}
