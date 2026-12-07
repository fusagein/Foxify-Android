package app.foxify.vpn.network

import app.foxify.vpn.data.FoxifyStore
import app.foxify.vpn.model.GuardianEntitlement
import app.foxify.vpn.model.LogLevel
import app.foxify.vpn.model.ProxyPass
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

class GuardianAuthException(message: String) : Exception(message)

class GuardianHttpException(
    message: String,
    val statusCode: Int,
    val retryAfterSec: Long? = null
) : Exception(message)

/**
 * Exchanges a Mozilla FxA OAuth access token for a short-lived Firefox Built-in VPN (FPN)
 * HTTP/2 CONNECT JWT pass from Mozilla Guardian (`https://vpn.mozilla.org`), with automatic
 * Fastly anti-bot challenge solving (HTTP 406).
 */
class GuardianClient(
    private val fxaClient: FirefoxAccountsClient,
    private val store: FoxifyStore,
    private val controlHttp: ControlPlaneHttp,
    private val fastlySolver: FastlyChallengeSolver = FastlyChallengeSolver(controlHttp)
) {
    companion object {
        private const val ENDPOINT = "https://vpn.mozilla.org"
        private const val MAX_CHALLENGE_ATTEMPTS = 3
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }

    private class TokenRejectedInternal : Exception()

    private val json = Json { ignoreUnknownKeys = true }

    suspend fun obtainProxyPass(): ProxyPass = withContext(Dispatchers.IO) {
        var accessToken = fxaClient.getValidAccessToken(forceRefresh = false)
        val pass = try {
            requestTokenOnce(accessToken)
        } catch (_: TokenRejectedInternal) {
            accessToken = fxaClient.getValidAccessToken(forceRefresh = true)
            try {
                requestTokenOnce(accessToken)
            } catch (_: TokenRejectedInternal) {
                activateFpn(accessToken)
                try {
                    requestTokenOnce(accessToken)
                } catch (_: TokenRejectedInternal) {
                    throw GuardianAuthException(
                        "Mozilla Guardian rejected this account for Firefox Built-in VPN (HTTP 401/403). Verify account eligibility or region."
                    )
                }
            }
        }
        store.saveProxyPass(pass)
        pass
    }

    suspend fun refreshEntitlementStatus(): GuardianEntitlement = withContext(Dispatchers.IO) {
        val accessToken = fxaClient.getValidAccessToken(forceRefresh = false)
        var passGranted = false
        var statusNote = ""
        try {
            obtainProxyPass()
            passGranted = true
        } catch (e: Exception) {
            statusNote = e.message.orEmpty()
        }

        val (statusCode, raw, _) = executeGuardianCall("GET", "$ENDPOINT/api/v1/fpn/status", accessToken)
        val ent = if (statusCode != 200 || raw.isBlank()) {
            GuardianEntitlement(
                fetchedAtEpochMs = System.currentTimeMillis(),
                hasPassAccess = passGranted,
                hasQuotaField = false,
                statusNote = statusNote.ifBlank { "Status HTTP $statusCode" }
            )
        } else {
            val root = json.parseToJsonElement(raw).jsonObject
            val maxBytes = root["max_bytes"]?.jsonPrimitive?.longOrNull ?: 0L
            val remainingBytes = root["quota_remaining"]?.jsonPrimitive?.longOrNull ?: 0L
            val limited = root["limited_bandwidth"]?.jsonPrimitive?.booleanOrNull ?: false
            GuardianEntitlement(
                fetchedAtEpochMs = System.currentTimeMillis(),
                hasPassAccess = passGranted || (maxBytes > 0L),
                limitedBandwidth = limited,
                hasQuotaField = maxBytes > 0L || remainingBytes > 0L,
                maxBytes = maxBytes,
                quotaRemainingBytes = remainingBytes,
                statusNote = statusNote
            )
        }
        store.saveEntitlement(ent)
        ent
    }

    private suspend fun requestTokenOnce(accessToken: String): ProxyPass {
        val (code, raw, headers) = executeGuardianCall("GET", "$ENDPOINT/api/v1/fpn/token", accessToken)
        if (code == 401 || code == 403) {
            throw TokenRejectedInternal()
        }
        if (code == 429) {
            val quotaRem = headers["X-Quota-Remaining"]?.toLongOrNull()
                ?: headers["Quota-Remaining"]?.toLongOrNull()
            val retryAfter = headers["Retry-After"]?.trim()?.toLongOrNull()
            val msg = if (quotaRem == 0L) {
                "Firefox Built-in VPN data allowance exhausted or rate-limited (HTTP 429)."
            } else {
                "Mozilla Guardian rate-limited pass issuance (HTTP 429)."
            }
            throw GuardianHttpException(msg, 429, retryAfter)
        }
        if (code != 200) {
            throw GuardianHttpException("Guardian pass request failed (HTTP $code).", code)
        }

        val root = json.parseToJsonElement(raw).jsonObject
        val jwt = root["token"]?.jsonPrimitive?.takeIf { it.isString }?.content.orEmpty()
        if (jwt.isBlank()) {
            throw IllegalStateException("Guardian returned an empty proxy pass token.")
        }
        var expiresSec = root["expires_at"]?.jsonPrimitive?.longOrNull ?: 0L
        if (expiresSec > 100_000_000_000L) {
            expiresSec /= 1000L
        }
        val jwtExp = FxACrypto.extractJwtExpiryEpochSec(jwt)
        if (jwtExp > 0L) {
            expiresSec = jwtExp
        }
        if (expiresSec <= 0L) {
            expiresSec = (System.currentTimeMillis() / 1000L) + 3600L
        }
        return ProxyPass(token = jwt, expiresAtEpochSec = expiresSec)
    }

    private suspend fun activateFpn(accessToken: String) {
        val (code, _, _) = executeGuardianCall("POST", "$ENDPOINT/api/v1/fpn/activate", accessToken)
        if (code == 401 || code == 403) {
            throw GuardianAuthException("Mozilla Guardian activation rejected (HTTP $code).")
        }
        if (code != 200) {
            throw GuardianHttpException("Mozilla Guardian activation failed (HTTP $code).", code)
        }
    }

    private suspend fun executeGuardianCall(
        method: String,
        url: String,
        bearerToken: String
    ): Triple<Int, String, Map<String, String>> {
        val host = url.toHttpUrl().host
        val webHeaders = mapOf(
            "Accept" to "application/json",
            "Cache-Control" to "max-age=0",
            "Authorization" to "Bearer $bearerToken"
        )

        if (fastlySolver.shouldPreferWebView(host)) {
            val wvDirect = fastlySolver.executeViaWebViewFetch(
                method = method,
                url = url,
                jsonBody = if (method == "POST") "" else null,
                headers = webHeaders
            )
            if (wvDirect != null && wvDirect.statusCode > 0 &&
                wvDirect.statusCode != 406 && !FastlyChallengeSolver.isChallengePage(wvDirect.body)
            ) {
                return Triple(wvDirect.statusCode, wvDirect.body, emptyMap())
            }
        }

        var attempt = 0
        var sawInteractiveError: InteractiveVerificationRequiredException? = null
        while (attempt < MAX_CHALLENGE_ATTEMPTS) {
            attempt++
            val req = buildGuardianRequest(method, url, bearerToken)
            val resp = controlHttp.client.newCall(req).execute()
            val code: Int
            val raw: String
            val headerMap: Map<String, String>
            resp.use {
                code = it.code
                raw = it.body?.string().orEmpty()
                headerMap = mapOf(
                    "X-Quota-Remaining" to (it.header("X-Quota-Remaining") ?: ""),
                    "Quota-Remaining" to (it.header("Quota-Remaining") ?: ""),
                    "Retry-After" to (it.header("Retry-After") ?: "")
                )
            }

            val isChallenged = code == 406 || FastlyChallengeSolver.isChallengePage(raw)
            if (!isChallenged) {
                return Triple(code, raw, headerMap)
            }

            if (attempt == 1) {
                store.appendLog(
                    LogLevel.INFO,
                    "GUARDIAN",
                    "Solving Mozilla Fastly verification challenge…"
                )
                try {
                    fastlySolver.solveAndInstall(
                        challengedBody = raw,
                        challengedUrl = url,
                        preferredUserAgent = ControlPlaneHttp.USER_AGENT
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (interactive: InteractiveVerificationRequiredException) {
                    sawInteractiveError = interactive
                    break
                } catch (_: Exception) {
                    // Immediately fall through to Chromium WebView fetch bridge below
                    break
                }
            } else {
                break
            }
        }

        // Chromium WebView same-origin fetch() fallback for Guardian API
        store.appendLog(
            LogLevel.INFO,
            "GUARDIAN",
            "Retrying Guardian request via Chromium WebView session…"
        )
        val wvRes = fastlySolver.executeViaWebViewFetch(
            method = method,
            url = url,
            jsonBody = if (method == "POST") "" else null,
            headers = webHeaders
        )
        if (wvRes != null && wvRes.statusCode > 0 &&
            wvRes.statusCode != 406 && !FastlyChallengeSolver.isChallengePage(wvRes.body)
        ) {
            return Triple(wvRes.statusCode, wvRes.body, emptyMap())
        }

        if (sawInteractiveError != null) {
            throw sawInteractiveError
        }
        throw InteractiveVerificationRequiredException(
            challengeUrl = FastlyChallengeSolver.warmupUrlForHost(host),
            message = "Mozilla bot protection requested interactive verification"
        )
    }

    private fun buildGuardianRequest(method: String, url: String, bearerToken: String): Request {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", ControlPlaneHttp.USER_AGENT)
            .header("Accept", "application/json")
            .header("Accept-Encoding", "identity")
            .header("Cache-Control", "max-age=0")
            .header("Authorization", "Bearer $bearerToken")
        if (method == "POST") {
            builder.header("Content-Type", "application/json")
            builder.post("".toRequestBody(JSON_MEDIA))
        } else {
            builder.get()
        }
        return builder.build()
    }
}
