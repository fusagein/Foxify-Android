package app.foxify.vpn.network

import app.foxify.vpn.data.FoxifyStore
import app.foxify.vpn.model.AccountSession
import app.foxify.vpn.model.LogLevel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

sealed interface FxALoginOutcome {
    data class Authorized(val session: AccountSession) : FxALoginOutcome
    data class NeedsEmailCode(val email: String) : FxALoginOutcome
    data class NeedsTotpCode(val email: String) : FxALoginOutcome
}

class AccountSessionExpiredException(message: String) : Exception(message)

class FxAApiException(
    message: String,
    val httpStatus: Int,
    val errno: Int = 0
) : Exception(message)

/**
 * Real Mozilla Firefox Accounts (`api.accounts.firefox.com/v1` + `oauth.accounts.firefox.com/v1`)
 * client supporting:
 * - Browser / Google SSO via Firefox for Android public OAuth client (`a2270f727f45f648`)
 *   with HTTPS redirect (`https://accounts.firefox.com/oauth/success/a2270f727f45f648`) and PKCE S256
 * - Direct email + password (`onepw` stretch), email 2FA, and TOTP 2FA with automatic sibling-host
 *   (`api.accounts.firefox.com` <-> `oauth.accounts.firefox.com`) failover
 * - Hawk `/v1/oauth/authorization` -> RFC 6749 form-encoded `/v1/token` exchange (with legacy
 *   `/v1/oauth/token` fallback), automatic Fastly challenge bypass, and `client_id`-matched refresh.
 */
class FirefoxAccountsClient(
    private val store: FoxifyStore,
    private val controlHttp: ControlPlaneHttp,
    private val fastlySolver: FastlyChallengeSolver = FastlyChallengeSolver(controlHttp)
) {
    companion object {
        const val CLIENT_ID = "5882386c6d801776"
        const val OAUTH_CLIENT_ID = "a2270f727f45f648"
        const val OAUTH_REDIRECT_URI =
            "https://accounts.firefox.com/oauth/success/$OAUTH_CLIENT_ID"
        const val SCOPE = "profile https://identity.mozilla.com/apps/vpn"

        fun buildBrowserAuthUrl(pkce: FxACrypto.PkcePair): String =
            "https://accounts.firefox.com/authorization".toHttpUrl().newBuilder()
                .addQueryParameter("client_id", OAUTH_CLIENT_ID)
                .addQueryParameter("scope", SCOPE)
                .addQueryParameter("response_type", "code")
                .addQueryParameter("redirect_uri", OAUTH_REDIRECT_URI)
                .addQueryParameter("state", pkce.state)
                .addQueryParameter("code_challenge", pkce.challenge)
                .addQueryParameter("code_challenge_method", "S256")
                .addQueryParameter("access_type", "offline")
                .build()
                .toString()

        private const val LOGIN_URL = "https://api.accounts.firefox.com/v1/account/login?keys=false"
        private const val OAUTH_LOGIN_URL = "https://oauth.accounts.firefox.com/v1/account/login?keys=false"
        private const val VERIFY_EMAIL_URL = "https://api.accounts.firefox.com/v1/session/verify_code"
        private const val RESEND_EMAIL_URL = "https://api.accounts.firefox.com/v1/session/resend_code"
        private const val VERIFY_TOTP_URL = "https://api.accounts.firefox.com/v1/session/verify/totp"
        private const val RECOVERY_STATUS_URL = "https://api.accounts.firefox.com/v1/recovery_email/status"
        private const val PROFILE_URL = "https://api.accounts.firefox.com/v1/account/profile"
        private const val OAUTH_PROFILE_URL = "https://profile.accounts.firefox.com/v1/profile"
        private const val AUTHORIZATION_URL = "https://api.accounts.firefox.com/v1/oauth/authorization"
        private const val OAUTH_AUTHORIZATION_URL = "https://oauth.accounts.firefox.com/v1/oauth/authorization"
        private const val TOKEN_URL = "https://oauth.accounts.firefox.com/v1/token"
        private const val API_TOKEN_URL = "https://api.accounts.firefox.com/v1/token"
        private const val LEGACY_OAUTH_TOKEN_URL = "https://api.accounts.firefox.com/v1/oauth/token"
        private const val OAUTH_LEGACY_OAUTH_TOKEN_URL = "https://oauth.accounts.firefox.com/v1/oauth/token"
        private const val SESSION_DESTROY_URL = "https://api.accounts.firefox.com/v1/session/destroy"
        private const val OAUTH_DESTROY_URL = "https://api.accounts.firefox.com/v1/oauth/destroy"

        private const val MAX_CHALLENGE_ATTEMPTS = 2
        private val SESSION_TOKEN_REGEX = Regex("^[0-9a-f]{64}$")
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val FORM_MEDIA = "application/x-www-form-urlencoded; charset=utf-8".toMediaType()
    }

    private data class PendingLogin(
        val sessionTokenHex: String,
        val uid: String,
        val email: String
    )

    private data class OAuthTokens(
        val accessToken: String,
        val refreshToken: String,
        val expiresInSec: Long,
        val clientId: String
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val refreshMutex = Mutex()
    private val pendingLock = Any()
    private var pendingLogin: PendingLogin? = null
    @Volatile
    private var authEpoch: Int = 0

    suspend fun startLogin(rawEmail: String, password: String): FxALoginOutcome =
        withContext(Dispatchers.IO) {
            val email = rawEmail.trim().lowercase(Locale.ROOT)
            require(email.isNotEmpty() && email.contains("@")) {
                "Enter a valid Mozilla account email address."
            }
            require(password.isNotEmpty()) {
                "Enter your Mozilla account password."
            }

            val authPw = FxACrypto.deriveAuthPwHex(email, password)
            val bodyWithMethod = buildJsonObject {
                put("email", email)
                put("authPW", authPw)
                put("verificationMethod", "email-2fa")
            }.toString()

            val responseObj = try {
                executeJson("POST", LOGIN_URL, bodyWithMethod, fallbackUrl = OAUTH_LOGIN_URL)
            } catch (ex: FxAApiException) {
                when {
                    ex.errno == 107 -> {
                        val fallbackBody = buildJsonObject {
                            put("email", email)
                            put("authPW", authPw)
                        }.toString()
                        executeJson("POST", LOGIN_URL, fallbackBody, fallbackUrl = OAUTH_LOGIN_URL)
                    }
                    ex.errno == 104 || ex.errno == 138 -> {
                        throw IllegalStateException("This Mozilla account email is not confirmed yet. Confirm it in your inbox and retry.")
                    }
                    ex.errno == 102 || ex.errno == 103 || ex.errno == 127 || ex.httpStatus in listOf(400, 401) -> {
                        throw IllegalArgumentException("Incorrect Mozilla account email or password.")
                    }
                    else -> throw ex
                }
            }

            val sessionToken = responseObj.str("sessionToken")
            if (sessionToken.isEmpty()) {
                throw IllegalStateException("Mozilla Accounts did not return a session token.")
            }
            val uid = responseObj.str("uid")
            synchronized(pendingLock) {
                pendingLogin = PendingLogin(sessionTokenHex = sessionToken, uid = uid, email = email)
            }

            val verified = responseObj["verified"]?.jsonPrimitive?.booleanOrNull == true
            if (!verified) {
                val method = responseObj.str("verificationMethod").lowercase(Locale.ROOT)
                return@withContext if (method.contains("totp")) {
                    FxALoginOutcome.NeedsTotpCode(email)
                } else {
                    FxALoginOutcome.NeedsEmailCode(email)
                }
            }

            val session = completePendingLogin()
            FxALoginOutcome.Authorized(session)
        }

    /**
     * Completes sign-in from the in-app Chromium WebView OAuth flow (`a2270f727f45f648` ->
     * `https://accounts.firefox.com/oauth/success/a2270f727f45f648?code=...&state=...`).
     * Supports Google/Apple SSO ("Continue with Gmail"), passwordless email code, and standard Mozilla sign-in.
     */
    suspend fun completeBrowserOAuthCode(
        code: String,
        returnedState: String,
        expectedState: String,
        codeVerifier: String,
        hintEmail: String = ""
    ): AccountSession = withContext(Dispatchers.IO) {
        val cleanCode = code.trim()
        require(cleanCode.isNotEmpty()) {
            "Sign-in page did not provide an authorization code."
        }
        require(returnedState.isBlank() || returnedState == expectedState) {
            "Mozilla OAuth state mismatch. Please try signing in again."
        }

        controlHttp.cookieJar.importFromWebView(
            listOf(
                "https://accounts.firefox.com/",
                "https://api.accounts.firefox.com/",
                "https://oauth.accounts.firefox.com/",
                "https://profile.accounts.firefox.com/"
            )
        )

        val tokens = exchangeTokenForm(
            params = linkedMapOf(
                "client_id" to OAUTH_CLIENT_ID,
                "grant_type" to "authorization_code",
                "code" to cleanCode,
                "code_verifier" to codeVerifier,
                "redirect_uri" to OAUTH_REDIRECT_URI
            ),
            clientId = OAUTH_CLIENT_ID
        )

        var resolvedEmail = hintEmail.trim().lowercase(Locale.ROOT)
        var resolvedUid = ""
        val profileObj = runCatching {
            executeJson(
                method = "GET",
                url = OAUTH_PROFILE_URL,
                jsonBody = null,
                bearerToken = tokens.accessToken
            )
        }.getOrNull()
        if (profileObj != null) {
            if (resolvedEmail.isBlank()) {
                resolvedEmail = profileObj.str("email").trim().lowercase(Locale.ROOT)
            }
            resolvedUid = profileObj.str("uid")
        }

        val nowSec = System.currentTimeMillis() / 1000L
        val session = AccountSession(
            email = resolvedEmail.ifBlank { "google-mozilla-account" },
            uid = resolvedUid,
            accessToken = tokens.accessToken,
            refreshToken = tokens.refreshToken,
            expiresAtEpochSec = nowSec + (if (tokens.expiresInSec > 0) tokens.expiresInSec else 86_400L),
            oauthClientId = tokens.clientId
        )
        store.saveAccountSession(session)
        synchronized(pendingLock) { pendingLogin = null }
        session
    }

    /**
     * Completes sign-in from an explicit sessionToken (`WebChannel` fallback),
     * verifies session status, exchanges for OAuth tokens, and persists the session.
     */
    suspend fun completeBrowserLogin(rawSessionToken: String, hintEmail: String = ""): AccountSession =
        withContext(Dispatchers.IO) {
            val cleanToken = rawSessionToken.trim().replace(Regex("[\\s\"]"), "").lowercase(Locale.ROOT)
            require(SESSION_TOKEN_REGEX.matches(cleanToken)) {
                "Sign-in page did not provide a valid Mozilla session token."
            }

            controlHttp.cookieJar.importFromWebView(
                listOf(
                    "https://accounts.firefox.com/",
                    "https://api.accounts.firefox.com/",
                    "https://oauth.accounts.firefox.com/"
                )
            )

            val creds = FxACrypto.deriveHawkSessionCredentials(cleanToken)

            var verified = false
            var resolvedEmail = hintEmail.trim().lowercase(Locale.ROOT)
            var resolvedUid = ""
            for (attempt in 0 until 20) {
                val statusObj = runCatching {
                    executeJson(
                        method = "GET",
                        url = RECOVERY_STATUS_URL,
                        jsonBody = null,
                        hawkCreds = creds
                    )
                }.getOrNull()
                if (statusObj != null) {
                    if (resolvedEmail.isBlank()) {
                        resolvedEmail = statusObj.str("email").trim().lowercase(Locale.ROOT)
                    }
                    if (statusObj["verified"]?.jsonPrimitive?.booleanOrNull == true) {
                        verified = true
                        break
                    }
                }
                delay(1500L)
            }
            if (!verified) {
                val profileObj = runCatching {
                    executeJson(
                        method = "GET",
                        url = PROFILE_URL,
                        jsonBody = null,
                        hawkCreds = creds
                    )
                }.getOrNull()
                if (profileObj != null) {
                    if (resolvedEmail.isBlank()) resolvedEmail = profileObj.str("email").trim().lowercase(Locale.ROOT)
                    resolvedUid = profileObj.str("uid")
                }
            }

            val tokens = obtainOAuthTokens(creds)
            destroySessionBestEffort(creds)

            val nowSec = System.currentTimeMillis() / 1000L
            val session = AccountSession(
                email = resolvedEmail.ifBlank { "mozilla-account" },
                uid = resolvedUid,
                accessToken = tokens.accessToken,
                refreshToken = tokens.refreshToken,
                expiresAtEpochSec = nowSec + (if (tokens.expiresInSec > 0) tokens.expiresInSec else 86_400L),
                oauthClientId = tokens.clientId
            )
            store.saveAccountSession(session)
            synchronized(pendingLock) { pendingLogin = null }
            session
        }

    suspend fun verifyEmailCode(code: String): AccountSession = withContext(Dispatchers.IO) {
        verifyCodeInternal(code = code, isTotp = false)
    }

    suspend fun verifyTotpCode(code: String): AccountSession = withContext(Dispatchers.IO) {
        verifyCodeInternal(code = code, isTotp = true)
    }

    suspend fun resendEmailCode() = withContext(Dispatchers.IO) {
        val pending = synchronized(pendingLock) { pendingLogin }
            ?: throw IllegalStateException("No active sign-in session. Start sign-in again.")
        val creds = FxACrypto.deriveHawkSessionCredentials(pending.sessionTokenHex)
        executeJson("POST", RESEND_EMAIL_URL, "{}", hawkCreds = creds)
    }

    private suspend fun verifyCodeInternal(code: String, isTotp: Boolean): AccountSession {
        val trimmed = code.trim()
        require(trimmed.isNotEmpty()) { "Enter the verification code." }
        val pending = synchronized(pendingLock) { pendingLogin }
            ?: throw IllegalStateException("No active sign-in session. Start sign-in again.")
        val creds = FxACrypto.deriveHawkSessionCredentials(pending.sessionTokenHex)

        val payload = if (isTotp) {
            buildJsonObject {
                put("code", trimmed)
                put("service", "sync")
            }.toString()
        } else {
            buildJsonObject {
                put("code", trimmed)
            }.toString()
        }
        val url = if (isTotp) VERIFY_TOTP_URL else VERIFY_EMAIL_URL
        try {
            val res = executeJson("POST", url, payload, hawkCreds = creds)
            if (isTotp) {
                val success = res["success"]?.jsonPrimitive?.booleanOrNull
                if (success == false) {
                    throw IllegalArgumentException("Invalid authenticator (TOTP) code.")
                }
            }
        } catch (ex: FxAApiException) {
            throw IllegalArgumentException("Verification code rejected: ${ex.message}")
        }
        return completePendingLogin()
    }

    private suspend fun completePendingLogin(): AccountSession {
        val pending = synchronized(pendingLock) { pendingLogin }
            ?: throw IllegalStateException("No pending Mozilla sign-in found.")
        val creds = FxACrypto.deriveHawkSessionCredentials(pending.sessionTokenHex)
        val tokens = obtainOAuthTokens(creds)
        destroySessionBestEffort(creds)

        val nowSec = System.currentTimeMillis() / 1000L
        val session = AccountSession(
            email = pending.email,
            uid = pending.uid,
            accessToken = tokens.accessToken,
            refreshToken = tokens.refreshToken,
            expiresAtEpochSec = nowSec + (if (tokens.expiresInSec > 0) tokens.expiresInSec else 86_400L),
            oauthClientId = tokens.clientId
        )
        store.saveAccountSession(session)
        synchronized(pendingLock) {
            pendingLogin = null
        }
        return session
    }

    /**
     * Exchanges a verified FxA `sessionToken` for OAuth tokens:
     * 1. Primary path (matches current Mozilla / Fastly behavior): Hawk-signed
     *    `POST /v1/oauth/authorization` (`a2270f727f45f648`, PKCE S256) followed by
     *    RFC 6749 form-encoded `POST /v1/token`.
     * 2. Fallback path: legacy `fxa-credentials` (`5882386c6d801776`) on `/v1/oauth/token`.
     */
    private suspend fun obtainOAuthTokens(creds: FxACrypto.HawkSessionCredentials): OAuthTokens {
        var primaryError: Exception? = null
        try {
            val pkce = FxACrypto.generatePkcePair()
            val authPayload = buildJsonObject {
                put("client_id", OAUTH_CLIENT_ID)
                put("redirect_uri", OAUTH_REDIRECT_URI)
                put("response_type", "code")
                put("scope", SCOPE)
                put("state", pkce.state)
                put("access_type", "offline")
                put("code_challenge", pkce.challenge)
                put("code_challenge_method", "S256")
            }.toString()
            val authObj = executeJson(
                method = "POST",
                url = AUTHORIZATION_URL,
                jsonBody = authPayload,
                hawkCreds = creds,
                fallbackUrl = OAUTH_AUTHORIZATION_URL
            )
            val code = authObj.str("code")
            val returnedState = authObj.str("state")
            if (code.isNotEmpty() && (returnedState.isEmpty() || returnedState == pkce.state)) {
                return exchangeTokenForm(
                    params = linkedMapOf(
                        "client_id" to OAUTH_CLIENT_ID,
                        "grant_type" to "authorization_code",
                        "code" to code,
                        "code_verifier" to pkce.verifier,
                        "redirect_uri" to OAUTH_REDIRECT_URI
                    ),
                    clientId = OAUTH_CLIENT_ID
                )
            }
            primaryError = IllegalStateException("Mozilla OAuth PKCE authorization state mismatch.")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: Exception) {
            primaryError = err
        }

        // Legacy fxa-credentials fallback
        val directPayload = buildJsonObject {
            put("client_id", CLIENT_ID)
            put("grant_type", "fxa-credentials")
            put("scope", SCOPE)
            put("access_type", "offline")
        }.toString()
        try {
            val obj = executeJson(
                method = "POST",
                url = LEGACY_OAUTH_TOKEN_URL,
                jsonBody = directPayload,
                hawkCreds = creds,
                fallbackUrl = OAUTH_LEGACY_OAUTH_TOKEN_URL
            )
            val parsed = parseTokens(obj, CLIENT_ID)
            if (parsed.accessToken.isNotEmpty()) return parsed
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (fallbackErr: Exception) {
            throw (primaryError ?: fallbackErr)
        }

        throw (primaryError ?: IllegalStateException("Mozilla OAuth response omitted access_token."))
    }

    private suspend fun exchangeTokenForm(
        params: Map<String, String>,
        clientId: String
    ): OAuthTokens {
        val formBody = params.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        val obj = executeRequest(
            method = "POST",
            url = TOKEN_URL,
            bodyString = formBody,
            mediaType = FORM_MEDIA,
            contentTypeHeader = "application/x-www-form-urlencoded",
            fallbackUrl = API_TOKEN_URL
        )
        val parsed = parseTokens(obj, clientId)
        if (parsed.accessToken.isEmpty()) {
            throw IllegalStateException("Mozilla OAuth response omitted access_token.")
        }
        return parsed
    }

    private suspend fun destroySessionBestEffort(creds: FxACrypto.HawkSessionCredentials) {
        try {
            executeJson("POST", SESSION_DESTROY_URL, "{}", hawkCreds = creds)
        } catch (_: Exception) {
            // Best-effort cleanup of temporary FxA login session
        }
    }

    suspend fun getValidAccessToken(forceRefresh: Boolean = false): String =
        refreshMutex.withLock {
            withContext(Dispatchers.IO) {
                val current = store.account.value
                    ?: throw AccountSessionExpiredException("Sign in with a Mozilla account first.")
                val nowSec = System.currentTimeMillis() / 1000L
                if (!forceRefresh && current.accessToken.isNotBlank() && nowSec < current.expiresAtEpochSec - 120) {
                    return@withContext current.accessToken
                }
                if (current.refreshToken.isBlank()) {
                    if (current.accessToken.isNotBlank() && nowSec < current.expiresAtEpochSec) {
                        return@withContext current.accessToken
                    }
                    throw AccountSessionExpiredException("Mozilla session expired. Please sign in again.")
                }

                val capturedEpoch = authEpoch
                val issuingClientId = current.oauthClientId.ifBlank { CLIENT_ID }

                try {
                    val refreshed = exchangeTokenForm(
                        params = linkedMapOf(
                            "client_id" to issuingClientId,
                            "grant_type" to "refresh_token",
                            "refresh_token" to current.refreshToken,
                            "scope" to SCOPE
                        ),
                        clientId = issuingClientId
                    )
                    if (capturedEpoch != authEpoch) {
                        throw AccountSessionExpiredException("Account changed during token refresh.")
                    }
                    val updatedSession = current.copy(
                        accessToken = refreshed.accessToken,
                        refreshToken = refreshed.refreshToken.ifBlank { current.refreshToken },
                        expiresAtEpochSec = (System.currentTimeMillis() / 1000L) +
                            (if (refreshed.expiresInSec > 0) refreshed.expiresInSec else 86_400L),
                        oauthClientId = issuingClientId
                    )
                    store.saveAccountSession(updatedSession)
                    updatedSession.accessToken
                } catch (ex: FxAApiException) {
                    val isPermanent = ex.httpStatus in listOf(401, 403) ||
                        ex.errno == 108 ||
                        (ex.httpStatus == 400 && (
                            ex.message.orEmpty().contains("invalid_grant", ignoreCase = true) ||
                                ex.message.orEmpty().contains("invalid token", ignoreCase = true)
                            ))
                    if (isPermanent) {
                        if (capturedEpoch == authEpoch) {
                            store.wipeCredentials()
                        }
                        throw AccountSessionExpiredException("Mozilla session was revoked or expired. Please sign in again.")
                    }
                    throw ex
                }
            }
        }

    suspend fun logoutAndWipe() = withContext(Dispatchers.IO) {
        authEpoch++
        synchronized(pendingLock) { pendingLogin = null }
        val existing = store.account.value
        store.wipeCredentials()
        fastlySolver.clearBrowserSession()

        if (existing != null) {
            val clientId = existing.oauthClientId.ifBlank { CLIENT_ID }
            for ((hint, token) in listOf(
                "refresh_token" to existing.refreshToken,
                "access_token" to existing.accessToken
            )) {
                if (token.isBlank()) continue
                try {
                    val payload = buildJsonObject {
                        put("client_id", clientId)
                        put("token_type_hint", hint)
                        put("token", token)
                    }.toString()
                    executeJson("POST", OAUTH_DESTROY_URL, payload)
                } catch (_: Exception) {
                    // Best-effort remote token revocation; local credentials are already wiped
                }
            }
        }
    }

    private suspend fun executeJson(
        method: String,
        url: String,
        jsonBody: String?,
        hawkCreds: FxACrypto.HawkSessionCredentials? = null,
        bearerToken: String? = null,
        fallbackUrl: String? = null
    ): JsonObject = executeRequest(
        method = method,
        url = url,
        bodyString = jsonBody,
        mediaType = JSON_MEDIA,
        contentTypeHeader = "application/json",
        hawkCreds = hawkCreds,
        bearerToken = bearerToken,
        fallbackUrl = fallbackUrl
    )

    private fun deriveSiblingUrl(rawUrl: String): String? {
        val parsed = rawUrl.toHttpUrl()
        return when (parsed.host) {
            "api.accounts.firefox.com" -> parsed.newBuilder().host("oauth.accounts.firefox.com").build().toString()
            "oauth.accounts.firefox.com" -> parsed.newBuilder().host("api.accounts.firefox.com").build().toString()
            else -> null
        }
    }

    private suspend fun executeRequest(
        method: String,
        url: String,
        bodyString: String?,
        mediaType: MediaType,
        contentTypeHeader: String,
        hawkCreds: FxACrypto.HawkSessionCredentials? = null,
        bearerToken: String? = null,
        fallbackUrl: String? = null
    ): JsonObject {
        val bodyBytes = bodyString?.toByteArray(StandardCharsets.UTF_8) ?: ByteArray(0)
        val resolvedFallback = fallbackUrl ?: deriveSiblingUrl(url)

        fun buildHeadersMap(targetUrl: String): Map<String, String> {
            val map = linkedMapOf(
                "Accept" to "application/json",
                "Accept-Encoding" to "identity"
            )
            if (!bearerToken.isNullOrBlank()) {
                map["Authorization"] = "Bearer $bearerToken"
            } else if (hawkCreds != null) {
                map["Authorization"] = FxACrypto.buildHawkAuthorizationHeader(
                    method = method,
                    rawUrl = targetUrl,
                    tokenIdHex = hawkCreds.tokenIdHex,
                    reqHmacKey = hawkCreds.reqHmacKey,
                    jsonPayloadUtf8 = bodyBytes
                )
            }
            return map
        }

        fun buildRequest(targetUrl: String, userAgent: String): Request {
            val builder = Request.Builder()
                .url(targetUrl)
                .header("User-Agent", userAgent)
            for ((k, v) in buildHeadersMap(targetUrl)) {
                builder.header(k, v)
            }
            val reqBody = bodyString?.toRequestBody(mediaType)
            builder.method(method, reqBody)
            return builder.build()
        }

        fun parseApiResponse(code: Int, raw: String): JsonObject {
            if (code >= 400) {
                var errMsg = "HTTP $code from Mozilla Accounts"
                var errno = 0
                try {
                    val parsed = json.parseToJsonElement(raw).jsonObject
                    parsed["message"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }?.let { errMsg = it }
                    errno = parsed["errno"]?.jsonPrimitive?.intOrNull ?: 0
                } catch (_: Exception) {
                }
                throw FxAApiException(errMsg, code, errno)
            }
            return if (raw.isBlank()) JsonObject(emptyMap()) else json.parseToJsonElement(raw).jsonObject
        }

        val okHttpTargets = listOfNotNull(url, resolvedFallback).distinct()
        val webTargets = okHttpTargets.map { FastlyChallengeSolver.webViewSafeUrl(it) }.distinct()
        val primaryHost = url.toHttpUrl().host

        if (fastlySolver.shouldPreferWebView(primaryHost)) {
            for (target in webTargets) {
                val wvDirect = fastlySolver.executeViaWebViewFetch(
                    method = method,
                    url = target,
                    jsonBody = bodyString,
                    headers = buildHeadersMap(target),
                    contentType = contentTypeHeader
                )
                if (wvDirect != null && wvDirect.statusCode > 0) {
                    val wvChallenged = wvDirect.statusCode == 406 || FastlyChallengeSolver.isChallengePage(wvDirect.body)
                    if (!wvChallenged) {
                        return parseApiResponse(wvDirect.statusCode, wvDirect.body)
                    }
                }
            }
        }

        var attempt = 0
        var lastRaw = ""
        var lastCode = 0
        var sawInteractiveError: InteractiveVerificationRequiredException? = null

        while (attempt < MAX_CHALLENGE_ATTEMPTS) {
            attempt++
            var challengeCandidateRaw = ""
            var challengeCandidateUrl = url

            // 1. Try all OkHttp targets (`api` <-> `oauth` sibling) before solving Fastly
            for (target in okHttpTargets) {
                val uasToTry = if (target.toHttpUrl().host == "oauth.accounts.firefox.com") {
                    listOf(ControlPlaneHttp.USER_AGENT, ControlPlaneHttp.BROWSER_USER_AGENT)
                } else {
                    listOf(ControlPlaneHttp.USER_AGENT)
                }
                for (ua in uasToTry) {
                    val resp = runCatching {
                        controlHttp.client.newCall(buildRequest(target, ua)).execute()
                    }.getOrNull() ?: continue
                    val raw = resp.use { it.body?.string().orEmpty() }
                    val code = resp.code
                    lastRaw = raw
                    lastCode = code

                    val isChallenged = code == 406 || FastlyChallengeSolver.isChallengePage(raw)
                    if (!isChallenged) {
                        return parseApiResponse(code, raw)
                    }
                    if (challengeCandidateRaw.isEmpty() || FastlyChallengeSolver.isChallengePage(raw)) {
                        challengeCandidateRaw = raw
                        challengeCandidateUrl = target
                    }
                }
            }

            if (attempt == 1) {
                store.appendLog(
                    LogLevel.INFO,
                    "AUTH",
                    "Solving Mozilla Fastly verification challenge…"
                )
                try {
                    fastlySolver.solveAndInstall(
                        challengedBody = challengeCandidateRaw,
                        challengedUrl = challengeCandidateUrl,
                        preferredUserAgent = ControlPlaneHttp.USER_AGENT
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (interactive: InteractiveVerificationRequiredException) {
                    sawInteractiveError = interactive
                    break
                } catch (_: Exception) {
                    break
                }
            } else {
                break
            }
        }

        // Chromium WebView same-origin fetch() fallback (always targets `oauth.accounts.firefox.com`
        // instead of `api.accounts.firefox.com` so Chrome UA is never hard-blocked on `/account/login`).
        for (target in webTargets) {
            store.appendLog(
                LogLevel.INFO,
                "AUTH",
                "Retrying request via Chromium WebView session…"
            )
            val wvRes = fastlySolver.executeViaWebViewFetch(
                method = method,
                url = target,
                jsonBody = bodyString,
                headers = buildHeadersMap(target),
                contentType = contentTypeHeader
            )
            if (wvRes != null && wvRes.statusCode > 0) {
                val wvChallenged = wvRes.statusCode == 406 || FastlyChallengeSolver.isChallengePage(wvRes.body)
                if (!wvChallenged) {
                    return parseApiResponse(wvRes.statusCode, wvRes.body)
                }
            }
        }

        if (sawInteractiveError != null) {
            throw sawInteractiveError
        }
        if (lastCode == 406 || FastlyChallengeSolver.isChallengePage(lastRaw)) {
            throw InteractiveVerificationRequiredException(
                challengeUrl = FastlyChallengeSolver.warmupUrlForHost("oauth.accounts.firefox.com"),
                message = "Mozilla bot protection requested interactive verification"
            )
        }
        throw FxAApiException("HTTP $lastCode from Mozilla Accounts", lastCode, 0)
    }

    private fun parseTokens(obj: JsonObject, clientId: String): OAuthTokens = OAuthTokens(
        accessToken = obj.str("access_token"),
        refreshToken = obj.str("refresh_token"),
        expiresInSec = obj["expires_in"]?.jsonPrimitive?.longOrNull ?: 0L,
        clientId = clientId
    )

    private fun JsonObject.str(key: String): String =
        this[key]?.jsonPrimitive?.takeIf { it.isString }?.content.orEmpty()
}
