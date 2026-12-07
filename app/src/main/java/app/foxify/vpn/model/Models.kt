package app.foxify.vpn.model

import kotlinx.serialization.Serializable

@Serializable
enum class AppLanguage(val code: String, val isRtl: Boolean) {
    EN("en", false),
    FA("fa", true)
}

@Serializable
enum class VpnConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    DISCONNECTING,
    ERROR
}

@Serializable
enum class DnsPreset(val id: String) {
    CLOUDFLARE("cloudflare"),
    GOOGLE("google"),
    QUAD9("quad9"),
    SYSTEM("system"),
    CUSTOM_DOH("custom")
}

@Serializable
enum class IpMode(val id: String, val dnsStrategy: String) {
    DUAL_STACK("dual_stack", ""),
    PREFER_IPV4("prefer_ipv4", "prefer_ipv4"),
    PREFER_IPV6("prefer_ipv6", "prefer_ipv6"),
    IPV4_ONLY("ipv4_only", "ipv4_only"),
    IPV6_ONLY("ipv6_only", "ipv6_only");

    val hasIpv4: Boolean get() = this != IPV6_ONLY
    val hasIpv6: Boolean get() = this != IPV4_ONLY
}

@Serializable
enum class ServerSortMode {
    PING,
    NAME
}

@Serializable
enum class StatsPeriod {
    DAY,
    WEEK,
    MONTH
}

@Serializable
data class VpnProtocolEntry(
    val name: String,
    val host: String = "",
    val port: Int = 0
)

@Serializable
data class VpnServerNode(
    val hostname: String,
    val port: Int,
    val weight: Int = 100,
    val quarantined: Boolean = false,
    val protocols: List<VpnProtocolEntry> = emptyList()
) {
    fun resolveConnectTarget(): Pair<String, Int>? {
        for (p in protocols) {
            if (p.name.equals("connect", ignoreCase = true)) {
                val h = p.host.ifBlank { hostname }.trim()
                val pt = if (p.port in 1..65535) p.port else port
                if (h.isNotEmpty() && pt in 1..65535) return h to pt
            }
        }
        if (protocols.isEmpty() && hostname.isNotBlank() && port in 1..65535) {
            return hostname.trim() to port
        }
        return null
    }
}

@Serializable
data class VpnCity(
    val code: String,
    val name: String,
    val servers: List<VpnServerNode> = emptyList()
) {
    val usableServers: List<VpnServerNode>
        get() = servers.filter { !it.quarantined && it.resolveConnectTarget() != null }
}

@Serializable
data class VpnCountry(
    val code: String,
    val name: String,
    val cities: List<VpnCity> = emptyList()
) {
    val isRecommended: Boolean
        get() = code.equals("REC", ignoreCase = true)

    val usableServerCount: Int
        get() = cities.sumOf { it.usableServers.size }
}

data class ProxyCandidate(
    val host: String,
    val port: Int,
    val countryCode: String,
    val countryName: String,
    val cityCode: String,
    val cityName: String,
    val latencyMs: Long = -1L
) {
    val locationId: String
        get() = if (cityCode.isBlank()) countryCode else "$countryCode/$cityCode"
}

@Serializable
data class FoxifySettings(
    val language: AppLanguage = AppLanguage.EN,
    val languageExplicitlySet: Boolean = false,
    val selectedLocationId: String = "auto",
    val favoriteLocationIds: Set<String> = emptySet(),
    val connectOnAppLaunch: Boolean = false,
    val tryAlternateServers: Boolean = true,
    val bypassLan: Boolean = true,
    val ipMode: IpMode = IpMode.DUAL_STACK,
    val mtu: Int = 1400,
    val dnsPreset: DnsPreset = DnsPreset.CLOUDFLARE,
    val customDohUrl: String = "https://cloudflare-dns.com/dns-query",
    val tlsFragmentEnabled: Boolean = false,
    val serverSortMode: ServerSortMode = ServerSortMode.PING
)

@Serializable
data class AccountSession(
    val email: String,
    val uid: String,
    val accessToken: String,
    val refreshToken: String,
    val expiresAtEpochSec: Long,
    val oauthClientId: String = "5882386c6d801776"
)

@Serializable
data class ProxyPass(
    val token: String,
    val expiresAtEpochSec: Long
)

@Serializable
data class GuardianEntitlement(
    val fetchedAtEpochMs: Long,
    val hasPassAccess: Boolean,
    val limitedBandwidth: Boolean = false,
    val hasQuotaField: Boolean = false,
    val maxBytes: Long = 0L,
    val quotaRemainingBytes: Long = 0L,
    val statusNote: String = ""
)

@Serializable
enum class LogLevel {
    INFO,
    SUCCESS,
    WARN,
    ERROR
}

@Serializable
data class ActivityLogEntry(
    val id: Long,
    val timestampEpochMs: Long,
    val level: LogLevel,
    val category: String,
    val message: String
)

data class TrafficSnapshot(
    val state: VpnConnectionState = VpnConnectionState.DISCONNECTED,
    val connectedSinceEpochMs: Long = 0L,
    val activeCandidate: ProxyCandidate? = null,
    val uplinkBps: Long = -1L,
    val downlinkBps: Long = -1L,
    val sessionUplinkBytes: Long = 0L,
    val sessionDownlinkBytes: Long = 0L,
    val lastError: String? = null,
    val verificationUrl: String? = null
)

data class DiagnosticStepResult(
    val id: String,
    val titleEn: String,
    val titleFa: String,
    val passed: Boolean,
    val durationMs: Long,
    val detail: String
)

data class UsageBarPoint(
    val labelEn: String,
    val labelFa: String,
    val bytes: Long,
    val isCurrent: Boolean = false
)

data class UsageSummary(
    val todayBytes: Long = 0L,
    val weekBytes: Long = 0L,
    val monthBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val dayBars: List<UsageBarPoint> = emptyList(),
    val weekBars: List<UsageBarPoint> = emptyList(),
    val monthBars: List<UsageBarPoint> = emptyList()
)
