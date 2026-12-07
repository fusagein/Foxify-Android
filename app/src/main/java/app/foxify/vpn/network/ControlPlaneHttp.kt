package app.foxify.vpn.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.webkit.CookieManager
import app.foxify.vpn.vpn.DnsWireFallback
import okhttp3.ConnectionSpec
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import org.json.JSONObject
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Thread-safe in-memory CookieJar with Android WebView `CookieManager` bidirectional sync.
 * Ensures Fastly anti-bot clearance cookies (`_fs_*`, `blazefast`, etc.) persist across
 * FxA, OAuth, Guardian, and Browser WebView requests.
 */
class SimpleCookieJar : CookieJar {
    private val cookies = mutableListOf<Cookie>()

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val now = System.currentTimeMillis()
        for (cookie in cookies) {
            this.cookies.removeAll {
                it.name == cookie.name && it.domain == cookie.domain && it.path == cookie.path
            }
            if (cookie.expiresAt > now) {
                this.cookies.add(cookie)
            }
        }
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        cookies.removeAll { it.expiresAt <= now }
        return cookies
            .filter { it.matches(url) }
            .sortedByDescending { it.domain.length }
            .distinctBy { it.name }
    }

    @Synchronized
    fun snapshotAll(): List<Cookie> {
        val now = System.currentTimeMillis()
        cookies.removeAll { it.expiresAt <= now }
        return cookies.toList()
    }

    @Synchronized
    fun clear() {
        cookies.clear()
    }

    fun syncToWebView(targetCookies: List<Cookie> = snapshotAll()) {
        val manager = runCatching { CookieManager.getInstance() }.getOrNull() ?: return
        for (cookie in targetCookies) {
            val host = cookie.domain.trimStart('.')
            if (host.isEmpty()) continue
            val urlStr = "https://$host"
            val cookieHeader = buildString {
                append(cookie.name).append('=').append(cookie.value)
                append("; Domain=").append(cookie.domain)
                append("; Path=").append(cookie.path)
                if (cookie.secure) append("; Secure")
                if (cookie.httpOnly) append("; HttpOnly")
            }
            runCatching { manager.setCookie(urlStr, cookieHeader) }
        }
        runCatching { manager.flush() }
    }

    fun importFromWebView(urls: List<String>) {
        val manager = runCatching { CookieManager.getInstance() }.getOrNull() ?: return
        runCatching { manager.flush() }
        val expiry = System.currentTimeMillis() + TimeUnit.HOURS.toMillis(6)
        for (rawUrl in urls) {
            val httpUrl = rawUrl.toHttpUrlOrNull() ?: continue
            val rawCookieHeader = runCatching { manager.getCookie(rawUrl) }.getOrNull().orEmpty()
            if (rawCookieHeader.isBlank()) continue
            val parsedList = mutableListOf<Cookie>()
            for (part in rawCookieHeader.split(';')) {
                val eq = part.indexOf('=')
                if (eq <= 0) continue
                val name = part.substring(0, eq).trim()
                val value = part.substring(eq + 1).trim()
                if (name.isEmpty()) continue
                val rootDomain = when {
                    httpUrl.host.endsWith("firefox.com") -> "firefox.com"
                    httpUrl.host.endsWith("mozilla.org") -> "mozilla.org"
                    else -> httpUrl.host
                }
                runCatching {
                    Cookie.Builder()
                        .name(name)
                        .value(value)
                        .domain(rootDomain)
                        .path("/")
                        .secure()
                        .expiresAt(expiry)
                        .build()
                }.getOrNull()?.let { parsedList.add(it) }
            }
            if (parsedList.isNotEmpty()) {
                saveFromResponse(httpUrl, parsedList)
            }
        }
    }
}

/**
 * IPv4-first DNS resolver with a short per-host pin window (60s).
 * Prevents Happy-Eyeballs IPv4/IPv6 flip-flops on dual-stack LTE carriers between
 * Fastly challenge solving and immediate API replay (Fastly binds clearance cookies to client IP).
 */
class PinnedSessionDns(
    private val ttlMs: Long = 60_000L,
    private val systemLookup: (String) -> List<InetAddress> = { host ->
        InetAddress.getAllByName(host).toList()
    }
) : Dns {
    private data class Entry(val addresses: List<InetAddress>, val cachedAtMs: Long)

    private val cache = ConcurrentHashMap<String, Entry>()

    override fun lookup(hostname: String): List<InetAddress> {
        val key = hostname.trim().lowercase()
        val now = System.currentTimeMillis()
        val existing = cache[key]
        if (existing != null && (now - existing.cachedAtMs) < ttlMs && existing.addresses.isNotEmpty()) {
            return existing.addresses
        }
        val ordered = orderPreferIpv4(systemLookup(hostname))
        if (ordered.isNotEmpty()) {
            cache[key] = Entry(ordered, now)
        }
        return ordered
    }

    fun invalidate(hostname: String? = null) {
        if (hostname == null) {
            cache.clear()
        } else {
            cache.remove(hostname.trim().lowercase())
        }
    }

    companion object {
        internal fun orderPreferIpv4(addrs: List<InetAddress>): List<InetAddress> {
            val v4 = addrs.filterIsInstance<Inet4Address>()
            val v6 = addrs.filterIsInstance<Inet6Address>()
            val other = addrs.filter { it !is Inet4Address && it !is Inet6Address }
            return v4 + v6 + other
        }
    }
}

/**
 * Control-plane HTTP & socket provider for Mozilla FxA, Guardian, Remote Settings,
 * TCP latency probes, and Diagnostics.
 *
 * IMPORTANT ANDROID NETWORKING INVARIANT:
 * Never call `android.net.Network.bindSocket()` / `network.socketFactory` / `network.getAllByName()`.
 * On real Android devices (especially when another VPN, Dual-SIM data slice, or OEM firewall rule is
 * active during initial Mozilla sign-in), `netd` rejects explicit `netId` binding from unprivileged apps
 * with `SocketException: Binding socket to network <netId> failed: EPERM (Operation not permitted)`.
 */
class ControlPlaneHttp(context: Context) {

    companion object {
        private val ANDROID_RELEASE: String =
            runCatching { Build.VERSION.RELEASE?.trim()?.takeIf { it.isNotEmpty() } }
                .getOrNull() ?: "15"

        val USER_AGENT = "MozillaVPN/2.24.0 (sys:android $ANDROID_RELEASE)"
        val BROWSER_USER_AGENT =
            "Mozilla/5.0 (Android $ANDROID_RELEASE; Mobile; rv:145.0) Gecko/145.0 Firefox/145.0"

        // Diverse Fastly MASQUE Anycast IPs in 23.235.42.0/24 used as supplemental candidates
        // for p.m1.fastly-masque.net when ISP/DoH returns <=1 or throttled IPs.
        // Every candidate must pass TLS hostname verification + ALPN h2 before use.
        private val FASTLY_MASQUE_ANYCAST_IPS = listOf(
            "23.235.42.5",
            "23.235.42.17",
            "23.235.42.31",
            "23.235.42.45",
            "23.235.42.61",
            "23.235.42.79",
            "23.235.42.93",
            "23.235.42.107",
            "23.235.42.121",
            "23.235.42.137",
            "23.235.42.151",
            "23.235.42.167"
        )
    }

    val appContext: Context = context.applicationContext
    val cookieJar = SimpleCookieJar()
    val pinnedDns = PinnedSessionDns()

    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    @Volatile
    var vpnSocketProtector: ((Socket) -> Unit)? = null

    /**
     * Read-only inspection of the current non-Foxify physical network for interface monitoring
     * and diagnostics metadata (never used for `bindSocket`).
     */
    fun findPhysicalNetworkForMetadata(): Network? {
        return try {
            val active = connectivityManager.activeNetwork
            if (active != null) {
                val caps = connectivityManager.getNetworkCapabilities(active)
                if (caps != null &&
                    !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                ) {
                    return active
                }
            }
            var fallbackCandidate: Network? = null
            @Suppress("DEPRECATION")
            for (net in connectivityManager.allNetworks) {
                val caps = connectivityManager.getNetworkCapabilities(net) ?: continue
                if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                ) {
                    if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                        return net
                    }
                    if (fallbackCandidate == null) {
                        fallbackCandidate = net
                    }
                }
            }
            fallbackCandidate
        } catch (_: Exception) {
            null
        }
    }

    fun resolveControlHost(hostname: String): List<InetAddress> =
        pinnedDns.lookup(hostname)

    private val probeExecutor = Executors.newFixedThreadPool(6)

    /**
     * Probes TCP + TLS 1.3 + SNI + ALPN `h2` handshake RTT (in ms) directly against [ip].
     * Returns `-1L` if TCP, TLS, certificate verification, or ALPN `h2` fails.
     */
    fun probeEdgeIpTlsH2Ms(
        ip: String,
        sniHost: String,
        port: Int,
        timeoutMs: Int = 1800
    ): Long {
        return try {
            val startNs = System.nanoTime()
            createControlSocket().use { rawSocket ->
                rawSocket.connect(InetSocketAddress(ip, port), timeoutMs)
                rawSocket.soTimeout = timeoutMs
                val sslFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
                (sslFactory.createSocket(rawSocket, sniHost, port, true) as SSLSocket).use { ssl ->
                    val params: SSLParameters = ssl.sslParameters
                    params.applicationProtocols = arrayOf("h2")
                    params.endpointIdentificationAlgorithm = "HTTPS"
                    ssl.sslParameters = params
                    ssl.startHandshake()

                    val verifier = HttpsURLConnection.getDefaultHostnameVerifier()
                    if (!verifier.verify(sniHost, ssl.session)) {
                        return -1L
                    }
                    if (ssl.applicationProtocol != "h2") {
                        return -1L
                    }
                    ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                }
            }
        } catch (_: Exception) {
            -1L
        }
    }

    /**
     * Resolves a Mozilla edge hostname via BOTH clean DoH (1.1.1.1 / 8.8.8.8) and system DNS,
     * probes candidate IPs concurrently with real TLS+ALPN `h2` handshakes (filtering out
     * ISP-poisoned, throttled, or DPI-blocked Anycast IPs), and returns the fastest verified IPs.
     *
     * If all candidates fail TLS (e.g. unfragmented ClientHello DPI block), falls back to the
     * clean DoH-resolved public IPs so `sing-box` TLS fragmentation can take over.
     */
    fun resolveEdgeHostPreconnect(
        hostname: String,
        includeIpv6: Boolean,
        port: Int = 2499,
        excludedIps: Set<String> = emptySet()
    ): List<String> {
        val trimmed = hostname.trim()
        if (trimmed.isEmpty()) return emptyList()

        if (isIpLiteral(trimmed)) {
            return listOf(trimmed)
        }

        val dohAddrs = resolvePublicAddressesViaDoh(trimmed, includeIpv6 = includeIpv6)
            .filter { includeIpv6 || it is Inet4Address }
        val systemAddrs = try {
            InetAddress.getAllByName(trimmed)
                .filter { DnsWireFallback.isValidPublicAddress(it) }
                .filter { includeIpv6 || it is Inet4Address }
        } catch (_: Exception) {
            emptyList()
        }

        // Prefer DoH-resolved IPs first so poisoned/throttled ISP DNS entries are never trusted blindly
        val dnsMerged = (sortAndFormatIps(dohAddrs) + sortAndFormatIps(systemAddrs)).distinct()
        val filteredDns = dnsMerged.filterNot { it in excludedIps }.ifEmpty { dnsMerged }

        val candidatesToProbe = LinkedHashSet<String>()
        candidatesToProbe.addAll(filteredDns)
        if (trimmed.equals("p.m1.fastly-masque.net", ignoreCase = true) && candidatesToProbe.size < 8) {
            for (anycastIp in FASTLY_MASQUE_ANYCAST_IPS) {
                if (anycastIp !in excludedIps) {
                    candidatesToProbe.add(anycastIp)
                }
                if (candidatesToProbe.size >= 8) break
            }
        }

        val probeList = candidatesToProbe.take(8)
        if (probeList.isEmpty()) return emptyList()

        val futures: List<Future<Pair<String, Long>>> = probeList.map { ip ->
            probeExecutor.submit<Pair<String, Long>> {
                ip to probeEdgeIpTlsH2Ms(ip = ip, sniHost = trimmed, port = port, timeoutMs = 1800)
            }
        }

        val verified = futures.mapNotNull { fut ->
            try {
                val (ip, rtt) = fut.get(2500, TimeUnit.MILLISECONDS)
                if (rtt > 0L) ip to rtt else null
            } catch (_: Exception) {
                null
            }
        }.sortedBy { it.second }.map { it.first }

        if (verified.isNotEmpty()) {
            return verified.take(2)
        }

        // All TLS probes failed (possibly unfragmented ClientHello DPI): return genuine DNS/DoH IPs
        // so sing-box + TLS Fragmentation retry still receives valid edge addresses.
        return filteredDns
    }

    /**
     * Measures real TLS+ALPN `h2` handshake RTT (with TCP fallback only when needed) for server ranking.
     */
    fun measureBestEdgeTlsH2Ms(
        hostname: String,
        port: Int,
        includeIpv6: Boolean = false,
        timeoutMs: Int = 1800
    ): Long {
        val ips = if (isIpLiteral(hostname)) {
            listOf(hostname)
        } else {
            val sysIps = try {
                sortAndFormatIps(
                    InetAddress.getAllByName(hostname)
                        .filter { DnsWireFallback.isValidPublicAddress(it) }
                        .filter { includeIpv6 || it is Inet4Address }
                )
            } catch (_: Exception) {
                emptyList()
            }
            val dohIps = if (sysIps.size < 2) {
                sortAndFormatIps(
                    resolvePublicAddressesViaDoh(hostname, includeIpv6 = includeIpv6)
                        .filter { includeIpv6 || it is Inet4Address }
                )
            } else {
                emptyList()
            }
            (dohIps + sysIps).distinct().take(3)
        }
        if (ips.isEmpty()) return -1L

        var best = Long.MAX_VALUE
        for (ip in ips) {
            val rtt = probeEdgeIpTlsH2Ms(ip = ip, sniHost = hostname, port = port, timeoutMs = timeoutMs)
            if (rtt in 1L until best) {
                best = rtt
            }
        }
        if (best < Long.MAX_VALUE) return best

        // If TLS is DPI-blocked before fragmentation, fall back to raw TCP RTT so server list isn't all -1
        for (ip in ips) {
            try {
                createControlSocket().use { socket ->
                    val startNs = System.nanoTime()
                    socket.connect(InetSocketAddress(ip, port), timeoutMs)
                    return ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                }
            } catch (_: Exception) {
            }
        }
        return -1L
    }

    fun resolvePublicAddressesViaDoh(hostname: String, includeIpv6: Boolean = true): List<InetAddress> {
        val trimmed = hostname.trim().trimEnd('.')
        if (trimmed.isEmpty()) return emptyList()

        val collected = LinkedHashMap<String, InetAddress>()
        val queryTypes = if (includeIpv6) listOf("A", "AAAA") else listOf("A")
        val dohEndpoints = listOf(
            "https://8.8.8.8/resolve",
            "https://1.1.1.1/dns-query"
        )

        val dohClient = client.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .build()

        for (endpoint in dohEndpoints) {
            var gotAnyFromEndpoint = false
            for (qtype in queryTypes) {
                try {
                    val url = endpoint.toHttpUrl().newBuilder()
                        .addQueryParameter("name", trimmed)
                        .addQueryParameter("type", qtype)
                        .build()
                    val req = Request.Builder()
                        .url(url)
                        .header("Accept", "application/dns-json")
                        .get()
                        .build()
                    dohClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@use
                        val body = resp.body?.string().orEmpty()
                        if (body.isEmpty()) return@use
                        val json = JSONObject(body)
                        val answers = json.optJSONArray("Answer") ?: return@use
                        for (i in 0 until answers.length()) {
                            val ans = answers.optJSONObject(i) ?: continue
                            val type = ans.optInt("type", 0)
                            if (type != 1 && type != 28) continue
                            val data = ans.optString("data", "").trim()
                            if (data.isEmpty()) continue
                            try {
                                val parsed = InetAddress.getByName(data)
                                if (DnsWireFallback.isValidPublicAddress(parsed)) {
                                    collected.putIfAbsent(parsed.hostAddress.orEmpty(), parsed)
                                    gotAnyFromEndpoint = true
                                }
                            } catch (_: Exception) {
                            }
                        }
                    }
                } catch (_: Exception) {
                }
            }
            if (gotAnyFromEndpoint) {
                break
            }
        }
        return collected.values.toList()
    }

    private fun sortAndFormatIps(addrs: List<InetAddress>): List<String> {
        val v4 = addrs.filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }.distinct()
        val v6 = addrs.filterIsInstance<Inet6Address>().mapNotNull {
            it.hostAddress?.substringBefore('%')
        }.distinct()
        return v4 + v6
    }

    private fun isIpLiteral(host: String): Boolean {
        if (host.contains(':')) return true
        val parts = host.split('.')
        if (parts.size != 4) return false
        return parts.all { it.toIntOrNull()?.let { n -> n in 0..255 } == true }
    }

    fun createControlSocket(): Socket {
        val socket = Socket()
        vpnSocketProtector?.let { protectFn ->
            runCatching { protectFn(socket) }
        }
        return socket
    }

    private val protectedSocketFactory = object : SocketFactory() {
        override fun createSocket(): Socket = createControlSocket()

        override fun createSocket(host: String, port: Int): Socket =
            createControlSocket().apply { connect(InetSocketAddress(host, port)) }

        override fun createSocket(
            host: String,
            port: Int,
            localHost: InetAddress,
            localPort: Int
        ): Socket = createControlSocket().apply {
            bind(InetSocketAddress(localHost, localPort))
            connect(InetSocketAddress(host, port))
        }

        override fun createSocket(host: InetAddress, port: Int): Socket =
            createControlSocket().apply { connect(InetSocketAddress(host, port)) }

        override fun createSocket(
            address: InetAddress,
            port: Int,
            localAddress: InetAddress,
            localPort: Int
        ): Socket = createControlSocket().apply {
            bind(InetSocketAddress(localAddress, localPort))
            connect(InetSocketAddress(address, port))
        }
    }

    val client: OkHttpClient = OkHttpClient.Builder()
        .socketFactory(protectedSocketFactory)
        .dns(pinnedDns)
        .cookieJar(cookieJar)
        .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
        .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS, ConnectionSpec.COMPATIBLE_TLS))
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()
}
