package app.foxify.vpn.security

/**
 * Scrubs bearer tokens, JWTs, FxA hex tokens, JSON secret values, passwords,
 * and email addresses before any string enters Activity logs or exported diagnostics.
 */
object LogSanitizer {

    private val bearerRegex = Regex(
        pattern = """(?i)((?:Proxy-)?Authorization\s*[:=]\s*(?:Bearer|Hawk)\s+)[^\s",}]+"""
    )

    private val jwtRegex = Regex(
        pattern = """eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}"""
    )

    private val jsonSecretFieldRegex = Regex(
        pattern = """(?i)("(?:access_token|refresh_token|sessionToken|keyFetchToken|unwrapBKey|authPW|password|token|code_verifier|secret)"\s*:\s*")([^"]*)(")"""
    )

    private val longHexRegex = Regex(
        pattern = """\b[0-9a-fA-F]{32,128}\b"""
    )

    private val emailRegex = Regex(
        pattern = """\b([A-Za-z0-9._%+-])([A-Za-z0-9._%+-]*)(@[A-Za-z0-9.-]+\.[A-Za-z]{2,})\b"""
    )

    fun sanitize(raw: String): String {
        if (raw.isEmpty()) return raw
        var out = raw
        out = bearerRegex.replace(out) { "${it.groupValues[1]}[REDACTED]" }
        out = jwtRegex.replace(out, "[REDACTED_JWT]")
        out = jsonSecretFieldRegex.replace(out) { "${it.groupValues[1]}[REDACTED]${it.groupValues[3]}" }
        out = longHexRegex.replace(out, "[REDACTED_HEX]")
        out = emailRegex.replace(out) { "${it.groupValues[1]}***${it.groupValues[3]}" }
        return out
    }

    fun maskEmail(email: String): String {
        val trimmed = email.trim()
        val at = trimmed.indexOf('@')
        if (at <= 0) return trimmed
        val first = trimmed.first()
        val domain = trimmed.substring(at)
        return "$first***$domain"
    }
}
