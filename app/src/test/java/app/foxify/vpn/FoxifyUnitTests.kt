package app.foxify.vpn

import app.foxify.vpn.data.UsageTracker
import app.foxify.vpn.model.AccountSession
import app.foxify.vpn.model.AppLanguage
import app.foxify.vpn.model.DnsPreset
import app.foxify.vpn.model.FoxifySettings
import app.foxify.vpn.model.IpMode
import app.foxify.vpn.model.ProxyCandidate
import app.foxify.vpn.network.EdgeFallback
import app.foxify.vpn.network.FastlyChallengeSolver
import app.foxify.vpn.network.FirefoxAccountsClient
import app.foxify.vpn.network.FxACrypto
import app.foxify.vpn.network.GuardianHttpException
import app.foxify.vpn.network.InteractiveVerificationRequiredException
import app.foxify.vpn.network.PassRenewalPolicy
import app.foxify.vpn.network.PinnedSessionDns
import app.foxify.vpn.network.ServerDirectoryRepository
import app.foxify.vpn.network.SimpleCookieJar
import app.foxify.vpn.network.TlsAlpnCompat
import app.foxify.vpn.security.LogSanitizer
import app.foxify.vpn.ui.components.TablerIcons
import app.foxify.vpn.ui.i18n.FoxifyI18n
import app.foxify.vpn.vpn.DnsWireFallback
import app.foxify.vpn.vpn.ExitIpVerifier
import app.foxify.vpn.vpn.FoxifyVpnService
import app.foxify.vpn.vpn.SingBoxConfigBuilder
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.Base64
import java.util.TimeZone

class FoxifyUnitTests {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun fxaCrypto_derivesDeterministicAuthPwAndHawkHeader() {
        val pwLower = FxACrypto.deriveAuthPwHex("alice@example.com", "correct-horse-battery-staple")
        val pwMixed = FxACrypto.deriveAuthPwHex("  Alice@Example.COM ", "correct-horse-battery-staple")
        assertEquals(64, pwLower.length)
        assertEquals(pwLower, pwMixed)

        val fakeSessionHex = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        val creds = FxACrypto.deriveHawkSessionCredentials(fakeSessionHex)
        assertEquals(64, creds.tokenIdHex.length)
        assertEquals(32, creds.reqHmacKey.size)

        val header = FxACrypto.buildHawkAuthorizationHeader(
            method = "POST",
            rawUrl = "https://api.accounts.firefox.com/v1/session/verify_code",
            tokenIdHex = creds.tokenIdHex,
            reqHmacKey = creds.reqHmacKey,
            jsonPayloadUtf8 = """{"code":"123456"}""".toByteArray(StandardCharsets.UTF_8),
            timestampEpochSec = 1764800000L,
            nonceOverride = "fixedN"
        )
        assertTrue(header.startsWith("""Hawk id="${creds.tokenIdHex}", ts="1764800000", nonce="fixedN", mac=""""))
        assertTrue(header.contains("""hash=""""))

        val pkce = FxACrypto.generatePkcePair()
        assertTrue(pkce.verifier.length >= 43)
        assertTrue(pkce.challenge.isNotEmpty())
    }

    @Test
    fun fxaCrypto_extractsJwtExpiryClaimSafely() {
        val headerB64 = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("""{"alg":"RS256","typ":"JWT"}""".toByteArray())
        val payloadB64 = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("""{"sub":"uid123","exp":1893456000}""".toByteArray())
        val fakeJwt = "$headerB64.$payloadB64.signature_part"

        assertEquals(1893456000L, FxACrypto.extractJwtExpiryEpochSec(fakeJwt))
    }

    @Test
    fun logSanitizer_redactsTokensJwtsHexAndEmails() {
        val raw = """
            Proxy-Authorization: Bearer eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.c2lnbmF0dXJlX2hlcmU
            {"access_token":"secret_oauth_val","sessionToken":"abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789"}
            User alice.smith@mozilla.org failed HTTP 401
        """.trimIndent()

        val sanitized = LogSanitizer.sanitize(raw)
        assertFalse(sanitized.contains("eyJhbGci"))
        assertFalse(sanitized.contains("secret_oauth_val"))
        assertFalse(sanitized.contains("abcdef0123456789abcdef0123456789"))
        assertFalse(sanitized.contains("alice.smith@mozilla.org"))
        assertTrue(sanitized.contains("a***@mozilla.org"))
        assertTrue(sanitized.contains("HTTP 401"))
    }

    @Test
    fun singBoxConfigBuilder_buildsValidHttp2ConnectAndTlsFragmentConfig() {
        val candidate = ProxyCandidate(
            host = "muc139.m1.fastly-masque.net",
            port = 2499,
            countryCode = "DE",
            countryName = "Germany",
            cityCode = "MUC",
            cityName = "Munich"
        )
        val settings = FoxifySettings(
            ipMode = IpMode.IPV4_ONLY,
            mtu = 1420,
            dnsPreset = DnsPreset.CUSTOM_DOH,
            customDohUrl = "https://dns.quad9.net/dns-query",
            bypassLan = true,
            tlsFragmentEnabled = true
        )

        val rawConfig = SingBoxConfigBuilder.buildTunnelConfig(
            settings = settings,
            candidate = candidate,
            proxyPassJwt = "jwt_pass_test",
            appPackageName = "com.foxify.vpn",
            loopbackProbePort = 28111,
            loopbackProbePassword = "probe_secret_value"
        )

        val parsed = json.parseToJsonElement(rawConfig).jsonObject
        val outbounds = parsed["outbounds"]!!.jsonArray
        val proxyOut = outbounds.first {
            it.jsonObject["tag"]?.jsonPrimitive?.content == "proxy-out"
        }.jsonObject

        assertEquals("http", proxyOut["type"]?.jsonPrimitive?.content)
        assertEquals("muc139.m1.fastly-masque.net", proxyOut["server"]?.jsonPrimitive?.content)
        assertEquals(2499, proxyOut["server_port"]?.jsonPrimitive?.int)
        assertEquals(2, proxyOut["version"]?.jsonPrimitive?.int)
        assertTrue(proxyOut["disable_version_fallback"]!!.jsonPrimitive.boolean)
        assertTrue(proxyOut["dynamic_bearer_token"]!!.jsonPrimitive.boolean)
        assertEquals(100, proxyOut["max_concurrent_streams"]?.jsonPrimitive?.int)
        assertEquals("16 MB", proxyOut["stream_receive_window"]?.jsonPrimitive?.content)
        assertEquals("32 MB", proxyOut["connection_receive_window"]?.jsonPrimitive?.content)
        assertEquals("20s", proxyOut["keep_alive_period"]?.jsonPrimitive?.content)
        assertEquals("120s", proxyOut["idle_timeout"]?.jsonPrimitive?.content)
        assertEquals("25s", proxyOut["tcp_keep_alive"]?.jsonPrimitive?.content)
        assertEquals("10s", proxyOut["tcp_keep_alive_interval"]?.jsonPrimitive?.content)
        assertEquals("8s", proxyOut["connect_timeout"]?.jsonPrimitive?.content)
        val tlsObj = proxyOut["tls"]!!.jsonObject
        assertTrue(tlsObj["fragment"]!!.jsonPrimitive.boolean)
        assertEquals("300ms", tlsObj["fragment_fallback_delay"]?.jsonPrimitive?.content)
        assertTrue(tlsObj["utls"]!!.jsonObject["enabled"]!!.jsonPrimitive.boolean)
        assertEquals("chrome", tlsObj["utls"]!!.jsonObject["fingerprint"]?.jsonPrimitive?.content)

        val httpClients = parsed["http_clients"]!!.jsonArray
        assertEquals(1, httpClients.size)
        val defaultHttpClient = httpClients[0].jsonObject
        assertEquals("default-http-client", defaultHttpClient["tag"]?.jsonPrimitive?.content)
        assertEquals("go", defaultHttpClient["engine"]?.jsonPrimitive?.content)
        assertEquals(2, defaultHttpClient["version"]?.jsonPrimitive?.int)

        val routeObj = parsed["route"]!!.jsonObject
        assertEquals("default-http-client", routeObj["default_http_client"]?.jsonPrimitive?.content)
        val rules = routeObj["rules"]!!.jsonArray.map { it.jsonObject }
        assertTrue(
            rules.any {
                it["network"]?.jsonPrimitive?.content == "udp" &&
                    it["action"]?.jsonPrimitive?.content == "reject"
            }
        )
        assertTrue(
            rules.any {
                it["override_port"]?.jsonPrimitive?.int == 443 &&
                    it["outbound"]?.jsonPrimitive?.content == "proxy-out"
            }
        )

        val defaults = FoxifySettings()
        assertEquals(IpMode.IPV4_ONLY, defaults.ipMode)
        assertEquals(1280, defaults.mtu)
        assertEquals(DnsPreset.GOOGLE, defaults.dnsPreset)

        val dnsObj = parsed["dns"]!!.jsonObject
        assertEquals("6s", dnsObj["timeout"]?.jsonPrimitive?.content)
        assertEquals(4096, dnsObj["cache_capacity"]?.jsonPrimitive?.int)
        assertTrue(dnsObj["optimistic"]!!.jsonObject["enabled"]!!.jsonPrimitive.boolean)

        val tunIn = parsed["inbounds"]!!.jsonArray.first {
            it.jsonObject["tag"]?.jsonPrimitive?.content == "tun-in"
        }.jsonObject
        assertEquals(1420, tunIn["mtu"]?.jsonPrimitive?.int)
        val tunAddrs = tunIn["address"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("172.19.0.1/30"), tunAddrs)
        assertNotNull(tunIn["route_exclude_address"])
        assertFalse(tunIn["platform"]!!.jsonObject["http_proxy"]!!.jsonObject["enabled"]!!.jsonPrimitive.boolean)

        // Reject insecure http:// custom DoH
        var rejectedInsecure = false
        try {
            SingBoxConfigBuilder.validateAndParseDoh(DnsPreset.CUSTOM_DOH, "http://1.1.1.1/dns-query")
        } catch (_: IllegalArgumentException) {
            rejectedInsecure = true
        }
        assertTrue(rejectedInsecure)
    }

    @Test
    fun serverDirectoryParser_normalizesRecommendedAndSkipsCatchAll() {
        val sampleJson = """
            {
              "data": [
                {
                  "code": "REC",
                  "name": "Recomended Location",
                  "cities": [
                    {
                      "code": "REC",
                      "name": "Recomended",
                      "servers": [
                        { "hostname": "p.m1.fastly-masque.net", "port": 2499, "protocols": [] }
                      ]
                    }
                  ]
                },
                {
                  "code": "US",
                  "name": "CatchAll Anycast",
                  "cities": [
                    {
                      "code": "ANY",
                      "name": "Anycast",
                      "servers": [
                        { "hostname": "any.m1.fastly-masque.net", "port": 2499, "protocols": [] }
                      ]
                    }
                  ]
                },
                {
                  "code": "DE",
                  "name": "Germany",
                  "cities": [
                    {
                      "code": "MUC",
                      "name": "Munich",
                      "servers": [
                        { "hostname": "muc139.m1.fastly-masque.net", "port": 2499, "protocols": [] },
                        { "hostname": "muc139.m1.fastly-masque.net", "port": 2499, "protocols": [] }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val parsed = ServerDirectoryRepository.parseRemoteSettingsJson(sampleJson)
        assertEquals(2, parsed.size)
        assertEquals("REC", parsed[0].code)
        assertEquals("Recommended", parsed[0].name)
        assertEquals("DE", parsed[1].code)
        assertEquals(1, parsed[1].usableServerCount)
        assertEquals(
            "muc139.m1.fastly-masque.net" to 2499,
            parsed[1].cities[0].usableServers[0].resolveConnectTarget()
        )
    }

    @Test
    fun edgeFallback_andPassRenewal_enforceBoundsAnd401Detection() = runTest {
        val candidates = (1..5).map { idx ->
            ProxyCandidate(
                host = "edge$idx.m1.fastly-masque.net",
                port = 2499,
                countryCode = "DE",
                countryName = "Germany",
                cityCode = "FRA",
                cityName = "Frankfurt"
            )
        }

        var triedCount = 0
        val winner = EdgeFallback.runWithFallback(
            candidates = candidates,
            fallbackEnabled = true,
            attempt = { cand, attemptNum, _ ->
                triedCount++
                if (attemptNum == 3) "ok_${cand.host}" else null
            }
        )
        assertEquals(3, triedCount)
        assertEquals("ok_edge3.m1.fastly-masque.net", winner.second)

        assertTrue(
            PassRenewalPolicy.isProxyAuthRejectedLog(
                "ERROR[0012] outbound/http[proxy-out]: unexpected status: 401 Unauthorized"
            )
        )
        assertTrue(
            PassRenewalPolicy.isTunnelCollapseErrorLog(
                "ERROR[0810] [2034189243 9.99s] router: process DNS packet: http2: client connection force closed via ClientConn.Close"
            )
        )
        assertFalse(
            PassRenewalPolicy.isTunnelCollapseErrorLog(
                "DEBUG[0001] router: process DNS packet: http2: client connection force closed via ClientConn.Close"
            )
        )
        assertFalse(
            PassRenewalPolicy.isTunnelCollapseErrorLog(
                "ERROR[0001] dns: exchange failed: connection refused"
            )
        )
        assertTrue(
            PassRenewalPolicy.isTunnelCollapseErrorLog(
                "ERROR[0002] outbound/http[proxy-out]: i/o timeout"
            )
        )
        assertFalse(
            PassRenewalPolicy.isTunnelCollapseErrorLog(
                "ERROR[0268] [1240342544 0ms] connection: report handshake success: go: connection reset by peer: connection reset by peer"
            )
        )
        assertTrue(
            PassRenewalPolicy.isTunnelCollapseErrorLog(
                "ERROR[0301] go: write tun: no buffer space available"
            )
        )
        assertTrue(
            PassRenewalPolicy.isTunnelCollapseErrorLog(
                "ERROR[0302] go: read tun: file already closed"
            )
        )
        assertTrue(
            PassRenewalPolicy.isUpstreamGatewayErrorLog(
                "ERROR[0003] outbound/http[proxy-out]: unexpected status: 502 Bad Gateway"
            )
        )
        assertFalse(
            PassRenewalPolicy.isUpstreamGatewayErrorLog(
                "DEBUG[0003] outbound/http[proxy-out]: unexpected status: 502 Bad Gateway"
            )
        )
        assertEquals(
            120L,
            PassRenewalPolicy.computeRetryBackoffSeconds(
                1,
                GuardianHttpException("rate limited", 429, retryAfterSec = 120L)
            )
        )
    }

    @Test
    fun usageTracker_accumulatesSessionDeltasWithoutDoubleCounting() {
        val tempFile: File = Files.createTempFile("foxify_usage_test", ".json").toFile()
        try {
            val tracker = UsageTracker(tempFile, TimeZone.getTimeZone("UTC"))
            val fixedNow = 1_764_850_000_000L

            tracker.onSessionTotals(sessionId = 100L, uplinkTotalBytes = 1000L, downlinkTotalBytes = 2000L, nowEpochMs = fixedNow)
            assertEquals(3000L, tracker.summary.value.totalBytes)

            tracker.onSessionTotals(sessionId = 100L, uplinkTotalBytes = 1500L, downlinkTotalBytes = 3500L, nowEpochMs = fixedNow)
            assertEquals(5000L, tracker.summary.value.totalBytes)

            // Simulate new VPN session where counters start back at 0
            tracker.onSessionTotals(sessionId = 200L, uplinkTotalBytes = 400L, downlinkTotalBytes = 600L, nowEpochMs = fixedNow)
            assertEquals(6000L, tracker.summary.value.totalBytes)
            assertEquals(6000L, tracker.summary.value.todayBytes)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun i18nStrings_areConciseAndHaveZeroTrailingPeriods() {
        for (lang in listOf(AppLanguage.FA, AppLanguage.EN)) {
            val s = FoxifyI18n.forLanguage(lang)
            for (prop in s::class.java.declaredFields) {
                prop.isAccessible = true
                val v = prop.get(s)
                if (v is String) {
                    assertFalse(
                        "String '${prop.name}' ($lang) must not end with a period: '$v'",
                        v.trimEnd().endsWith(".")
                    )
                    assertTrue(
                        "String '${prop.name}' ($lang) must remain concise (< 52 chars): '$v'",
                        v.length <= 52
                    )
                }
            }
        }
    }

    @Test
    fun tablerIcons_parseAllUpstreamVectorPathsCleanly() {
        val allIcons = listOf(
            TablerIcons.Shield,
            TablerIcons.ShieldCheck,
            TablerIcons.World,
            TablerIcons.ChartBar,
            TablerIcons.Settings,
            TablerIcons.Power,
            TablerIcons.ArrowDown,
            TablerIcons.ArrowUp,
            TablerIcons.Bolt,
            TablerIcons.ChevronRight,
            TablerIcons.ChevronLeft,
            TablerIcons.ChevronDown,
            TablerIcons.ChevronUp,
            TablerIcons.Search,
            TablerIcons.ArrowsSort,
            TablerIcons.Refresh,
            TablerIcons.Activity,
            TablerIcons.Star,
            TablerIcons.StarFilled,
            TablerIcons.Copy,
            TablerIcons.Trash,
            TablerIcons.User,
            TablerIcons.Logout,
            TablerIcons.Login,
            TablerIcons.Adjustments,
            TablerIcons.Server,
            TablerIcons.License,
            TablerIcons.ExternalLink,
            TablerIcons.Lock,
            TablerIcons.Mail,
            TablerIcons.BrandGoogle,
            TablerIcons.Key,
            TablerIcons.Check,
            TablerIcons.X,
            TablerIcons.AlertTriangle
        )
        assertEquals(35, allIcons.size)
        for (icon in allIcons) {
            assertEquals(24f, icon.viewportWidth)
            assertEquals(24f, icon.viewportHeight)
            assertTrue("Icon ${icon.name} should have non-empty root group", icon.root.size > 0)
        }
    }

    @Test
    fun dnsWireFallback_parsesQueryAndBuildsValidAResponse() {
        // Query for "muc139.m1.fastly-masque.net" type A (1), class IN (1), id 0x1234, RD=1
        val baos = java.io.ByteArrayOutputStream()
        baos.write(byteArrayOf(0x12, 0x34, 0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00))
        for (label in listOf("muc139", "m1", "fastly-masque", "net")) {
            val bytes = label.toByteArray(StandardCharsets.UTF_8)
            baos.write(bytes.size)
            baos.write(bytes)
        }
        baos.write(0x00)
        baos.write(byteArrayOf(0x00, 0x01, 0x00, 0x01)) // QTYPE=A, QCLASS=IN
        val query = baos.toByteArray()

        val parsed = DnsWireFallback.parseQuery(query)
        assertNotNull(parsed)
        assertEquals(0x1234, parsed!!.transactionId)
        assertEquals("muc139.m1.fastly-masque.net", parsed.qname)
        assertEquals(DnsWireFallback.TYPE_A, parsed.qtype)

        val v4 = java.net.InetAddress.getByAddress(byteArrayOf(151.toByte(), 101, 1, 91))
        val v6 = java.net.InetAddress.getByName("2a04:4e42::91")
        val resp = DnsWireFallback.buildResponse(query) { listOf(v4, v6) }!!

        assertEquals(0x12, resp[0].toInt() and 0xFF)
        assertEquals(0x34, resp[1].toInt() and 0xFF)
        assertEquals(0x81, resp[2].toInt() and 0xFF) // QR=1, RD=1
        assertEquals(0x80, resp[3].toInt() and 0xFF) // RA=1, RCODE=0
        assertEquals(1, ((resp[4].toInt() and 0xFF) shl 8) or (resp[5].toInt() and 0xFF)) // QDCOUNT=1
        assertEquals(1, ((resp[6].toInt() and 0xFF) shl 8) or (resp[7].toInt() and 0xFF)) // ANCOUNT=1
        assertEquals(0, DnsWireFallback.extractRcode(resp))
        assertEquals(query.size + 16, resp.size)
        // Last 4 bytes must equal 151.101.1.91
        assertEquals(151, resp[resp.size - 4].toInt() and 0xFF)
        assertEquals(101, resp[resp.size - 3].toInt() and 0xFF)
        assertEquals(1, resp[resp.size - 2].toInt() and 0xFF)
        assertEquals(91, resp[resp.size - 1].toInt() and 0xFF)
    }

    @Test
    fun exitIpVerifier_reportsClearDetailOnInvalidLoopbackConfig() = runTest {
        val verifier = ExitIpVerifier()
        val result = verifier.verifyTunnelConnectivity(loopbackPort = 0, loopbackPassword = "")
        assertFalse(result.ok)
        assertTrue(result.detail.contains("Invalid loopback probe configuration"))
    }

    @Test
    fun vpnServiceHelpers_stripAnsiAndDetectTlsResetFailures() {
        val raw = "\u001B[31mERROR\u001B[0m[0001] outbound/http[proxy-out]: reset"
        assertEquals("ERROR[0001] outbound/http[proxy-out]: reset", FoxifyVpnService.stripAnsi(raw))
        assertTrue(
            FoxifyVpnService.isLikelyTlsOrResetFailure(
                "cp.cloudflare.com=ConnectionResetException: Connection reset"
            )
        )
        assertTrue(
            FoxifyVpnService.isLikelyTlsOrResetFailure(
                "cp.cloudflare.com=SocketTimeoutException: connect timed out"
            )
        )
        assertTrue(
            FoxifyVpnService.isLikelyTlsOrResetFailure(
                "cp.cloudflare.com=HTTP 502"
            )
        )
        assertFalse(
            FoxifyVpnService.isLikelyTlsOrResetFailure(
                "cp.cloudflare.com=HTTP 407"
            )
        )
        assertEquals("Netherlands", FoxifyVpnService.formatLocationLabel("Netherlands", "Netherlands"))
        assertEquals("Germany · Munich", FoxifyVpnService.formatLocationLabel("Germany", "Munich"))
        assertEquals(R.drawable.ic_vpn_notification, FoxifyVpnService.notificationIconRes(connected = false))
        assertEquals(R.drawable.ic_vpn_notification_connected, FoxifyVpnService.notificationIconRes(connected = true))
    }

    @Test
    fun dnsWireFallback_validatesPublicAddressesAndEdgeHostsConfig() {
        assertFalse(DnsWireFallback.isValidPublicAddress(java.net.InetAddress.getByName("10.10.34.34")))
        assertFalse(DnsWireFallback.isValidPublicAddress(java.net.InetAddress.getByName("100.64.0.1")))
        assertFalse(DnsWireFallback.isValidPublicAddress(java.net.InetAddress.getByName("127.0.0.1")))
        assertFalse(DnsWireFallback.isValidPublicAddress(java.net.InetAddress.getByName("192.168.1.1")))
        assertTrue(DnsWireFallback.isValidPublicAddress(java.net.InetAddress.getByName("23.235.42.31")))

        val json = SingBoxConfigBuilder.buildTunnelConfig(
            settings = FoxifySettings(),
            candidate = ProxyCandidate(
                host = "vie63.m1.fastly-masque.net",
                port = 2499,
                countryCode = "AT",
                countryName = "Austria",
                cityCode = "VIE",
                cityName = "Vienna"
            ),
            proxyPassJwt = "jwt-token-123",
            preResolvedEdgeIps = listOf("23.235.42.31")
        )
        assertTrue(json.contains("\"tag\":\"edge-hosts\""))
        assertTrue(json.contains("\"23.235.42.31\""))
        assertTrue(json.contains("\"domain_resolver\":\"edge-hosts\""))
    }

    @Test
    fun fastlyChallengeSolver_parsesInitAndSolvesSha256Pow() {
        val html = """
            <html><head><title>Client Challenge</title></head>
            <script src="/_fs-ch-1T1FV1er2/script.js?reload=true"></script></html>
        """.trimIndent()
        assertTrue(FastlyChallengeSolver.isChallengePage(html))
        assertFalse(FastlyChallengeSolver.isChallengePage("""{"error":"not found"}"""))

        val base = "foxify-test-base-"
        val expectedSuffix = "K9"
        val hashHex = java.security.MessageDigest.getInstance("SHA-256")
            .digest((base + expectedSuffix).toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        assertEquals(expectedSuffix, FastlyChallengeSolver.solvePow(base, hashHex))

        val script3Arg = """
            function boot(){ init([{"ty":"pat","data":{}},{"ty":"pow","data":{"base":"abc","hash":"$hashHex"}}], "tok123", "/_fs-ch-1T1FV1er2"); }
        """.trimIndent()
        val (arr3, tok3) = FastlyChallengeSolver.parseChallengeInit(script3Arg, "/_fs-ch-1T1FV1er2")
        assertEquals(2, arr3.size)
        assertEquals("tok123", tok3)

        val script2Arg = """
            init([{"ty":"clientmetrics","data":{}}], "tokLegacy");
        """.trimIndent()
        val (arr2, tok2) = FastlyChallengeSolver.parseChallengeInit(script2Arg)
        assertEquals(1, arr2.size)
        assertEquals("tokLegacy", tok2)
    }

    @Test
    fun controlPlaneCookieJar_andPinnedDns_maintainSessionConsistency() {
        val jar = SimpleCookieJar()
        val apiUrl = okhttp3.HttpUrl.Builder().scheme("https").host("api.accounts.firefox.com").build()
        val oauthUrl = okhttp3.HttpUrl.Builder().scheme("https").host("oauth.accounts.firefox.com").build()
        val futureExp = System.currentTimeMillis() + 3_600_000L

        val rootCookie = okhttp3.Cookie.Builder()
            .name("_fs_ch_token")
            .value("clearance123")
            .domain("firefox.com")
            .path("/")
            .secure()
            .expiresAt(futureExp)
            .build()
        jar.saveFromResponse(apiUrl, listOf(rootCookie))

        val loadedForApi = jar.loadForRequest(apiUrl)
        val loadedForOauth = jar.loadForRequest(oauthUrl)
        assertEquals(1, loadedForApi.size)
        assertEquals("clearance123", loadedForApi[0].value)
        assertEquals(1, loadedForOauth.size)
        assertEquals("clearance123", loadedForOauth[0].value)

        val v6 = java.net.InetAddress.getByName("2606:4700::1")
        val v4 = java.net.InetAddress.getByName("151.101.1.91")
        val ordered = PinnedSessionDns.orderPreferIpv4(listOf(v6, v4))
        assertEquals(v4, ordered[0])
        assertEquals(v6, ordered[1])

        val ex = InteractiveVerificationRequiredException("https://accounts.firefox.com/")
        assertEquals("https://accounts.firefox.com/", ex.challengeUrl)
        app.foxify.vpn.vpn.VpnRuntimeBus.markDisconnected(
            errorMessage = ex.message,
            verificationUrl = ex.challengeUrl
        )
        assertEquals(
            "https://accounts.firefox.com/",
            app.foxify.vpn.vpn.VpnRuntimeBus.snapshot.value.verificationUrl
        )
    }

    @Test
    fun browserOAuthUrl_andSameOriginWarmupUrls_avoidRedirectsAndEnableGoogleSignIn() {
        assertEquals(
            "https://vpn.mozilla.org/__version__",
            FastlyChallengeSolver.warmupUrlForHost("vpn.mozilla.org")
        )
        assertEquals(
            "https://oauth.accounts.firefox.com/",
            FastlyChallengeSolver.warmupUrlForHost("oauth.accounts.firefox.com")
        )
        assertEquals(
            "https://api.accounts.firefox.com/",
            FastlyChallengeSolver.warmupUrlForHost("api.accounts.firefox.com")
        )
        assertEquals(
            "https://profile.accounts.firefox.com/",
            FastlyChallengeSolver.warmupUrlForHost("profile.accounts.firefox.com")
        )
        assertEquals(
            "https://accounts.firefox.com/",
            FastlyChallengeSolver.warmupUrlForHost("accounts.firefox.com")
        )

        val pkce = FxACrypto.generatePkcePair()
        val authUrl = FirefoxAccountsClient.buildBrowserAuthUrl(pkce)
        assertTrue(authUrl.startsWith("https://accounts.firefox.com/authorization?"))
        assertTrue(authUrl.contains("client_id=a2270f727f45f648"))
        assertTrue(
            authUrl.contains(
                "redirect_uri=https%3A%2F%2Faccounts.firefox.com%2Foauth%2Fsuccess%2Fa2270f727f45f648"
            )
        )
        assertTrue(authUrl.contains("response_type=code"))
        assertTrue(authUrl.contains("access_type=offline"))
        assertTrue(authUrl.contains("code_challenge_method=S256"))
        assertTrue(authUrl.contains("state=${pkce.state}"))
        assertTrue(authUrl.contains("apps%2Fvpn"))
        assertFalse("service=sync hides Continue with Google", authUrl.contains("service=sync"))
        assertFalse("urn: redirect causes FxA Bad Request", authUrl.contains("urn%3A"))
        assertFalse("oauth_webchannel_v1 is not needed for a2270f727f45f648", authUrl.contains("oauth_webchannel_v1"))

        // Verify WebView fetch host rewrite avoids api.accounts.firefox.com Chrome-UA 406 block
        assertEquals(
            "https://oauth.accounts.firefox.com/v1/account/login?keys=false",
            FastlyChallengeSolver.webViewSafeUrl("https://api.accounts.firefox.com/v1/account/login?keys=false")
        )
        assertEquals(
            "https://vpn.mozilla.org/api/v1/fpn/token",
            FastlyChallengeSolver.webViewSafeUrl("https://vpn.mozilla.org/api/v1/fpn/token")
        )

        // Verify AccountSession backward compatibility with legacy sessions missing oauthClientId
        val legacyJson = """{"email":"a@b.com","uid":"u1","accessToken":"at","refreshToken":"rt","expiresAtEpochSec":12345}"""
        val legacySession = json.decodeFromString<AccountSession>(legacyJson)
        assertEquals("5882386c6d801776", legacySession.oauthClientId)
        val modernJson = """{"email":"a@b.com","uid":"u1","accessToken":"at","refreshToken":"rt","expiresAtEpochSec":12345,"oauthClientId":"a2270f727f45f648"}"""
        val modernSession = json.decodeFromString<AccountSession>(modernJson)
        assertEquals("a2270f727f45f648", modernSession.oauthClientId)
    }

    @Test
    fun api24Compat_alpnWireEncodingAndPureKotlinBase64MatchStandard() {
        val wireH2 = TlsAlpnCompat.encodeAlpnProtocolList("h2")
        assertEquals(listOf(2.toByte(), 'h'.code.toByte(), '2'.code.toByte()), wireH2.toList())

        val wireMulti = TlsAlpnCompat.encodeAlpnProtocolList("h2", "http/1.1")
        assertEquals(12, wireMulti.size)
        assertEquals(2.toByte(), wireMulti[0])
        assertEquals(8.toByte(), wireMulti[3])

        for (len in listOf(0, 1, 2, 3, 4, 15, 32, 64)) {
            val sample = ByteArray(len) { idx -> ((idx * 37 + 11) and 0xFF).toByte() }
            assertEquals(
                Base64.getEncoder().encodeToString(sample),
                FxACrypto.base64StandardEncode(sample)
            )
            val urlNoPad = FxACrypto.base64UrlNoPad(sample)
            assertEquals(
                Base64.getUrlEncoder().withoutPadding().encodeToString(sample),
                urlNoPad
            )
            assertEquals(sample.toList(), FxACrypto.base64UrlDecode(urlNoPad).toList())
        }
    }
}
