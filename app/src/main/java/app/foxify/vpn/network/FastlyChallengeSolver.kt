package app.foxify.vpn.network

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class FastlyChallengeException(message: String) : Exception(message)

class InteractiveVerificationRequiredException(
    val challengeUrl: String,
    message: String = "Mozilla bot protection requested interactive verification"
) : Exception(message)

data class WebViewFetchResult(
    val statusCode: Int,
    val body: String
)

/**
 * Multi-layer Fastly anti-bot challenge solver & Chromium WebView bridge for Mozilla FxA/Guardian:
 * 1. Pure OkHttp PoW / PAT / clientmetrics solver (using official MozillaVPN UA first).
 * 2. Offscreen Chromium WebView challenge warmer & same-origin `fetch()` bridge (native Chromium
 *    TLS + V8 without UA spoofing).
 * 3. Signals `InteractiveVerificationRequiredException` when Fastly explicitly requires human
 *    CAPTCHA interaction so the UI can show an in-app verification WebView and auto-retry.
 */
class FastlyChallengeSolver(
    private val controlHttp: ControlPlaneHttp
) {
    companion object {
        private const val SOLVE_TIMEOUT_SEC = 45L
        private const val MAX_POST_BACK_ROUNDS = 8
        private const val WEBVIEW_PREF_TTL_MS = 30L * 60_000L
        private const val POW_ALPHABET = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        private const val HTML_ACCEPT =
            "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"

        private val CHALLENGE_PREFIX_REGEX = Regex("/_fs-ch-[A-Za-z0-9]+")
        private val INIT_CALL_REGEX = Regex("\\binit\\s*\\(\\s*\\[")
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val jsonCodec = Json { ignoreUnknownKeys = true }

        private val TRUSTED_HOSTS = setOf(
            "vpn.mozilla.org",
            "api.accounts.firefox.com",
            "oauth.accounts.firefox.com",
            "profile.accounts.firefox.com",
            "accounts.firefox.com"
        )

        private val WEBVIEW_PREFER_HOSTS = setOf(
            "vpn.mozilla.org",
            "oauth.accounts.firefox.com",
            "profile.accounts.firefox.com",
            "accounts.firefox.com"
        )

        /**
         * Returns a lightweight, zero-redirect, same-origin endpoint on the given Mozilla host.
         * Critical for `vpn.mozilla.org`, where `/` returns `301 -> www.mozilla.org/products/vpn/`
         * (which would leave the origin and break same-origin `fetch()` with CORS errors).
         */
        fun warmupUrlForHost(host: String): String = when (host.trim().lowercase()) {
            "vpn.mozilla.org" -> "https://vpn.mozilla.org/__version__"
            "oauth.accounts.firefox.com" -> "https://oauth.accounts.firefox.com/"
            "api.accounts.firefox.com" -> "https://api.accounts.firefox.com/"
            "profile.accounts.firefox.com" -> "https://profile.accounts.firefox.com/"
            else -> "https://accounts.firefox.com/"
        }

        /**
         * Fastly hard-blocks `api.accounts.firefox.com/v1/account/login` for Chrome/WebView UAs
         * (empty HTTP 406), whereas the sibling `oauth.accounts.firefox.com` serves the identical
         * FxA auth server build and accepts WebView Chrome UA cleanly.
         */
        fun webViewSafeUrl(rawUrl: String): String {
            val parsed = rawUrl.toHttpUrl()
            return if (parsed.host.equals("api.accounts.firefox.com", ignoreCase = true)) {
                parsed.newBuilder().host("oauth.accounts.firefox.com").build().toString()
            } else {
                rawUrl
            }
        }

        internal fun isChallengePage(text: String): Boolean =
            text.length in 1..2_000_000 &&
                (CHALLENGE_PREFIX_REGEX.containsMatchIn(text) &&
                    (text.contains("Client Challenge", ignoreCase = true) ||
                        text.contains("script.js") ||
                        text.contains("fst-post-back"))) ||
                (text.contains("Client Challenge", ignoreCase = true) &&
                    text.contains("_fs-ch-", ignoreCase = true))

        internal fun solvePow(base: String, targetHex: String): String? {
            val target = try {
                if (targetHex.length != 64) return null
                targetHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            } catch (_: Exception) {
                return null
            }
            if (target.size != 32) return null
            val digest = MessageDigest.getInstance("SHA-256")
            for (a in POW_ALPHABET) {
                for (b in POW_ALPHABET) {
                    val suffix = "$a$b"
                    val hash = digest.digest((base + suffix).toByteArray(StandardCharsets.UTF_8))
                    if (hash.contentEquals(target)) return suffix
                }
            }
            return null
        }

        internal fun parseChallengeInit(script: String, prefix: String = ""): Pair<JsonArray, String> {
            val matches = INIT_CALL_REGEX.findAll(script).toList().asReversed()
            var legacyResult: Pair<JsonArray, String>? = null

            for (match in matches) {
                val arrStart = match.range.last
                val arrEnd = findMatchingDelimiter(script, arrStart, '[', ']') ?: continue
                val arraySlice = script.substring(arrStart, arrEnd + 1)
                val challenges = runCatching {
                    jsonCodec.parseToJsonElement(arraySlice).jsonArray
                }.getOrNull() ?: continue
                if (challenges.isEmpty() || challenges.size > 16) continue

                val validItems = challenges.all { elem ->
                    val obj = elem as? JsonObject ?: return@all false
                    obj["ty"]?.jsonPrimitive?.content?.isNotBlank() == true
                }
                if (!validItems) continue

                var idx = skipWs(script, arrEnd + 1)
                if (idx >= script.length || script[idx] != ',') continue
                idx = skipWs(script, idx + 1)
                val (token, afterToken) = readJsStringLiteral(script, idx) ?: continue
                if (token.isBlank()) continue

                idx = skipWs(script, afterToken)
                if (idx >= script.length) continue
                when (script[idx]) {
                    ',' -> {
                        val afterComma = skipWs(script, idx + 1)
                        val (scriptPrefix, afterPrefix) = readJsStringLiteral(script, afterComma) ?: continue
                        val endDelimIdx = skipWs(script, afterPrefix)
                        if (endDelimIdx < script.length &&
                            (script[endDelimIdx] == ')' || script[endDelimIdx] == ',') &&
                            (prefix.isEmpty() || scriptPrefix == prefix)
                        ) {
                            return challenges to token
                        }
                    }
                    ')' -> {
                        if (legacyResult == null) {
                            legacyResult = challenges to token
                        }
                    }
                }
            }
            if (legacyResult != null) return legacyResult
            throw FastlyChallengeException("Could not parse Fastly challenge payload")
        }

        private fun skipWs(text: String, from: Int): Int {
            var i = from
            while (i < text.length && text[i].isWhitespace()) i++
            return i
        }

        private fun findMatchingDelimiter(text: String, openIdx: Int, openCh: Char, closeCh: Char): Int? {
            if (openIdx < 0 || openIdx >= text.length || text[openIdx] != openCh) return null
            var depth = 0
            var quote: Char? = null
            var escaped = false
            for (i in openIdx until text.length) {
                val c = text[i]
                if (quote != null) {
                    if (escaped) {
                        escaped = false
                    } else if (c == '\\') {
                        escaped = true
                    } else if (c == quote) {
                        quote = null
                    }
                    continue
                }
                when (c) {
                    '"', '\'' -> quote = c
                    openCh -> depth++
                    closeCh -> {
                        depth--
                        if (depth == 0) return i
                    }
                }
            }
            return null
        }

        private fun readJsStringLiteral(text: String, from: Int): Pair<String, Int>? {
            if (from >= text.length) return null
            val quote = text[from]
            if (quote != '"' && quote != '\'') return null
            val sb = StringBuilder()
            var escaped = false
            var i = from + 1
            while (i < text.length) {
                val c = text[i]
                if (escaped) {
                    sb.append(
                        when (c) {
                            'n' -> '\n'
                            'r' -> '\r'
                            't' -> '\t'
                            else -> c
                        }
                    )
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == quote) {
                    return sb.toString() to (i + 1)
                } else {
                    sb.append(c)
                }
                i++
            }
            return null
        }
    }

    private val solverMutex = Mutex()
    private val webViewMutex = Mutex()
    private val preferWebViewHosts = ConcurrentHashMap<String, Long>()

    fun markHostPreferWebView(host: String) {
        val clean = host.trim().lowercase()
        if (clean.isNotEmpty() && clean != "api.accounts.firefox.com") {
            preferWebViewHosts[clean] = System.currentTimeMillis() + WEBVIEW_PREF_TTL_MS
        }
    }

    fun markAllTrustedPreferWebView() {
        val exp = System.currentTimeMillis() + WEBVIEW_PREF_TTL_MS
        for (h in WEBVIEW_PREFER_HOSTS) {
            preferWebViewHosts[h] = exp
        }
    }

    fun shouldPreferWebView(host: String): Boolean {
        val clean = host.trim().lowercase()
        if (clean == "api.accounts.firefox.com") return false
        val exp = preferWebViewHosts[clean] ?: return false
        if (System.currentTimeMillis() >= exp) {
            preferWebViewHosts.remove(clean)
            return false
        }
        return true
    }

    /**
     * Best-effort cleanup of WebView cookies and DOM storage on sign-out so a subsequent
     * browser / Google sign-in does not silently reuse an old Mozilla or Google session.
     */
    suspend fun clearBrowserSession() {
        runCatching {
            withContext(Dispatchers.Main) {
                preferWebViewHosts.clear()
                val cookieManager = CookieManager.getInstance()
                cookieManager.removeAllCookies {
                    runCatching { cookieManager.flush() }
                    runCatching { android.webkit.WebStorage.getInstance().deleteAllData() }
                }
            }
        }
    }

    suspend fun solveAndInstall(
        challengedBody: String? = null,
        challengedUrl: String? = null,
        preferredUserAgent: String = ControlPlaneHttp.USER_AGENT
    ): Boolean = withTimeout(90_000L) {
        solverMutex.withLock {
            withContext(Dispatchers.IO) {
                val originUrl = (challengedUrl ?: "https://api.accounts.firefox.com/").toHttpUrl()
                require(originUrl.scheme == "https" && originUrl.host in TRUSTED_HOSTS) {
                    "Untrusted challenge host: ${originUrl.host}"
                }
                val primaryBase = "https://${originUrl.host}"
                val candidateBases = buildList {
                    add(primaryBase)
                    if (originUrl.host == "oauth.accounts.firefox.com") {
                        add("https://api.accounts.firefox.com")
                        add("https://accounts.firefox.com")
                    } else if (originUrl.host == "api.accounts.firefox.com") {
                        add("https://accounts.firefox.com")
                        add("https://oauth.accounts.firefox.com")
                    } else if (originUrl.host == "vpn.mozilla.org") {
                        add("https://accounts.firefox.com")
                    }
                }.distinct()

                // IMPORTANT: Always try official MozillaVPN User-Agent FIRST (matching FoxyConfig),
                // never bare Firefox UA without Fetch Metadata headers!
                val candidateUAs = listOf(
                    ControlPlaneHttp.USER_AGENT,
                    preferredUserAgent.takeIf { it != ControlPlaneHttp.BROWSER_USER_AGENT }.orEmpty(),
                    ControlPlaneHttp.BROWSER_USER_AGENT
                ).filter { it.isNotBlank() }.distinct()

                // 1. If the rejected response already contains a challenge HTML page, solve it directly first
                if (!challengedBody.isNullOrBlank() && isChallengePage(challengedBody)) {
                    for (ua in candidateUAs) {
                        val solverJar = SimpleCookieJar()
                        val solverClient = newSolverClient(solverJar)
                        val solved = runCatching {
                            solveChallengePage(
                                page = challengedBody,
                                base = primaryBase,
                                userAgent = ua,
                                solver = solverClient,
                                solverJar = solverJar
                            )
                            true
                        }.getOrDefault(false)
                        if (solved) return@withContext true
                    }
                }

                var lastError: Exception? = null

                // 2. Probe challenge page across candidate origins and User-Agents
                for (base in candidateBases) {
                    for (ua in candidateUAs) {
                        try {
                            if (solveChallengeOnHost(base, ua)) {
                                return@withContext true
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (interactive: InteractiveVerificationRequiredException) {
                            lastError = interactive
                        } catch (err: FastlyChallengeException) {
                            lastError = err
                        } catch (e: Exception) {
                            lastError = FastlyChallengeException("Fastly probe error on $base: ${e.message}")
                        }
                    }
                }

                // 3. Native Chromium WebView warmup (same-origin zero-redirect URLs + native Chromium UA)
                val warmupTargets = listOf(
                    warmupUrlForHost(originUrl.host),
                    "https://oauth.accounts.firefox.com/",
                    "https://accounts.firefox.com/"
                ).distinct()
                controlHttp.cookieJar.importFromWebView(warmupTargets + candidateBases.map { "$it/" })
                val warmupOutcome = tryWebViewChallengeWarmup(warmupTargets)
                if (warmupOutcome.cleared) {
                    val webViewSafeHost = if (originUrl.host == "api.accounts.firefox.com") {
                        "oauth.accounts.firefox.com"
                    } else {
                        originUrl.host
                    }
                    markHostPreferWebView(webViewSafeHost)
                    controlHttp.cookieJar.importFromWebView(
                        listOf(
                            "https://firefox.com/",
                            "https://accounts.firefox.com/",
                            "https://api.accounts.firefox.com/",
                            "https://oauth.accounts.firefox.com/",
                            "https://profile.accounts.firefox.com/",
                            "https://vpn.mozilla.org/"
                        )
                    )
                    return@withContext true
                }

                if (warmupOutcome.sawInteractiveChallenge || lastError is InteractiveVerificationRequiredException) {
                    throw InteractiveVerificationRequiredException(
                        challengeUrl = warmupUrlForHost(originUrl.host),
                        message = "Mozilla bot protection requested interactive verification"
                    )
                }

                throw lastError
                    ?: FastlyChallengeException("Mozilla bot protection did not issue a solvable challenge")
            }
        }
    }

    /**
     * Executes an HTTP request inside an offscreen Chromium `WebView` using same-origin `fetch()`
     * with Chromium's genuine TLS fingerprint, HTTP/2 framing, V8 Fastly solver, and `CookieManager`.
     * Returns `null` only if WebView fails to initialize; throws `InteractiveVerificationRequiredException`
     * if Fastly presents an interactive CAPTCHA that requires user tapping.
     */
    @SuppressLint("SetJavaScriptEnabled")
    suspend fun executeViaWebViewFetch(
        method: String,
        url: String,
        jsonBody: String?,
        headers: Map<String, String>,
        contentType: String = "application/json"
    ): WebViewFetchResult? = webViewMutex.withLock {
        val parsed = url.toHttpUrl()
        val warmupUrl = warmupUrlForHost(parsed.host)
        val expectedHost = parsed.host.lowercase()
        withTimeoutOrNull(42_000L) {
            withContext(Dispatchers.Main) {
                var wv: WebView? = null
                try {
                    val cookieManager = CookieManager.getInstance()
                    cookieManager.setAcceptCookie(true)
                    controlHttp.cookieJar.syncToWebView()

                    val activeReadyDeferred = AtomicReference(CompletableDeferred<Boolean>())
                    val activeFetchDeferred = AtomicReference(CompletableDeferred<WebViewFetchResult>())
                    val mainHandler = Handler(Looper.getMainLooper())

                    wv = WebView(controlHttp.appContext).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        // Keep native Chromium WebView UA so TLS + V8 match 100%
                        cookieManager.setAcceptThirdPartyCookies(this, true)

                        addJavascriptInterface(
                            object {
                                @JavascriptInterface
                                fun onFetchResult(status: Int, bodyText: String) {
                                    activeFetchDeferred.get().complete(WebViewFetchResult(status, bodyText))
                                }

                                @JavascriptInterface
                                fun onFetchError(errMsg: String) {
                                    activeFetchDeferred.get().complete(WebViewFetchResult(0, errMsg))
                                }
                            },
                            "FoxifyFetchBridge"
                        )

                        webViewClient = object : WebViewClient() {
                            override fun onPageStarted(view: WebView?, urlStr: String?, favicon: Bitmap?) {
                                // Wait until challenge & redirects settle
                            }

                            override fun onPageFinished(view: WebView?, urlStr: String?) {
                                val viewRef = view ?: return
                                mainHandler.postDelayed(
                                    {
                                        runCatching {
                                            viewRef.evaluateJavascript(
                                                "(function(){ return JSON.stringify({ready: document.readyState, host: window.location.hostname, title: document.title || '', html: document.documentElement ? document.documentElement.innerHTML.slice(0,4096) : ''}); })()"
                                            ) { rawJson ->
                                                val parsedMeta = runCatching {
                                                    val unquoted = JSONObject("{\"v\":$rawJson}").getString("v")
                                                    JSONObject(unquoted)
                                                }.getOrNull()
                                                val readyState = parsedMeta?.optString("ready").orEmpty()
                                                val curHost = parsedMeta?.optString("host").orEmpty().lowercase()
                                                val snippet = (parsedMeta?.optString("title").orEmpty() + "\n" +
                                                    parsedMeta?.optString("html").orEmpty())
                                                val stillChallenged =
                                                    urlStr?.contains("_fs-ch-") == true ||
                                                        snippet.contains("Client Challenge", ignoreCase = true) ||
                                                        snippet.contains("_fs-ch-", ignoreCase = true)
                                                val onSameOrigin = curHost.isEmpty() || curHost == expectedHost
                                                if (!stillChallenged && onSameOrigin && readyState == "complete") {
                                                    activeReadyDeferred.get().complete(true)
                                                }
                                            }
                                        }
                                    },
                                    400L
                                )
                            }

                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): Boolean {
                                val scheme = request?.url?.scheme?.lowercase() ?: ""
                                return scheme != "https" && scheme != "http"
                            }
                        }
                        loadUrl(warmupUrl)
                    }

                    val cleared = withTimeoutOrNull(14_000L) { activeReadyDeferred.get().await() } == true
                    if (!cleared) {
                        throw InteractiveVerificationRequiredException(
                            challengeUrl = warmupUrl,
                            message = "Mozilla bot protection requested interactive verification"
                        )
                    }

                    suspend fun runBridgeFetch(): WebViewFetchResult? {
                        val nextFetch = CompletableDeferred<WebViewFetchResult>()
                        activeFetchDeferred.set(nextFetch)
                        val headersJson = JSONObject().apply {
                            for ((k, v) in headers) {
                                if (!k.equals("User-Agent", ignoreCase = true) &&
                                    !k.equals("Accept-Encoding", ignoreCase = true) &&
                                    !k.equals("Host", ignoreCase = true)
                                ) {
                                    put(k, v)
                                }
                            }
                            if (jsonBody != null && !has("Content-Type")) {
                                put("Content-Type", contentType)
                            }
                        }.toString()

                        val methodJs = JSONObject.quote(method.uppercase())
                        val urlJs = JSONObject.quote(url)
                        val bodyJs = if (jsonBody != null) JSONObject.quote(jsonBody) else "null"

                        val js = """
                            (function() {
                              try {
                                var opts = {
                                  method: $methodJs,
                                  credentials: 'include',
                                  headers: $headersJson
                                };
                                if ($bodyJs !== null && $methodJs !== 'GET' && $methodJs !== 'HEAD') {
                                  opts.body = $bodyJs;
                                }
                                fetch($urlJs, opts)
                                  .then(function(resp) {
                                    return resp.text().then(function(txt) {
                                      window.FoxifyFetchBridge.onFetchResult(resp.status, txt || '');
                                    });
                                  })
                                  .catch(function(err) {
                                    window.FoxifyFetchBridge.onFetchError(String(err || 'fetch failed'));
                                  });
                              } catch (e) {
                                window.FoxifyFetchBridge.onFetchError(String(e || 'js error'));
                              }
                            })();
                        """.trimIndent()

                        wv.evaluateJavascript(js, null)
                        return withTimeoutOrNull(14_000L) { nextFetch.await() }
                    }

                    var result = runBridgeFetch()
                    // If the specific API path returned a Fastly challenge (even though warmup passed),
                    // let the WebView render and solve that challenge page directly once, then retry fetch().
                    if (result != null && (result.statusCode == 406 || isChallengePage(result.body))) {
                        val nextReady = CompletableDeferred<Boolean>()
                        activeReadyDeferred.set(nextReady)
                        if (isChallengePage(result.body)) {
                            wv.loadDataWithBaseURL(
                                "https://$expectedHost/",
                                result.body,
                                "text/html",
                                "utf-8",
                                null
                            )
                        } else if (expectedHost == "vpn.mozilla.org") {
                            wv.loadUrl("https://vpn.mozilla.org/api/v1/fpn/status")
                        } else {
                            wv.loadUrl(warmupUrl)
                        }
                        val secondaryCleared = withTimeoutOrNull(10_000L) { nextReady.await() } == true
                        if (secondaryCleared) {
                            result = runBridgeFetch()
                        }
                    }

                    runCatching { cookieManager.flush() }
                    controlHttp.cookieJar.importFromWebView(
                        listOf(
                            "https://firefox.com/",
                            "https://accounts.firefox.com/",
                            "https://api.accounts.firefox.com/",
                            "https://oauth.accounts.firefox.com/",
                            "https://profile.accounts.firefox.com/",
                            "https://vpn.mozilla.org/"
                        )
                    )
                    if (result != null && result.statusCode > 0 &&
                        result.statusCode != 406 && !isChallengePage(result.body)
                    ) {
                        markHostPreferWebView(expectedHost)
                    }
                    result
                } finally {
                    runCatching {
                        wv?.stopLoading()
                        wv?.destroy()
                    }
                }
            }
        }
    }

    private fun newSolverClient(solverJar: SimpleCookieJar): OkHttpClient =
        controlHttp.client.newBuilder()
            .cookieJar(solverJar)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(SOLVE_TIMEOUT_SEC, TimeUnit.SECONDS)
            .readTimeout(SOLVE_TIMEOUT_SEC, TimeUnit.SECONDS)
            .build()

    private fun applyRequestHeaders(
        builder: Request.Builder,
        userAgent: String,
        origin: String? = null
    ): Request.Builder {
        builder.header("User-Agent", userAgent)
        builder.header("Accept-Encoding", "identity")
        if (userAgent == ControlPlaneHttp.BROWSER_USER_AGENT) {
            builder.header("Accept-Language", "en-US,en;q=0.9")
            builder.header("Sec-Fetch-Dest", "empty")
            builder.header("Sec-Fetch-Mode", "cors")
            builder.header("Sec-Fetch-Site", "same-origin")
            if (!origin.isNullOrBlank()) {
                builder.header("Referer", "$origin/")
            }
        }
        return builder
    }

    private fun solveChallengeOnHost(base: String, userAgent: String): Boolean {
        val solverJar = SimpleCookieJar()
        val solver = newSolverClient(solverJar)
        val probeUrl = warmupUrlForHost(base.toHttpUrl().host)
        val page = try {
            fetchText(solver, probeUrl, userAgent = userAgent, allowChallenge = true, baseOrigin = base)
        } catch (_: Exception) {
            return false
        }
        if (!isChallengePage(page)) {
            return false
        }
        solveChallengePage(page, base, userAgent, solver, solverJar)
        return true
    }

    private fun solveChallengePage(
        page: String,
        base: String,
        userAgent: String,
        solver: OkHttpClient,
        solverJar: SimpleCookieJar
    ) {
        val pageUrl = warmupUrlForHost(base.toHttpUrl().host)
        val prefixMatch = CHALLENGE_PREFIX_REGEX.find(page)
            ?: throw FastlyChallengeException("Fastly challenge prefix missing on $base")
        val prefixUrl = base + prefixMatch.value

        val script = fetchText(
            client = solver,
            url = "$prefixUrl/script.js?reload=true",
            accept = "*/*",
            userAgent = userAgent,
            baseOrigin = base
        )
        var (challenges, token) = parseChallengeInit(script, prefixMatch.value)

        repeat(MAX_POST_BACK_ROUNDS) {
            val answers = buildJsonArray {
                for (elem in challenges) {
                    add(
                        answerChallenge(
                            client = solver,
                            prefixUrl = prefixUrl,
                            baseOrigin = base,
                            token = token,
                            challenge = elem.jsonObject,
                            userAgent = userAgent
                        )
                    )
                }
            }
            val postBody = buildJsonObject {
                put("token", token)
                put("data", answers)
            }
                .toString()
                .toRequestBody(JSON_MEDIA)

            val reqBuilder = Request.Builder()
                .url("$prefixUrl/fst-post-back")
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("Origin", base)
                .post(postBody)
            applyRequestHeaders(reqBuilder, userAgent, base)

            solver.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw FastlyChallengeException("Fastly post-back HTTP ${resp.code}")
                }
                val bodyStr = resp.body?.string().orEmpty()
                val body = jsonCodec.parseToJsonElement(bodyStr).jsonObject
                if (body["status"]?.jsonPrimitive?.content == "success") {
                    val verifyPage = fetchText(
                        client = solver,
                        url = pageUrl,
                        userAgent = userAgent,
                        allowChallenge = true,
                        baseOrigin = base
                    )
                    if (isChallengePage(verifyPage)) {
                        throw FastlyChallengeException("Fastly cookie rejected on this exit IP")
                    }
                    installChallengeCookies(solverJar)
                    return
                }
                val nextChallenges = body["ch"] as? JsonArray
                val nextToken = body["tok"]?.jsonPrimitive?.content.orEmpty()
                if (nextChallenges == null || nextChallenges.isEmpty() || nextToken.isEmpty()) {
                    throw FastlyChallengeException("Unexpected Fastly post-back response")
                }
                challenges = nextChallenges
                token = nextToken
            }
        }
        throw FastlyChallengeException("Fastly challenge exceeded $MAX_POST_BACK_ROUNDS rounds")
    }

    private fun fetchText(
        client: OkHttpClient,
        url: String,
        accept: String = HTML_ACCEPT,
        userAgent: String,
        allowChallenge: Boolean = false,
        baseOrigin: String? = null
    ): String {
        val reqBuilder = Request.Builder()
            .url(url)
            .header("Accept", accept)
            .get()
        applyRequestHeaders(reqBuilder, userAgent, baseOrigin)
        client.newCall(reqBuilder.build()).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful && !(allowChallenge && isChallengePage(text))) {
                throw FastlyChallengeException("Challenge endpoint HTTP ${resp.code}")
            }
            return text
        }
    }

    private fun fetchPat(
        client: OkHttpClient,
        prefixUrl: String,
        baseOrigin: String,
        token: String,
        userAgent: String
    ): String {
        val patUrl = "$prefixUrl/pat?token=${URLEncoder.encode(token, "UTF-8")}"
        val reqBuilder = Request.Builder()
            .url(patUrl)
            .header("Accept", "text/plain")
            .header("Content-Type", "application/json")
            .header("Origin", baseOrigin)
            .post(ByteArray(0).toRequestBody(null))
        applyRequestHeaders(reqBuilder, userAgent, baseOrigin)
        client.newCall(reqBuilder.build()).execute().use { resp ->
            if (resp.code == 400 || resp.code == 401) return ""
            if (!resp.isSuccessful) {
                throw FastlyChallengeException("PAT challenge HTTP ${resp.code}")
            }
            val json = jsonCodec.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
            val auth = json["auth"]?.jsonPrimitive?.content.orEmpty()
            if (auth.isEmpty()) throw FastlyChallengeException("Empty PAT auth response")
            return auth
        }
    }

    private fun clientMetricsAnswer(): JsonObject {
        val clientData = """{"screen":{"w":412,"h":915},"tzOffset":-210,"lang":"en-US","touch":true}"""
        return buildJsonObject {
            put("ty", "clientmetrics")
            put("webdriver", false)
            put(
                "bot_detection_result",
                buildJsonObject {
                    put("bot_detected", false)
                    put("bot_kind", JsonNull)
                }
            )
            put(
                "browser_metrics",
                buildJsonObject {
                    put("client_data", clientData)
                    put("error_trace", JsonNull)
                }
            )
            put("detector_results", buildJsonObject {})
            put("v", 2)
        }
    }

    private fun answerChallenge(
        client: OkHttpClient,
        prefixUrl: String,
        baseOrigin: String,
        token: String,
        challenge: JsonObject,
        userAgent: String
    ): JsonObject {
        val data = challenge["data"] as? JsonObject ?: buildJsonObject {}
        val type = challenge["ty"]?.jsonPrimitive?.content.orEmpty()
        return when (type) {
            "pow" -> {
                val base = data["base"]?.jsonPrimitive?.content.orEmpty()
                val hash = data["hash"]?.jsonPrimitive?.content.orEmpty()
                val answer = solvePow(base, hash)
                    ?: throw FastlyChallengeException("Could not solve Fastly PoW for base $base")
                buildJsonObject {
                    put("ty", "pow")
                    put("base", base)
                    put("answer", answer)
                    put("hmac", data["hmac"]?.jsonPrimitive?.content.orEmpty())
                    put("expires", data["expires"]?.jsonPrimitive?.content.orEmpty())
                }
            }
            "pat" -> buildJsonObject {
                put("ty", "pat")
                put("auth", fetchPat(client, prefixUrl, baseOrigin, token, userAgent))
            }
            "clientmetrics" -> clientMetricsAnswer()
            "captcha" -> throw InteractiveVerificationRequiredException(
                challengeUrl = warmupUrlForHost(baseOrigin.toHttpUrl().host)
            )
            else -> throw FastlyChallengeException("Unsupported Fastly challenge type '$type'")
        }
    }

    private fun installChallengeCookies(solverJar: SimpleCookieJar) {
        val cookies = solverJar.snapshotAll()
        if (cookies.isEmpty()) {
            throw FastlyChallengeException("Challenge succeeded without issuing cookies")
        }
        val mainJar = controlHttp.cookieJar

        for (cookie in cookies) {
            val hostClean = cookie.domain.trimStart('.')
            val origin = runCatching {
                okhttp3.HttpUrl.Builder().scheme("https").host(hostClean).build()
            }.getOrNull()
            if (origin != null) {
                mainJar.saveFromResponse(origin, listOf(cookie))
            }

            if (hostClean.endsWith("firefox.com")) {
                val rootOrigin = "https://firefox.com".toHttpUrl()
                runCatching {
                    Cookie.Builder()
                        .name(cookie.name)
                        .value(cookie.value)
                        .domain("firefox.com")
                        .path("/")
                        .apply { if (cookie.secure) secure() }
                        .apply { if (cookie.httpOnly) httpOnly() }
                        .expiresAt(cookie.expiresAt)
                        .build()
                }.getOrNull()?.let { mainJar.saveFromResponse(rootOrigin, listOf(it)) }
            }

            for (targetHost in TRUSTED_HOSTS) {
                val targetOrigin = "https://$targetHost".toHttpUrl()
                runCatching {
                    Cookie.Builder()
                        .name(cookie.name)
                        .value(cookie.value)
                        .domain(targetHost)
                        .path("/")
                        .apply { if (cookie.secure) secure() }
                        .apply { if (cookie.httpOnly) httpOnly() }
                        .expiresAt(cookie.expiresAt)
                        .build()
                }.getOrNull()?.let { mainJar.saveFromResponse(targetOrigin, listOf(it)) }
            }
        }

        mainJar.syncToWebView()
    }

    private data class WarmupOutcome(
        val cleared: Boolean,
        val sawInteractiveChallenge: Boolean
    )

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun tryWebViewChallengeWarmup(urls: List<String>): WarmupOutcome {
        val targetUrl = urls.firstOrNull() ?: "https://accounts.firefox.com/"
        return try {
            withContext(Dispatchers.Main) {
                var wv: WebView? = null
                try {
                    var cleared = false
                    var sawChallenge = false
                    val cookieManager = CookieManager.getInstance()
                    cookieManager.setAcceptCookie(true)

                    wv = WebView(controlHttp.appContext).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        // Native Chromium UA (NO Firefox UA spoofing!) so TLS + JS match 100%
                        cookieManager.setAcceptThirdPartyCookies(this, true)
                        webViewClient = object : WebViewClient() {
                            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                if (url?.contains("_fs-ch-") == true) {
                                    sawChallenge = true
                                }
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                val title = view?.title.orEmpty()
                                val isChal = url?.contains("_fs-ch-") == true ||
                                    title.contains("Challenge", ignoreCase = true)
                                if (isChal) {
                                    sawChallenge = true
                                } else if (!url.isNullOrBlank()) {
                                    cleared = true
                                }
                            }
                        }
                        loadUrl(targetUrl)
                    }

                    val deadlineMs = System.currentTimeMillis() + 13_000L
                    while (System.currentTimeMillis() < deadlineMs) {
                        delay(350L)
                        if (cleared) {
                            val cookies = runCatching { cookieManager.getCookie(targetUrl) }.getOrNull().orEmpty()
                            if (cookies.isNotBlank()) {
                                delay(350L)
                                break
                            }
                        }
                    }
                    runCatching { cookieManager.flush() }
                    WarmupOutcome(cleared = cleared, sawInteractiveChallenge = sawChallenge && !cleared)
                } finally {
                    runCatching {
                        wv?.stopLoading()
                        wv?.destroy()
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            WarmupOutcome(cleared = false, sawInteractiveChallenge = false)
        }
    }
}
