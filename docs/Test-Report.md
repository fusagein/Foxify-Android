# Foxify Android — گزارش تست و راستی‌آزمایی (Test & Verification Report)

- **شناسه بسته (`applicationId`):** `com.foxify.vpn`
- **نسخه مورد بررسی:** `1.0.0` (`versionCode = 11`)
- **تاریخ اجرا:** `2026-12-31`
- **فایل خروجی بررسی‌شده:** `Foxify.apk` (`SHA-256: 767d4da91f4a5503321882cde959021d4a29f82c4487913c103ba7a637df0d1f`, `46,921,842 bytes`)

---

## ۱. تست‌های اجراشده و تأییدشده (Verified)

### ۱.۱ تست‌های هسته Go (`sing-box` + پچ `dynamic_bearer_token`)
- اجرای مستقیم `go test -v -ldflags="-checklinkname=0" -tags "with_clash_api,with_utls,with_low_memory,badlinkname,tfogo_checklinkname0" ./transport/http/... ./protocol/http/... ./experimental/libbox/...` با `Go 1.26.11` روی سورس پچ‌شده `SagerNet/sing-box` `testing` (`bbfdc9d`) + `sing-tun v0.9.7-0.20261207094018-decb0699c650`: **تمامی تست‌ها با موفقیت کامل پاس شدند** (شامل `bearer_token_test.go` و بستن نشست‌های دارای توکن منقضی/لغوشده).
- بازسازی کامل `/home/user/FoxifyAndroid/app/libs/libbox.aar` (`44 MiB`) برای هر سه معماری (`arm64-v8a`, `armeabi-v7a`, `x86_64`) با `Android NDK 28.0.13004108` و `gomobile v0.1.13` و تأیید سلامت آرشیو با `unzip -t` و وجود نماد `Java_io_nekohasekai_libbox_Libbox_setBearerToken`.

### ۱.۲ تست‌های واحد کاتلین (`./gradlew testDebugUnitTest`)
تمامی **۱۷ تست واحد JUnit** با موفقیت کامل (`failures = 0, errors = 0, skipped = 0`) اجرا شدند:
1. `fxaCrypto_derivesDeterministicAuthPwAndHawkHeader`: صحت مشتق‌سازی `quickStretch`، کلید `authPW`، امضای `Hawk` و `PKCE S256`.
2. `fxaCrypto_extractsJwtExpiryClaimSafely`: استخراج امن فیلد `exp` از توکن JWT.
3. `logSanitizer_redactsTokensJwtsHexAndEmails`: حذف کامل توکن‌های `Bearer`، رشته‌های JWT، کلیدهای هگز ۶۴ کاراکتری و ماسک کردن ایمیل کاربران.
4. `singBoxConfigBuilder_buildsValidHttp2ConnectAndTlsFragmentConfig`: صحت تولید پیکربندی JSON هسته برای `HTTP/2 CONNECT` (با پنجره‌های جریان `16 MB` / `32 MB`، `max_concurrent_streams: 100`، `idle_timeout: 120s`، `keep_alive_period: 20s`، `connect_timeout: 8s`، بخش `http_clients` و `route.default_http_client`، غیرفعال‌سازی `tun.platform.http_proxy.enabled`، اثرانگشت `utls: chrome`، `fragment_fallback_delay: 300ms`، رد UDP و `override_port: 443` برای FCM)، مقادیر پیش‌فرض `IPv4_ONLY` / `MTU 1280` / `GOOGLE` و رد شدن نشانی ناامن `http://` در DoH سفارشی.
5. `serverDirectoryParser_normalizesRecommendedAndSkipsCatchAll`: پارس ساختار Remote Settings موزیلا و حذف سرورهای تکراری.
6. `edgeFallback_andPassRenewal_enforceBoundsAnd401Detection`: محدودیت حداکثر ۳ تلاش در اتصال اولیه، تشخیص `401`/`429`، خطاهای فروپاشی `i/o timeout`، مستثنی کردن ریست تک‌سوکت محلی (`connection: report handshake success: go: connection reset by peer`)، تشخیص خطاهای مهندسی TUN (`go: write tun`/`go: read tun`) و تشخیص خطاهای درگاه `502`/`503`/`504` (`isUpstreamGatewayErrorLog`).
7. `usageTracker_accumulatesSessionDeltasWithoutDoubleCounting`: ثبت دقیق تفاضل بایت‌های مصرفی در نشست‌های متوالی.
8. `i18nStrings_areConciseAndHaveZeroTrailingPeriods`: بررسی خودکار تمامی رشته‌های فارسی و انگلیسی برای اطمینان از کوتاه بودن، حداکثر ۵۲ کاراکتر و نداشتن نقطه پایانی.
9. `tablerIcons_parseAllUpstreamVectorPathsCleanly`: پارس و ساخت بدون خطای تمامی ۳۵ آیکون برداری اورجینال `@tabler/icons` (`24x24` شامل `brand-google`).
10. `dnsWireFallback_parsesQueryAndBuildsValidAResponse`: صحت پارس بسته پرس‌وجوی DNS و سنتز پاسخ استاندارد IPv4/A از نتایج رزولور سیستم.
11. `exitIpVerifier_reportsClearDetailOnInvalidLoopbackConfig`: ثبت پیام خطای شفاف در `VerificationResult` برای پیکربندی نامعتبر loopback.
12. `vpnServiceHelpers_stripAnsiAndDetectTlsResetFailures`: صحت پاک‌سازی کدهای رنگی ANSI، تشخیص خطاهای ریست/TLS/تایم‌اوت/`HTTP 502` و انتخاب آیکون نوتیفیکیشن (`ic_vpn_notification` در حالت قطع/اتصال اولیه و `ic_vpn_notification_connected` پس از اتصال).
13. `dnsWireFallback_validatesPublicAddressesAndEdgeHostsConfig`: رد کردن IPهای خصوصی/مسموم (`10.10.34.34`، `100.64.0.1`، `127.0.0.1`، `192.168.1.1`) و تأیید تولید سرور `edge-hosts` و `domain_resolver` در پیکربندی `sing-box`.
14. `fastlyChallengeSolver_parsesInitAndSolvesSha256Pow`: راستی‌آزمایی تشخیص صفحات چالش `/_fs-ch-*`، پارس هر دو فرمت ۲-آرگومانی و ۳-آرگومانی `init(...)` و حل دقیق پازل `SHA-256` PoW.
15. `controlPlaneCookieJar_andPinnedDns_maintainSessionConsistency`: تأیید اشتراک کوکی‌های دامنه‌پایه بین زیر‌دامنه‌های `firefox.com` در `SimpleCookieJar`، اولویت‌بندی IPv4 پیش از IPv6 در `PinnedSessionDns` و انتشار `InteractiveVerificationRequiredException` / `verificationUrl` در `VpnRuntimeBus`.
16. `browserOAuthUrl_andSameOriginWarmupUrls_avoidRedirectsAndEnableGoogleSignIn`: تأیید نقاط مبدأ هم‌ارز بدون ریدایرکت (`https://vpn.mozilla.org/__version__` و `/` برای زیر‌دامنه‌های `firefox.com`)، ساخت نشانی OAuth با `client_id=a2270f727f45f648` و `redirect_uri=https://accounts.firefox.com/oauth/success/a2270f727f45f648` بدون `service=sync` و `urn:`، بازنویسی `webViewSafeUrl` از `api.accounts.firefox.com` به `oauth.accounts.firefox.com` و سازگاری معکوس `oauthClientId` در `AccountSession`.
17. `api24Compat_alpnWireEncodingAndPureKotlinBase64MatchStandard`: راستی‌آزمایی کدگذاری سیمی `ALPN` (`h2`, `http/1.1`) برای لایه `TlsAlpnCompat` و تطابق کامل پیاده‌سازی خالص Base64 (استاندارد و URL-safe بدون padding) در `FxACrypto` با `java.util.Base64`.

### ۱.۳ بررسی سلامت APK نهایی (`R8` + `apksigner` + ممیزی `api-versions.xml`)
- ممیزی بایت‌کد تمامی کلاس‌های کامپایل‌شده اپ و `libbox.aar` در برابر `platforms/android-35/data/api-versions.xml` انجام شد: هیچ فراخوانی حفاظت‌نشده بالاتر از `minSdk = 24` وجود ندارد و تمام APIهای سطح ۲۶ و ۲۹ (`NotificationChannel`، `DnsResolver`، `SSLParameters.setApplicationProtocols`، `startForeground(..., type)`) به‌درستی با گارد نسخه یا لایه سازگاری ایزوله شده‌اند.
- کامپایل نسخه Release با `OpenJDK 17.0.21.1` و `Android SDK Platform 35` و بهینه‌سازی با `R8` (`minifyReleaseWithR8` + `shrinkReleaseRes`) همراه با نگهداری `@JavascriptInterface` برای پل‌های `WebChannel` و `FoxifyFetchBridge` با موفقیت کامل انجام شد (`BUILD SUCCESSFUL`).
- امضای دیجیتال فایل `Foxify.apk` با `apksigner verify --verbose` تأیید شد (**APK Signature Scheme v2 = true** و **v3 = true**، گواهی ثابت `df931eca94f5b4101c05287096b27c0f8c6214c101875839aa642df072bb2be7`).
- شناسه بسته `com.foxify.vpn`، نسخه `1.0.0` (`versionCode = 11`)، `targetSdkVersion = 35` و `minSdkVersion = 24` در پیکربندی بیلد و خروجی نهایی تأیید شد.
