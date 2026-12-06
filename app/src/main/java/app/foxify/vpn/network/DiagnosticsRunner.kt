package app.foxify.vpn.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import app.foxify.vpn.model.DiagnosticStepResult
import app.foxify.vpn.model.ProxyCandidate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.net.InetSocketAddress
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Runs real control-plane and edge transport checks without calling `Network.bindSocket()`
 * (avoiding Android `netd` EPERM errors).
 */
class DiagnosticsRunner(
    context: Context,
    private val controlHttp: ControlPlaneHttp,
    private val directoryRepo: ServerDirectoryRepository
) {
    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    suspend fun runAll(selectedLocationId: String): List<DiagnosticStepResult> =
        withContext(Dispatchers.IO) {
            val results = mutableListOf<DiagnosticStepResult>()

            // 1. Active network check
            val t1 = System.currentTimeMillis()
            val net = controlHttp.findPhysicalNetworkForMetadata()
            val caps = net?.let { runCatching { connectivityManager.getNetworkCapabilities(it) }.getOrNull() }
            if (net != null && caps != null) {
                val transport = when {
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Cellular"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
                    else -> "Active"
                }
                val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                results.add(
                    DiagnosticStepResult(
                        id = "physical_net",
                        titleEn = "Active Network",
                        titleFa = "شبکه فعال",
                        passed = true,
                        durationMs = (System.currentTimeMillis() - t1).coerceAtLeast(1L),
                        detail = "$transport · Validated: $validated"
                    )
                )
            } else {
                results.add(
                    DiagnosticStepResult(
                        id = "physical_net",
                        titleEn = "Active Network",
                        titleFa = "شبکه فعال",
                        passed = false,
                        durationMs = (System.currentTimeMillis() - t1).coerceAtLeast(1L),
                        detail = "No active internet connection"
                    )
                )
            }

            // 2. DNS resolution check
            val t2 = System.currentTimeMillis()
            try {
                val addrs = controlHttp.resolveControlHost("vpn.mozilla.org")
                results.add(
                    DiagnosticStepResult(
                        id = "dns_resolve",
                        titleEn = "Mozilla DNS",
                        titleFa = "تست DNS موزیلا",
                        passed = addrs.isNotEmpty(),
                        durationMs = (System.currentTimeMillis() - t2).coerceAtLeast(1L),
                        detail = "vpn.mozilla.org (${addrs.size})"
                    )
                )
            } catch (e: Exception) {
                results.add(
                    DiagnosticStepResult(
                        id = "dns_resolve",
                        titleEn = "Mozilla DNS",
                        titleFa = "تست DNS موزیلا",
                        passed = false,
                        durationMs = (System.currentTimeMillis() - t2).coerceAtLeast(1L),
                        detail = e.message ?: "DNS failed"
                    )
                )
            }

            // 3. Mozilla FxA HTTPS reachability
            val t3 = System.currentTimeMillis()
            try {
                val req = Request.Builder()
                    .url("https://api.accounts.firefox.com/__heartbeat__")
                    .header("User-Agent", ControlPlaneHttp.USER_AGENT)
                    .get()
                    .build()
                controlHttp.client.newCall(req).execute().use { resp ->
                    val ok = resp.code in 200..299
                    results.add(
                        DiagnosticStepResult(
                            id = "fxa_https",
                            titleEn = "Mozilla Accounts TLS",
                            titleFa = "ارتباط حساب موزیلا",
                            passed = ok,
                            durationMs = (System.currentTimeMillis() - t3).coerceAtLeast(1L),
                            detail = "HTTP ${resp.code} (${resp.protocol})"
                        )
                    )
                }
            } catch (e: Exception) {
                results.add(
                    DiagnosticStepResult(
                        id = "fxa_https",
                        titleEn = "Mozilla Accounts TLS",
                        titleFa = "ارتباط حساب موزیلا",
                        passed = false,
                        durationMs = (System.currentTimeMillis() - t3).coerceAtLeast(1L),
                        detail = e.message ?: "HTTPS check failed"
                    )
                )
            }

            // 4. Mozilla Remote Settings Server Directory
            val t4 = System.currentTimeMillis()
            val dirResult = directoryRepo.refreshDirectory()
            dirResult.fold(
                onSuccess = { list ->
                    val totalNodes = list.sumOf { it.usableServerCount }
                    results.add(
                        DiagnosticStepResult(
                            id = "remote_settings",
                            titleEn = "Server Directory",
                            titleFa = "فهرست سرورها",
                            passed = list.isNotEmpty(),
                            durationMs = (System.currentTimeMillis() - t4).coerceAtLeast(1L),
                            detail = "${list.size} regions · $totalNodes nodes"
                        )
                    )
                },
                onFailure = { err ->
                    results.add(
                        DiagnosticStepResult(
                            id = "remote_settings",
                            titleEn = "Server Directory",
                            titleFa = "فهرست سرورها",
                            passed = false,
                            durationMs = (System.currentTimeMillis() - t4).coerceAtLeast(1L),
                            detail = err.message ?: "Directory fetch failed"
                        )
                    )
                }
            )

            // 5. Edge TLS 1.3 + ALPN h2 handshake on selected location
            val t5 = System.currentTimeMillis()
            val candidate: ProxyCandidate? = try {
                directoryRepo.pickRankedCandidates(selectedLocationId).firstOrNull()
            } catch (_: Exception) {
                null
            }
            if (candidate == null) {
                results.add(
                    DiagnosticStepResult(
                        id = "edge_h2_tls",
                        titleEn = "Edge TLS + ALPN h2",
                        titleFa = "تست TLS و ALPN سرور",
                        passed = false,
                        durationMs = (System.currentTimeMillis() - t5).coerceAtLeast(1L),
                        detail = "No candidate endpoint"
                    )
                )
            } else {
                try {
                    val info = verifyEdgeTlsAndAlpnH2(candidate.host, candidate.port)
                    results.add(
                        DiagnosticStepResult(
                            id = "edge_h2_tls",
                            titleEn = "Edge TLS + ALPN h2",
                            titleFa = "تست TLS و ALPN سرور",
                            passed = true,
                            durationMs = (System.currentTimeMillis() - t5).coerceAtLeast(1L),
                            detail = "${candidate.host}:${candidate.port} · $info"
                        )
                    )
                } catch (e: Exception) {
                    results.add(
                        DiagnosticStepResult(
                            id = "edge_h2_tls",
                            titleEn = "Edge TLS + ALPN h2",
                            titleFa = "تست TLS و ALPN سرور",
                            passed = false,
                            durationMs = (System.currentTimeMillis() - t5).coerceAtLeast(1L),
                            detail = "${candidate.host}:${candidate.port} · ${e.message ?: "TLS failed"}"
                        )
                    )
                }
            }

            results
        }

    private fun verifyEdgeTlsAndAlpnH2(host: String, port: Int): String {
        val addr = controlHttp.resolveControlHost(host).firstOrNull()
            ?: throw IllegalStateException("Cannot resolve $host")
        controlHttp.createControlSocket().use { rawSocket ->
            rawSocket.connect(InetSocketAddress(addr, port), 5000)
            rawSocket.soTimeout = 5000
            val sslFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
            (sslFactory.createSocket(rawSocket, host, port, true) as SSLSocket).use { ssl ->
                val params: SSLParameters = ssl.sslParameters
                params.applicationProtocols = arrayOf("h2")
                params.endpointIdentificationAlgorithm = "HTTPS"
                ssl.sslParameters = params
                ssl.startHandshake()

                val verifier = HttpsURLConnection.getDefaultHostnameVerifier()
                if (!verifier.verify(host, ssl.session)) {
                    throw SecurityException("Hostname verification failed for $host")
                }
                val alpn = ssl.applicationProtocol.orEmpty()
                if (alpn != "h2") {
                    throw IllegalStateException("Expected ALPN h2, got ${alpn.ifEmpty { "none" }}")
                }
                return "${ssl.session.protocol} · ALPN=$alpn"
            }
        }
    }
}
