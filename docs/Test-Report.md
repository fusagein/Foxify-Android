# Foxify Android — گزارش تست و راستی‌آزمایی (Test & Verification Report)

- **شناسه بسته (`applicationId`):** `com.foxify.vpn`
- **نسخه مورد بررسی:** `1.0.0` (`versionCode = 6`)
- **تاریخ اجرا:** `2026-12-07`
- **فایل خروجی بررسی‌شده:** `Foxify.apk` (`SHA-256: bc46a4ccb5c19f8b09d58ce484e5ba62ea2b0a531d101f3fdc3dcf7f24ba447a`, `45,784,383 bytes`)

---

## ۱. تست‌های اجراشده و تأییدشده (Verified)

### ۱.۱ تست‌های واحد کاتلین (`./gradlew testDebugUnitTest`)
تمامی **۱۶ تست واحد JUnit** با موفقیت کامل (`failures = 0, errors = 0, skipped = 0`) اجرا شدند:
1. `fxaCrypto_derivesDeterministicAuthPwAndHawkHeader`: صحت مشتق‌سازی `quickStretch`، کلید `authPW`، امضای `Hawk` و `PKCE S256`.
2. `fxaCrypto_extractsJwtExpiryClaimSafely`: استخراج امن فیلد `exp` از توکن JWT.
3. `logSanitizer_redactsTokensJwtsHexAndEmails`: حذف کامل توکن‌های `Bearer`، رشته‌های JWT، کلیدهای هگز ۶۴ کاراکتری و ماسک کردن ایمیل کاربران.
4. `singBoxConfigBuilder_buildsValidHttp2ConnectAndTlsFragmentConfig`: صحت تولید پیکربندی JSON هسته برای `HTTP/2 CONNECT` و رد شدن نشانی ناامن `http://` در DoH سفارشی.
5. `serverDirectoryParser_normalizesRecommendedAndSkipsCatchAll`: پارس ساختار Remote Settings موزیلا و حذف سرورهای تکراری.
6. `edgeFallback_andPassRenewal_enforceBoundsAnd401Detection`: محدودیت حداکثر ۳ تلاش در اتصال اولیه و تشخیص خطای `401`/`429`.
7. `usageTracker_accumulatesSessionDeltasWithoutDoubleCounting`: ثبت دقیق تفاضل بایت‌های مصرفی در نشست‌های متوالی.
8. `i18nStrings_areConciseAndHaveZeroTrailingPeriods`: بررسی خودکار تمامی رشته‌های فارسی و انگلیسی برای اطمینان از کوتاه بودن، حداکثر ۵۲ کاراکتر و نداشتن نقطه پایانی.
9. `tablerIcons_parseAllUpstreamVectorPathsCleanly`: پارس و ساخت بدون خطای تمامی ۳۵ آیکون برداری اورجینال `@tabler/icons` (`24x24` شامل `brand-google`).
10. `dnsWireFallback_parsesQueryAndBuildsValidAResponse`: صحت پارس بسته پرس‌وجوی DNS و سنتز پاسخ استاندارد IPv4/A از نتایج رزولور سیستم.
11. `exitIpVerifier_reportsClearDetailOnInvalidLoopbackConfig`: ثبت پیام خطای شفاف در `VerificationResult` برای پیکربندی نامعتبر loopback.
12. `vpnServiceHelpers_stripAnsiAndDetectTlsResetFailures`: صحت پاک‌سازی کدهای رنگی ANSI، تشخیص خطاهای ریست/TLS و انتخاب آیکون نوتیفیکیشن (`ic_vpn_notification` در حالت قطع/اتصال اولیه و `ic_vpn_notification_connected` پس از اتصال).
13. `dnsWireFallback_validatesPublicAddressesAndEdgeHostsConfig`: رد کردن IPهای خصوصی/مسموم (`10.10.34.34`، `100.64.0.1`، `127.0.0.1`، `192.168.1.1`) و تأیید تولید سرور `edge-hosts` و `domain_resolver` در پیکربندی `sing-box`.
14. `fastlyChallengeSolver_parsesInitAndSolvesSha256Pow`: راستی‌آزمایی تشخیص صفحات چالش `/_fs-ch-*`، پارس هر دو فرمت ۲-آرگومانی و ۳-آرگومانی `init(...)` و حل دقیق پازل `SHA-256` PoW.
15. `controlPlaneCookieJar_andPinnedDns_maintainSessionConsistency`: تأیید اشتراک کوکی‌های دامنه‌پایه بین زیر‌دامنه‌های `firefox.com` در `SimpleCookieJar`، اولویت‌بندی IPv4 پیش از IPv6 در `PinnedSessionDns` و انتشار `InteractiveVerificationRequiredException` / `verificationUrl` در `VpnRuntimeBus`.
16. `browserOAuthUrl_andSameOriginWarmupUrls_avoidRedirectsAndEnableGoogleSignIn`: تأیید نقاط مبدأ هم‌ارز بدون ریدایرکت (`https://vpn.mozilla.org/__version__` و `/` برای زیر‌دامنه‌های `firefox.com`)، ساخت نشانی OAuth با `client_id=a2270f727f45f648` و `redirect_uri=https://accounts.firefox.com/oauth/success/a2270f727f45f648` بدون `service=sync` و `urn:`، بازنویسی `webViewSafeUrl` از `api.accounts.firefox.com` به `oauth.accounts.firefox.com` و سازگاری معکوس `oauthClientId` در `AccountSession`.

### ۱.۲ بررسی سلامت APK نهایی (`R8` + `apksigner` + `aapt2`)
- کامپایل نسخه Release با `OpenJDK 17.0.21.1` و `Android SDK Platform 35` و بهینه‌سازی با `R8` (`minifyReleaseWithR8` + `shrinkReleaseRes`) همراه با نگهداری `@JavascriptInterface` برای پل‌های `WebChannel` و `FoxifyFetchBridge` با موفقیت کامل انجام شد (`BUILD SUCCESSFUL`).
- امضای دیجیتال فایل `Foxify.apk` با `apksigner verify --verbose` تأیید شد (**APK Signature Scheme v2 = true** و **v3 = true**، گواهی ثابت `df931eca94f5b4101c05287096b27c0f8c6214c101875839aa642df072bb2be7`).
- خروجی `aapt2 dump badging` شناسه بسته `com.foxify.vpn` و نسخه `1.0.0` (`versionCode = 6`, `targetSdkVersion = 35`, `minSdkVersion = 24`) را تأیید کرد.
