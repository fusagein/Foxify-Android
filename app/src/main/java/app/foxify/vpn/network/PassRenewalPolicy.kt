package app.foxify.vpn.network

import kotlin.math.min

/**
 * Determines Guardian JWT renewal timing and detects proxy HTTP 401 token rejection
 * in sanitized sing-box engine logs.
 */
object PassRenewalPolicy {

    fun delaySecondsUntilRenewal(expiresAtEpochSec: Long, nowEpochSec: Long): Long {
        if (expiresAtEpochSec <= 0L) return 360L
        // Renew 90 seconds before JWT expiry so active HTTP/2 streams rotate smoothly
        val raw = expiresAtEpochSec - nowEpochSec - 90L
        return raw.coerceIn(10L, 86_400L)
    }

    fun isProxyAuthRejectedLog(logLine: String): Boolean {
        return logLine.contains("outbound/http[proxy-out]", ignoreCase = true) &&
            logLine.contains("unexpected status: 401", ignoreCase = true)
    }

    fun isTunnelCollapseErrorLog(logLine: String): Boolean {
        val trimmed = logLine.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("DEBUG[", ignoreCase = true)) {
            return false
        }
        val lower = trimmed.lowercase()
        // Per-connection local TCP RST during TUN handshake (e.g. app/Happy-Eyeballs socket cancel)
        // is NOT a tunnel-wide HTTP/2 failure and must never trigger commandServer.resetNetwork().
        if (lower.contains("connection: report handshake success:") ||
            lower.contains("go: connection reset by peer")
        ) {
            return false
        }
        if (lower.contains("http2: client connection force closed via clientconn.close") ||
            lower.contains("client connection lost") ||
            lower.contains("received goaway")
        ) {
            return true
        }
        if (lower.contains("go: write tun") ||
            lower.contains("go: read tun") ||
            lower.contains("go: engine read") ||
            lower.contains("go: engine wait") ||
            lower.contains("go: send syn-ack")
        ) {
            return true
        }
        if (lower.contains("outbound/http[proxy-out]") &&
            (lower.contains("i/o timeout") ||
                lower.contains("broken pipe") ||
                lower.contains("connection reset"))
        ) {
            return true
        }
        if (lower.contains("connection upload handshake:") &&
            (lower.contains("eof") || lower.contains("timeout") || lower.contains("reset") || lower.contains("closed"))
        ) {
            return true
        }
        if (lower.contains("connection download closed:") &&
            (lower.contains("eof") || lower.contains("reset") || lower.contains("clientconn.close"))
        ) {
            return true
        }
        if (lower.contains("router: process dns packet") &&
            (lower.contains("clientconn.close") ||
                lower.contains("context deadline exceeded") ||
                lower.contains("i/o timeout") ||
                lower.contains("eof"))
        ) {
            return true
        }
        return false
    }

    fun isUpstreamGatewayErrorLog(logLine: String): Boolean {
        val trimmed = logLine.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("DEBUG[", ignoreCase = true)) {
            return false
        }
        val lower = trimmed.lowercase()
        return lower.contains("outbound/http[proxy-out]") &&
            (lower.contains("unexpected status: 502") ||
                lower.contains("unexpected status: 503") ||
                lower.contains("unexpected status: 504") ||
                lower.contains("stream error:"))
    }

    fun computeRetryBackoffSeconds(failureCount: Int, error: Throwable): Long {
        if (error is GuardianHttpException && error.statusCode == 429) {
            return (error.retryAfterSec ?: 60L).coerceIn(60L, 600L)
        }
        val expShift = (failureCount - 1).coerceIn(0, 4)
        return min(60L, 5L * (1L shl expShift))
    }
}
