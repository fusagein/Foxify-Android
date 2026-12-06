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
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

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

    /**
     * Resolves a Mozilla edge hostname to verified public IP addresses before opening the TUN,
     * falling back to clean DoH JSON resolvers (1.1.1.1 / 8.8.8.8) if the local ISP DNS
     * returns NXDOMAIN, empty answers, or poisoned private/bogon IPs.
     */
    fun resolveEdgeHostPreconnect(hostname: String, includeIpv6: Boolean): List<String> {
        val trimmed = hostname.trim()
        if (trimmed.isEmpty()) return emptyList()

        if (isIpLiteral(trimmed)) {
            return listOf(trimmed)
        }

        val systemAddrs = try {
            InetAddress.getAllByName(trimmed)
                .filter { DnsWireFallback.isValidPublicAddress(it) }
                .filter { includeIpv6 || it is Inet4Address }
        } catch (_: Exception) {
            emptyList()
        }
        if (systemAddrs.isNotEmpty()) {
            return sortAndFormatIps(systemAddrs)
        }

        val dohAddrs = resolvePublicAddressesViaDoh(trimmed, includeIpv6 = includeIpv6)
        return sortAndFormatIps(dohAddrs)
    }

    fun resolvePublicAddressesViaDoh(hostname: String, includeIpv6: Boolean = true): List<InetAddress> {
        val trimmed = hostname.trim().trimEnd('.')
        if (trimmed.isEmpty()) return emptyList()

        val collected = LinkedHashMap<String, InetAddress>()
        val queryTypes = if (includeIpv6) listOf("A", "AAAA") else listOf("A")
        val dohEndpoints = listOf(
            "https://1.1.1.1/dns-query",
            "https://8.8.8.8/resolve"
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
