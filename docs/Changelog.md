# Foxify Android — تاریخچه تغییرات (Changelog)

## [1.0.0] (`com.foxify.vpn`, build 11) — 2026-12-31

### رفع ریشه‌ای توقف‌های متناوب و ریست دسته‌ای اتصالات (`report handshake success: go: connection reset by peer`)
- **رفع گلوگاه هم‌زمانی `http2client` در `SingBoxConfigBuilder.kt`:**
  - افزایش `max_concurrent_streams` روی `proxy-out` از `32` به `100` تا باز شدن هم‌زمان سوکت‌های متعدد مرورگر/اپ‌ها و DoH مجبور به صف طولانی `dialOffer` / `waitSettings` برای اتصال مجدد نشوند.
  - افزایش `idle_timeout` از `30s` به `120s` (و `keep_alive_period` به `20s`) برای جلوگیری از قطع و اتصال مکرر نشست‌های HTTP/2 و کاهش `connect_timeout` از `15s` به `8s` برای failover سریع‌تر روی IPهای کند.
  - افزودن `http_clients` (`default-http-client` با `engine: go`، `version: 2` و `utls: chrome`)، تنظیم `route.default_http_client = "default-http-client"` و غیرفعال‌سازی صریح `tun.platform.http_proxy.enabled = false` هماهنگ با معماری مرجع.
- **حذف ماندگار شدن خودکار TLS Fragmentation در `FoxifyVpnService.kt`:**
  - در `tryStartCandidate()`، fallback مربوط به TLS Fragmentation تنها برای همان تلاش/نشست اجرا می‌شود و دیگر `tlsFragmentEnabled = true` را برای همیشه در تنظیمات ذخیره نمی‌کند (تا Handshakeهای بعدی با تأخیر `300ms` کند نشوند).
- **جلوگیری از `ResetNetwork()` کاذب در تغییر فلگ metered شبکه (`FoxifyPlatformInterface.kt`):**
  - کلید تشخیص تغییر شبکه در `notifyBestPhysicalInterface()` به `${best.ifName}:$ifIndex` محدود شد تا تغییر وضعیت `isExpensive` روی همان اینترفیس فیزیکی باعث ریست شدن کل نشست‌های HTTP/2 نشود.
- **تست و بیلد نسخه ۱۱ (`FoxifyUnitTests.kt`, `app/build.gradle.kts`):**
  - به‌روزرسانی آزمون `singBoxConfigBuilder_buildsValidHttp2ConnectAndTlsFragmentConfig` (**۱۷ از ۱۷** پاس شده) و ارتقای `versionCode = 11` با امضای ثابت `df931eca94f5b4101c05287096b27c0f8c6214c101875839aa642df072bb2be7`.

---

## [1.0.0] (`com.foxify.vpn`, build 10) — 2026-12-31

### رفع ریشه‌ای سازگاری API سطح پایین اندروید (اندروید ۷ تا ۱۵ / API 24–35)
- **رفع خطای `NoSuchMethodError: SSLParameters.setApplicationProtocols` در اندروید زیر ۱۰ (`TlsAlpnCompat.kt`, `ControlPlaneHttp.kt`, `DiagnosticsRunner.kt`):**
  - متدهای `SSLParameters.setApplicationProtocols` و `SSLSocket.getApplicationProtocol` تنها از اندروید ۱۰ (API 29) به فریم‌ورک اضافه شده‌اند و فراخوانی مستقیم آن‌ها روی اندروید ۷–۹ خطای `NoSuchMethodError` (از نوع `LinkageError` که با `catch (_: Exception)` گرفته نمی‌شد) ایجاد کرده و اتصال را در لحظه با وضعیت `Failed` متوقف می‌کرد.
  - پیاده‌سازی لایه سازگاری `TlsAlpnCompat`: در API 29+ از API رسمی داخل `@RequiresApi(29)` استفاده می‌کند و در API 24–28 از طریق Reflection امن Conscrypt (`setUseSessionTickets`، `setHostname`، `setAlpnProtocols` و `getAlpnSelectedProtocol`) پروتکل `ALPN h2` را تنظیم و بررسی می‌کند، همراه با `catch (_: Throwable)` در پروب اتصال.
- **حذف وابستگی‌های API 26 (`java.time.*` و `java.util.Base64`) برای پشتیبانی کامل از اندروید ۷.۰ و ۷.۱ (`UsageTracker.kt`, `FxACrypto.kt`):**
  - جایگزینی `java.time.*` در `UsageTracker.kt` با `java.util.Calendar` / `TimeZone` / `SimpleDateFormat` (API 1+) برای جلوگیری از `NoClassDefFoundError` در API 24–25.
  - جایگزینی `java.util.Base64` در `FxACrypto.kt` با پیاده‌سازی خالص کاتلین مطابق RFC 4648 (استاندارد و URL-safe بدون padding) با حفظ سازگاری کامل در تست‌های JVM و اندروید API 24+.
- **ایزوله‌سازی `@RequiresApi(29)` برای `DnsResolver` و پشتیبانی DoH در اندروید زیر ۱۰ (`FoxifyPlatformInterface.kt`):**
  - جداسازی کامل ارجاع‌های `android.net.DnsResolver` به درون `Api29DnsResolver` و افزودن fallback خودکار به DoH در متد `lookup(...)` (مسیر فعال روی API 24–28).
- **تست، بازبینی بایت‌کد `api-versions.xml` و ساخت نسخه ۱۰ (`FoxifyUnitTests.kt`, `app/build.gradle.kts`):**
  - ممیزی کامل تمام کلاس‌های کامپایل‌شده و `libbox.aar` در برابر `api-versions.xml` (صفر فراخوانی حفاظت‌نشده بالاتر از API 24)، افزودن آزمون واحد `api24Compat_alpnWireEncodingAndPureKotlinBase64MatchStandard` (**۱۷ از ۱۷** پاس شده)، و ارتقای `versionCode = 10` با حفظ کلید امضای دائمی.

---

## [1.0.0] (`com.foxify.vpn`, build 9) — 2026-12-07

### رفع حلقه خودتخریب `resetNetwork()` در `FoxifyVpnService` و `PassRenewalPolicy`
- **جداسازی کامل خطاهای ریست سوکت محلی اپلیکیشن‌ها از فروپاشی تونل HTTP/2 (`PassRenewalPolicy.kt`):**
  - بررسی دقیق کد `sing-tun` (`stack_go_tcp_input.go` / `stack_go_conn.go`) و `route/conn.go` نشان داد خطای `connection: report handshake success: go: connection reset by peer` فقط به معنای بستن/لغو تک‌سوکت محلی توسط اپلیکیشن اندروید (مانند Happy Eyeballs / پیش‌اتصال مرورگر) است و نشانه‌ای از قطع نشست HTTP/2 نیست. تطبیق اشتباه این خطا در بیلد ۸ باعث می‌شد هر ۱۲–۱۹ ثانیه `commandServer.resetNetwork()` فراخوانی شود و تمام اتصالات فعال کاربر (`connectionManager.CloseAll()`) قطع شوند. این الگو صریحاً از `isTunnelCollapseErrorLog` مستثنی شد.
- **راستی‌آزمایی واقعی پیش از بازنشانی تونل (`FoxifyVpnService.kt`):**
  - در `startConnectionWatchdog()` پیش از اجرای `recoverActiveTunnel()` و `commandServer.resetNetwork()` (به‌جز خطای `401`)، ابتدا پروب واقعی `verifyTunnelConnectivity` اجرا می‌شود؛ در صورت برقراری ترافیک (`HTTP 200`) نشست HTTP/2 سالم حفظ شده و اتصالات فعال قطع نمی‌شوند.
- **تست و نسخه (`FoxifyUnitTests.kt`, `app/build.gradle.kts`):**
  - افزودن آزمون صریح برای عدم تحریک بازیابی روی `connection: report handshake success: go: connection reset by peer` (۱۶ از ۱۶ پاس شده) و ارتقای `versionCode = 9` با حفظ کلید امضای دائمی.

---

## [1.0.0] (`com.foxify.vpn`, build 8) — 2026-12-07

### ارتقای هسته شبکه `sing-box` / `sing-tun` (رفع ریشه‌ای `connection: report handshake success: go: connection reset by peer` و کندی/انجماد پس از اتصال)
- **بازسازی کامل `libbox.aar` از آخرین شاخه رسمی `SagerNet/sing-box` `testing` (`bbfdc9d`, کامپایل با `Go 1.26.11`):**
  - ارتقای موتور زیرین به **`sing-tun v0.9.7-0.20261207094018-decb0699c650`** شامل رفع باگ‌های بحرانی هم‌زمانی پشته `go` TUN (`ENOBUFS`/`ENOMEM`، ارجاعات آزادشده بافر، تنظیم اجباری `O_NONBLOCK` روی توصیف‌گر TUN خارجی اندروید و مدیریت خطای `EPERM` در offload لینوکس) و رفع اشکال راه‌اندازی کلاینت HTTP/2 و آزادسازی رزرواسیون جریان در `sing-box` (`4c94bf5`) و بهبود مسیریابی TUN اندروید (`c02ac00`).
  - اعمال پچ کامل `dynamic_bearer_token` + `Libbox.setBearerToken` روی فایل‌های هسته (`scripts/patches/sing-box-dynamic-bearer-token.patch`) همراه با بستن فوری نشست‌های HTTP/2 هنگام ابطال توکن و حفظ ۳ معماری `arm64-v8a`، `armeabi-v7a` و `x86_64`.
- **حذف متد منسوخ `useProcFS()` در `FoxifyPlatformInterface.kt`:**
  - هم‌راستاسازی کامل رابط بومی اندروید با API به‌روزشده `PlatformInterface` در `SagerNet/sing-box` `testing`.
- **نگهداری زنده پردازنده، حذف توقف در حالت Doze و پایش فعال سلامت مسیر پروکسی (`FoxifyVpnService.kt`, `PassRenewalPolicy.kt`):**
  - افزودن **`PowerManager.PARTIAL_WAKE_LOCK`** (`Foxify:VpnCpuWakeLock`) در کنار `WifiLock` (و آزادسازی قطعی هنگام قطع اتصال) جهت جلوگیری از خوابیدن پشته شبکه Go هنگام خاموش شدن صفحه.
  - حذف فراخوانی `srv.pause()` هنگام ورود سیستم به Doze تا هسته در پس‌زمینه منجمد نشود؛ در خروج از Doze، `wake()` و `resetNetwork()` به همراه پروب فوری اجرا می‌شود.
  - افزودن **پروب فعال ۳۰ ثانیه‌ای سلامت مسیر پروکسی** در `startConnectionWatchdog()` (فقط هنگام وجود شبکه فیزیکی) با بازیابی خودکار پس از ۲ خطای پیاپی، به‌طوری که وضعیت اتصال هرگز به‌شکل کاذب «متصل» باقی نماند.
  - گسترش تشخیص فروپاشی تونل در `PassRenewalPolicy.isTunnelCollapseErrorLog` برای خطاهای `connection: report handshake success:` و خطاهای بحرانی `go: connection reset by peer` / `go: write tun` / `go: read tun`.
- **حفظ نسخه و آپدیت مستقیم (`app/build.gradle.kts`):**
  - حفظ `versionName = "1.0.0"` و ارتقای `versionCode = 8` با همان کلید امضای دائمی (`df931eca94f5b4101c05287096b27c0f8c6214c101875839aa642df072bb2be7`).

---

## [1.0.0] (`com.foxify.vpn`, build 7) — 2026-12-07

### رفع ریشه‌ای کندی شدید پس از اتصال و خطاهای `502 Bad Gateway`
- **رفع سیاه‌چاله مسیریابی DNS در رابط TUN اندروید (`FoxifyPlatformInterface.kt`):**
  - افزودن مسیر صریح `/32` (و `/128` برای IPv6) روی تمامی نشانی‌های DNS رابط TUN (`172.19.0.2/32` و `fdfe:dcba:9876::2/128`) پس از بارگذاری `inet4RouteRange`/`inet6RouteRange` در `openTun()`: پیش از این، فعال بودن `bypassLan` رنج `172.16.0.0/12` را در `route_exclude_address` قرار می‌داد و `172.19.0.2` را از جدول مسیر TUN حذف می‌کرد که باعث تایم‌اوت DNS سیستم روی برنامه‌ها می‌شد در حالی که پروب `loopback` سبز می‌ماند.
  - سرکوب سریع و بدون اتلاف وقت درخواست‌های `AAAA` در `local-dns` هنگام فعال بودن `IPv4 only` و فراخوانی `VpnService.setUnderlyingNetworks(...)` هنگام باز شدن TUN و تغییر شبکه فیزیکی.
- **بهینه‌سازی کامل HTTP/2 CONNECT، اثرانگشت TLS و قوانین مسیریابی (`SingBoxConfigBuilder.kt`):**
  - تنظیم پنجره‌های جریان و چندگانه‌سازی HTTP/2 متناسب با مسیرهای پرپینگ و ناپایدار: `"max_concurrent_streams": 32`، `"stream_receive_window": "16 MB"`، `"connection_receive_window": "32 MB"`، `"keep_alive_period": "15s"`، `"idle_timeout": "30s"` و `"connect_timeout": "15s"` (رفع پارگی زودهنگام اتصال در نوسانات موبایل).
  - فعال‌سازی `"utls": { "enabled": true, "fingerprint": "chrome" }` روی خروجی `proxy-out` (کامپایل‌شده با تگ `with_utls` در `libbox.aar`) و افزودن `"fragment_fallback_delay": "300ms"` در حالت `TLS Fragment`.
  - مسدودسازی فوری UDP غیردی‌ان‌اس (`{"network": "udp", "action": "reject"}` جهت سوئیچ آنی مرورگرها از QUIC به HTTPS/TCP بدون گیرکردن) و هدایت پورت‌های پوش اندروید `5228–5230` (`mtalk.google.com` و دامنه‌های گوگل) با `"override_port": 443` برای جلوگیری از خطاهای `502 Bad Gateway` در پروکسی Fastly.
- **پیش‌تنظیم بهینه شبکه موبایل و مهاجرت یک‌باره (`Models.kt`, `FoxifyStore.kt`):**
  - تغییر مقادیر پیش‌فرض به `IPv4 only` (حذف `502`های IPv6 در Fastly)، `MTU = 1280` (جلوگیری از سیاه‌چاله PMTU در شبکه همراه) و `Google DoH (8.8.8.8)` همراه با مهاجرت یک‌باره برای کاربرانی که در بیلدهای قبلی تنظیمات پیش‌فرض دست‌نخورده داشتند.
- **انتخاب هوشمند لبه با تست واقعی `TLS + ALPN h2`، چرخش IP و پایش `502` (`ControlPlaneHttp.kt`, `ServerDirectoryRepository.kt`, `ExitIpVerifier.kt`, `PassRenewalPolicy.kt`, `FoxifyVpnService.kt`):**
  - ارتقای `resolveEdgeHostPreconnect` به ادغام هم‌زمان DoH (`8.8.8.8` و `1.1.1.1`) و DNS سیستم + استخر تکمیلی Anycast Fastly (`23.235.42.x`) برای `p.m1.fastly-masque.net` و رتبه‌بندی نامزدها بر اساس تست واقعی `TLS + ALPN h2` (`measureBestEdgeTlsH2Ms`) به‌جای TCP SYN-ACK خام.
  - ارتقای `ExitIpVerifier` به راستی‌آزمایی انتقال واقعی بدنه داده (`cp.cloudflare.com/cdn-cgi/trace` و `detectportal.firefox.com/canonical.html`)، افزودن `WifiLock` (`WAKE_LOCK` در `AndroidManifest.xml`)، ردیابی IPهای معیوب (`failedEdgeIps`) و پایش هوشمند خطاهای `502/503/504` / `GOAWAY` در `PassRenewalPolicy` و `FoxifyVpnService`.
- **حفظ نسخه و آپدیت مستقیم (`app/build.gradle.kts`):**
  - حفظ `versionName = "1.0.0"` و ارتقای `versionCode = 7` با همان کلید امضای دائمی (`df931eca94f5b4101c05287096b27c0f8c6214c101875839aa642df072bb2be7`).

---

## [1.0.0] (`com.foxify.vpn`, build 6) — 2026-12-07

### رفع ریشه‌ای خطای `Bad Request: Invalid query parameter` در ورود با مرورگر/جیمیل، رفع خرابی ورود عادی و حذف متن زرد کارت حساب
- **رفع ریشه‌ای خطای `Bad Request: Invalid query parameter` در ورود با مرورگر و «ادامه با جیمیل» (`FirefoxAccountsClient.kt`, `AccountSignInSheet.kt`, `Models.kt`, `MainViewModel.kt`):**
  - جایگزینی کلاینت `5882386c6d801776` و `redirect_uri=urn:ietf:wg:oauth:2.0:oob:oauth-redirect-webchannel` (که توسط سرور `accounts.firefox.com/authorization` با `Bad Request: Invalid query parameter` رد می‌شد) با کلاینت رسمی **Firefox for Android (`a2270f727f45f648`)** و نشانی استاندارد `https://accounts.firefox.com/oauth/success/a2270f727f45f648` بدون `service=sync` و بدون `context=oauth_webchannel_v1`.
  - اصلاح مبادله کد OAuth و تمدید توکن روی `/v1/token` (`oauth.accounts.firefox.com` با پشتیبان `api.accounts.firefox.com`) به فرمت استاندارد `application/x-www-form-urlencoded` (RFC 6749 همراه با `redirect_uri`) و ذخیره `oauthClientId` صادرکننده در `AccountSession` برای تمدید و ابطال دقیق توکن.
  - رصد سه‌گانه ریدایرکت موفقیت (`shouldOverrideUrlLoading` + `onPageStarted` + `doUpdateVisitedHistory`)، محدودکردن کلیک خودکار گوگل به دکمه‌های واقعی Google در صفحه ورود، و پاک‌سازی کوکی‌ها و `WebStorage` مرورگر هنگام خروج از حساب (`clearBrowserSession`).
- **رفع ریشه‌ای شکست ورود عادی با ایمیل و رمز عبور (`FirefoxAccountsClient.kt`, `FastlyChallengeSolver.kt`, `MainViewModel.kt`):**
  - شناسایی و رفع علت مسدودسازی `HTTP 406` بدون بدنه در `POST https://api.accounts.firefox.com/v1/account/login` هنگام اجرای درخواست از `WebView` (User-Agent کرومیوم در `api.accounts.firefox.com` همیشه `406` می‌گرفت): اکنون تمام درخواست‌های احراز هویت به صورت خودکار بین `api.accounts.firefox.com` و سرور هم‌تراز `oauth.accounts.firefox.com` (که در همه UAها پاسخ می‌دهد) جابه‌جا می‌شوند و درخواست‌های `WebView fetch()` همیشه به `oauth.accounts.firefox.com` هدایت می‌شوند (`webViewSafeUrl`).
  - ارتقای مسیر صدور توکن پس از ورود با رمز عبور/2FA به استاندارد `Hawk POST /v1/oauth/authorization` (`a2270f727f45f648` + PKCE `S256`) و `/v1/token` فرمی (با حفظ `/v1/oauth/token` به‌عنوان پشتیبان) و باز شدن خودکار پنجره تأیید تعاملی Fastly در صورت نیاز هنگام ورود با رمز عبور.
- **اصلاح کارت حساب در تنظیمات (`SettingsScreen.kt`):**
  - حذف کامل نوشته زردرنگ وضعیت (`statusNote`) داخل کارت حساب کاربری در تب تنظیمات.
- **حفظ نسخه و آپدیت مستقیم (`app/build.gradle.kts`):**
  - حفظ `versionName = "1.0.0"` و ارتقای `versionCode = 6` با همان کلید امضای دائمی (`df931eca94f5b4101c05287096b27c0f8c6214c101875839aa642df072bb2be7`).

---

## [1.0.0] (`com.foxify.vpn`, build 5) — 2026-12-07

### رفع ریشه‌ای حلقه خطای تأیید ضد ربات Fastly و افزودن «ادامه با جیمیل» (`Continue with Gmail`)
- **رفع علت اصلی حلقه `InteractiveVerificationRequiredException` در `vpn.mozilla.org` (`FastlyChallengeSolver.kt`, `GuardianClient.kt`, `FirefoxAccountsClient.kt`, `MainActivity.kt`):**
  - جایگزینی آدرس ریشه `https://vpn.mozilla.org/` (که با `HTTP 301` به `www.mozilla.org/products/vpn/` ریدایرکت می‌شد و باعث شکست CORS در `fetch()` هم‌مبدأ و خروج پنجره تأیید از مبدأ موزیلا می‌شد) با آدرس سبک و هم‌مبدأ `https://vpn.mozilla.org/__version__` (و `/` برای دامنه‌های `oauth` / `api` / `profile.accounts.firefox.com`).
  - افزودن اولویت چسبنده `WebView` به‌ازای هر میزبان (`preferWebViewHosts`): به‌محض موفقیت درخواست در نشست Chromium یا اتمام پنجره تأیید تعاملی، درخواست‌های بعدی Guardian و OAuth مستقیماً از شبکه `WebView` اجرا می‌شوند تا `OkHttp` دوباره با `HTTP 406` حلقه ایجاد نکند.
  - افزایش مهلت نشستن چالش جاوااسکریپتی Fastly (`14s` با بررسی `document.readyState === 'complete'` و `window.location.hostname`)، حل خودکار چالش اختصاصی مسیر `/api/v1/fpn/token` در همان `WebView` و محدودکردن باز شدن خودکار پنجره تأیید به حداکثر یک‌بار در هر تلاش اتصال.
- **افزودن ورود با گوگل / جیمیل (`Continue with Gmail`) در جریان رسمی OAuth موزیلا (`AccountSignInSheet.kt`, `FirefoxAccountsClient.kt`, `MainViewModel.kt`, `TablerIcons.kt`, `FoxifyStrings.kt`):**
  - مهاجرت مرورگر ورود از `fx_desktop_v3&service=sync` (که دکمه گوگل را در `accounts.firefox.com` مخفی می‌کرد) به جریان `oauth_webchannel_v1` (`client_id=5882386c6d801776` با PKCE `S256` بدون `service=sync`) همراه با پشتیبانی مستقیم از `fxaccounts:oauth_login` (`code`/`state`) و دریافت پروفایل کاربر.
  - افزودن دکمه اختصاصی **«ادامه با جیمیل / Continue with Gmail»** (با آیکون `TablerIcons.BrandGoogle`) و فعال‌سازی خودکار ورود گوگل، همراه با `androidx.webkit` (`WebSettingsCompat.setRequestedWithHeaderOriginAllowList` برای حذف `X-Requested-With`)، پاک‌سازی `; wv` از `User-Agent` و پشتیبانی از پاپ‌آپ‌های `onCreateWindow` جهت جلوگیری از خطای `403 disallowed_useragent` گوگل.
- **حفظ نسخه و آپدیت مستقیم (`app/build.gradle.kts`):**
  - حفظ `versionName = "1.0.0"` و ارتقای `versionCode = 5` با همان کلید امضای دائمی (`df931eca94f5b4101c05287096b27c0f8c6214c101875839aa642df072bb2be7`).

---

## [1.0.0] (`com.foxify.vpn`, build 4) — 2026-12-07

### رفع قطعی وسط اتصال (`http2: client connection force closed via ClientConn.Close` / توقف DNS)
- **افزودن HTTP/2 Keepalive و TCP Keepalive به پیکربندی هسته (`SingBoxConfigBuilder.kt`):**
  - تنظیم `"keep_alive_period": "20s"` (`ReadIdleTimeout`)، `"idle_timeout": "10s"` (`PingTimeout`)، `"connect_timeout": "12s"`، `"tcp_keep_alive": "25s"` و `"tcp_keep_alive_interval": "10s"` روی خروجی `proxy-out` (`HTTP/2 CONNECT`) جهت جلوگیری از قطع خاموش سوکت در NAT اپراتور و شناسایی سریع اتصالات نیمه‌باز پیش از گیرکردن ترافیک و DNS.
  - افزودن `"timeout": "6s"`، `"cache_capacity": 4096` و `"optimistic": { "enabled": true, "timeout": "1h" }` به بخش `dns` برای پاسخ فوری به دامنه‌های کش‌شده و جلوگیری از قفل شدن ۱۰ ثانیه‌ای استعلام‌های DoH.
- **موتور بازیابی خودکار وسط اتصال و جابه‌جایی سرور (`FoxifyVpnService.kt`, `PassRenewalPolicy.kt`, `ExitIpVerifier.kt`):**
  - افزودن پایشگر لحظه‌ای خطاهای فروپاشی تونل در لاگ هسته (`PassRenewalPolicy.isTunnelCollapseErrorLog`: خطاهای `ClientConn.Close`، `client connection lost`، `EOF` و خطای DNS) و پایش توقف جریان ورودی (`watchdogJob`).
  - بازیابی سریع درجا با `commandServer.resetNetwork()` و تمدید احتمالی توکن Guardian بدون قطع رابط TUN؛ و در صورت عدم پاسخ سرور فعلی، تغییر خودکار به سرور لبه جایگزین (`startOrReloadService` با پیش‌رزولوشن تازه DNS).
- **حفظ نسخه و آپدیت مستقیم (`app/build.gradle.kts`):**
  - حفظ `versionName = "1.0.0"` و ارتقای `versionCode = 4` با همان کلید امضای دائمی (`df931eca94f5b4101c05287096b27c0f8c6214c101875839aa642df072bb2be7`).

---

## [1.0.0] (`com.foxify.vpn`, build 3) — 2026-12-06

### رفع کامل خطای `Mozilla bot protection requested interactive verification` روی اینترنت همراه ایران
- **اصلاح ترتیب `User-Agent` و افزودن Fetch Metadata در حلگر Fastly (`FastlyChallengeSolver.kt`, `FirefoxAccountsClient.kt`, `GuardianClient.kt`):**
  - رفع مشکل ارسال `Mozilla/5.0 ... Firefox/...` بدون هدرهای `Sec-Fetch-*` و `client_data: "{}"` که باعث ارتقای خودکار چالش Fastly به `"ty": "captcha"` روی IPهای موبایل ایران می‌شد؛ اکنون حلگر ابتدا از `User-Agent` رسمی `MozillaVPN/2.24.0` همراه با `client_data` معتبر استفاده می‌کند.
  - حذف تغییر نام `User-Agent` مرورگر از `WebView` مخفی Fastly (حفظ `User-Agent` واقعی Chromium جهت تطابق ۱۰۰٪ بین اثرانگشت TLS/JA4 و V8).
- **افزودن لایه `Chromium WebView fetch()` هم‌مبدأ (`executeViaWebViewFetch`):**
  - در صورت مسدود شدن درخواست‌های OkHttp روی IPهای موبایل به‌دلیل اثرانگشت TLS، درخواست‌های `OAuth /v1/token` و `Guardian /api/v1/fpn/*` مستقیماً از داخل شبکه Chromium `WebView` و با کوکی‌های `CookieManager` اجرا می‌شوند.
- **پنجره تأیید امنیتی تعاملی درون‌برنامه‌ای (`InteractiveVerificationDialog`, `FoxifyVpnService.kt`, `HomeScreen.kt`, `MainActivity.kt`):**
  - در صورتی که Fastly بر روی IP اپراتور صراحتاً کپچای تعاملی درخواست کند، پنجره «تأیید امنیتی موزیلا» به‌صورت خودکار (و همچنین با دکمه «تأیید» روی بنر خطا) باز می‌شود، کوکی‌های تاییدشده به `SimpleCookieJar` منتقل شده و اتصال VPN به‌طور خودکار از سر گرفته می‌شود.
- **حفظ نسخه و آپدیت مستقیم (`app/build.gradle.kts`):**
  - حفظ `versionName = "1.0.0"` و ارتقای `versionCode = 3` با همان کلید امضای دائمی (`df931eca94f5b4101c05287096b27c0f8c6214c101875839aa642df072bb2be7`).

---

## [1.0.0] (`com.foxify.vpn`) — 2026-12-06

### رفع کامل خطای `HTTP 406` (محافظت ضد ربات Fastly موزیلا) و افزودن ورود با مرورگر
- **حل خودکار چالش ضد ربات Fastly (`FastlyChallengeSolver.kt`):**
  - تشخیص پاسخ‌های `HTTP 406` و صفحات چالش `/_fs-ch-*` در تمامی مسیرهای احراز هویت موزیلا (`oauth.accounts.firefox.com`، `api.accounts.firefox.com`، `accounts.firefox.com`) و سرویس Guardian (`vpn.mozilla.org`).
  - پیاده‌سازی حلگر کامل PoW (`SHA-256` 2-کاراکتری)، `PAT`، و `clientmetrics` همراه با ارسال تا ۸ دور `fst-post-back`، نصب کوکی‌های مجوز روی دامنه اصلی `firefox.com` و ساب‌دامین‌های هدف، و همگام‌سازی دوطرفه با `CookieManager` اندروید.
  - افزودن پشتیبان خودکار `WebView` مخفی (Chromium TLS/V8) برای IPهای موبایل که چالش آن‌ها نیازمند اثرانگشت واقعی مرورگر باشد.
- **ثبات IP نشست و مدیریت کوکی در شبکه LTE دوپروتکلی (`ControlPlaneHttp.kt`):**
  - افزودن `SimpleCookieJar` و `PinnedSessionDns` (اولویت IPv4 پیش از IPv6 با کش ۶۰ ثانیه‌ای) جهت جلوگیری از تغییر تصادفی IP خروجی بین حل چالش Fastly و ارسال درخواست‌های OAuth/Guardian روی شبکه‌های موبایل ایران.
  - تنظیم پویا و دقیق `User-Agent` مطابق نسخه اندروید دستگاه (`Build.VERSION.RELEASE`) به همراه هدرهای رسمی مرورگر Firefox Mobile.
- **یکپارچه‌سازی حل چالش در تمدید توکن و Guardian (`FirefoxAccountsClient.kt`, `GuardianClient.kt`):**
  - حل خودکار `HTTP 406` هنگام تمدید `refresh_token` روی `/v1/token` (دقیقاً عامل خطای گزارش‌شده هنگام زدن دکمه Connect)، تولید امضای تازه `Hawk` در هر تلاش مجدد، و افزودن حل چالش ۵-مرحله‌ای برای `vpn.mozilla.org/api/v1/fpn/*`.
- **افزودن ورود با مرورگر درون‌برنامه‌ای (`AccountSignInSheet.kt`, `MainViewModel.kt`, `proguard-rules.pro`):**
  - افزودن دکمه **«ورود با مرورگر (پیشنهادی)»** با `WebView` اختصاصی و پل کامل `WebChannel` (`fxaccounts:fxa_status`، `fxaccounts:can_link_account`، `fxaccounts:login` / `oauth_login`) در کنار فرم ایمیل و رمز عبور، همراه با حفظ متد `@JavascriptInterface` در قوانین `R8/ProGuard`.
- **نسخه و امضای سازگار با آپدیت مستقیم (`app/build.gradle.kts`):**
  - تنظیم `versionName = "1.0.0"` و `versionCode = 2` (با حفظ `applicationId = "com.foxify.vpn"` و همان کلید امضای دائمی `df931eca94f5b4101c05287096b27c0f8c6214c101875839aa642df072bb2be7`).

---

## [1] (`com.foxify.vpn`) — 2026-12-05

### تغییر شناسه برنامه، آیکون جدید، وضعیت اعلان پویا و پاورقی تنظیمات
- **تغییر شناسه برنامه و نسخه (`app/build.gradle.kts`, `FoxifyVpnService.kt`, `SingBoxConfigBuilder.kt`):**
  - تغییر `applicationId` به `com.foxify.vpn` و تنظیم نسخه روی `versionName = "1"` (`versionCode = 1`).
- **بروزرسانی آیکون برنامه (`mipmap-*`, `ic_launcher_foreground_fox.png`, `foxify_brand_icon.png`):**
  - جایگزینی آیکون پیش‌فرض با تصویر جدید ارسال‌شده (`Foxify_icon-2.png`) در تمام چگالی‌ها، آیکون گرد و Adaptive Icon.
- **آیکون پویا برای اعلان سرویس VPN در نوار وضعیت (`FoxifyVpnService.kt`, `ic_vpn_notification.xml`, `ic_vpn_notification_connected.xml`):**
  - در حالت در حال اتصال / پیش از اتصال، آیکون نوار وضعیت به‌صورت **سپر خالی** (`ic_vpn_notification`) نمایش داده می‌شود.
  - پس از برقراری کامل اتصال (`CONNECTED`)، آیکون نوار وضعیت به **سپر با تیک** (`ic_vpn_notification_connected`) تغییر می‌یابد.
- **اصلاحات تب تنظیمات (`SettingsScreen.kt`, `MainActivity.kt`):**
  - حذف دکمه `Check` از کارت حساب کاربری در تنظیمات.
  - افزودن پاورقی در پایین‌ترین بخش تب تنظیمات شامل نام برنامه **Foxify** همراه با بدج **BETA** در کنار آن و متن **`Made By PICXY Team`** در زیر آن.

---

## [1.0.7-beta] — 2026-12-04

### هم‌ردیف‌سازی دکمه‌های صفحه سرورها و حذف تکرار در اعلان VPN
- **انتقال دکمه‌های `Ping` و `Refresh` به ردیف مرتب‌سازی (`ServersScreen.kt`):**
  - حذف دکمه‌ها از کنار عنوان `Servers` و قرارگیری یکپارچه هر سه دکمه (`Sort`، `Ping`، `Refresh`) در یک سطر با عرض متوازن زیر نوار جست‌وجو.
- **حذف تکرار نام کشور در اعلان سرویس VPN (`FoxifyVpnService.kt`):**
  - در صورت برابر بودن نام شهر و کشور (مانند `Netherlands`)، متن اعلان به‌جای `Connected · Netherlands · Netherlands` به‌شکل یکتا (`Connected · Netherlands`) نمایش داده می‌شود.

---

## [1.0.6-beta] — 2026-12-04

### اصلاحات رابط کاربری و بهبود لاگ‌گیری
- **حذف لوگو و عنوان از صفحه اتصال (`HomeScreen.kt`):**
  - حذف ردیف سرصفحه (آیکون و نام «Foxify») از تب اتصال برای چیدمان خلوت‌تر.
- **بزرگ‌تر شدن دکمه‌ها و یک‌دکمه‌ای شدن مرتب‌سازی در صفحه سرورها (`ServersScreen.kt`):**
  - افزایش ابعاد دکمه‌های `Ping` و `Refresh` (`14sp`، آیکون `17dp`، حاشیه داخلی `14dp x 9dp`).
  - ادغام دو دکمه مرتب‌سازی (`Ping` و `Name`) در **یک دکمه واحد** که با هر کلیک بین مرتب‌سازی بر اساس پینگ و نام جابه‌جا می‌شود.
- **سفید شدن متن کارت بزرگ بخش آمار (`FoxifyTheme.kt`, `StatsActivityScreen.kt`):**
  - تعریف صریح `headlineLarge` با رنگ سفید (`FoxifyColors.TextPrimary`) در تم برنامه و اعمال آن روی مقدار ترافیک کارت بزرگ در `StatsActivityScreen.kt` (رفع سیاه دیده شدن متن روی پس‌زمینه تیره).
- **بسته بودن تمام منوهای تنظیمات به‌صورت پیش‌فرض (`SettingsScreen.kt`):**
  - تنظیم `initiallyExpanded = false` برای تمام گروه‌های تنظیمات.
- **رفع برچسب اشتباه `[ERROR]` برای لاگ‌های `DEBUG ... NOERROR` (`FoxifyVpnService.kt`):**
  - جلوگیری از تطابق زیررشته `"ERROR"` درون کلمه `"NOERROR"` در خطوط `DEBUG`.

---

## [1.0.5-beta] — 2026-12-04

### رفع کامل خطای `lookup <edge>: empty result` در هسته و افزودن پیش‌رزولوشن DoH
- **پیش‌رزولوشن سرور لبه پیش از راه‌اندازی TUN (`ControlPlaneHttp.kt`, `SingBoxConfigBuilder.kt`, `FoxifyVpnService.kt`):**
  - پیش از باز شدن اینترفیس TUN، نشانی سرور لبه (مانند `vie63.m1.fastly-masque.net`) از طریق رزولور سیستم و با پشتیبان DoH تمیز (`https://1.1.1.1/dns-query` و `https://8.8.8.8/resolve` با فیلتر IPهای مسموم/خصوصی در `DnsWireFallback.isValidPublicAddress`) به IP واقعی تبدیل و از طریق سرور داخلی `"type": "hosts"` (`edge-hosts`) به `proxy-out` تزریق می‌شود تا هسته هرگز با `lookup ...: empty result` متوقف نشود.
- **اصلاح ریشه‌ای `local-dns` در اندروید (`FoxifyPlatformInterface.kt`, `DnsWireFallback.kt`):**
  - استفاده از `DnsResolver.FLAG_NO_CACHE_LOOKUP` برای جلوگیری از خواندن پاسخ‌های خالی کش‌شده در `netd`.
  - در صورت بازگشت هر کد خطای غیردرست (`rcode != 0`) یا پاسخ خالی برای رکوردهای آدرس (`extractAnswerCount(answer) == 0`)، زنجیره بازگشت خودکار شامل شبکه فیزیکی، `InetAddress.getAllByName` (با فیلتر IP معتبر) و DoH روی سوکت‌های محافظت‌شده اجرا می‌شود.
- **حفظ امضای ثابت دائمی:**
  - ساخته و امضاشده با همان کلید ثابت دائمی `v1.0.4-beta` (SHA-256: `df931eca94f5b4101c05287096b27c0f8c6214c101875839aa642df072bb2be7`) — نصب مستقیم بدون نیاز به حذف نسخه `v1.0.4-beta`.

---

## [1.0.4-beta] — 2026-12-04

### بازیابی خودکار با TLS Fragmentation، رفع باگ استریم لاگ هسته و تثبیت دائمی امضای برنامه
- **بازیابی خودکار خطای `ConnectionResetException` / DPI (`FoxifyVpnService.kt`):**
  - در صورت شکست پروب اولیه با خطاهای ریست/TLS (`Connection reset`, `EOF`, `SSL`, `handshake`) و غیرفعال بودن `tlsFragmentEnabled`، تونل به‌صورت خودکار با فعال‌سازی تکه-تکه‌سازی ClientHello (`TLS Fragment`) بازآزمایی و در صورت موفقیت در تنظیمات ذخیره می‌شود.
- **رفع علت عدم نمایش لاگ‌های `[CORE]` در حین برقراری اتصال (`FoxifyVpnService.kt`):**
  - اتصال `CommandClient` (`CommandLog` + `CommandStatus`) به بلافاصله پس از `startOrReloadService()` منتقل شد (زیرا `GetDefaultLogLevel` در `sing-box` هنگام `s.instance == nil` خطا می‌داد و استریم لاگ را می‌بست).
  - پردازش لاگ‌ها اکنون مستقیماً بر اساس `entry.level` (`<=2 ERROR`, `3 WARN`, `4 INFO`) همراه با حذف کدهای رنگی ANSI انجام می‌شود.
- **تثبیت دائمی کلید امضای انتشار:**
  - ایجاد و نگهداری کلید امضای ثابت در `/home/user/.android/foxify-release.p12` (SHA-256: `df931eca94f5b4101c05287096b27c0f8c6214c101875839aa642df072bb2be7`) تا تمامی بیلدهای آتی بدون تغییر امضا و بدون نیاز به حذف نسخه قبلی قابل نصب باشند.

---

## [1.0.3-beta] — 2026-12-04

### رفع ریشه‌ای خطای اتصال فوری (`Tunnel handshake verification did not succeed`) و بهبود تشخیص خطا
- **یکپارچه‌سازی انتخاب اینترفیس فیزیکی و جلوگیری از `BindToInterface` (`SO_BINDTODEVICE` / `EPERM`):**
  - بازنویسی `ControlPlaneHttp.findPhysicalNetworkForMetadata()` برای جلوگیری از بازگشت شبکه VPN در حالت فعال بودن VPN کمکی.
  - هم‌راستاسازی کامل `FoxifyPlatformInterface.getInterfaces()` و `startDefaultInterfaceMonitor()` با الزام `NET_CAPABILITY_INTERNET` و `NET_CAPABILITY_NOT_VPN` و رتبه‌بندی قطعی شبکه‌های فعال/معتبر تا اینترفیس پیش‌فرض در `sing-box` همواره با `InterfaceFinder` منطبق بماند و تماس `SO_BINDTODEVICE` (`EPERM`) رخ ندهد.
- **افزودن پشتیبان DNS سیمی (`DnsWireFallback.kt`) برای `local-dns`:**
  - رفع شکست فوری `DnsResolver.rawQuery(null, ...)` در هنگام برقراری TUN یا اختلال Private DNS / اپراتور (`SERVFAIL`/`REFUSED`) با بازآزمون روی شبکه فیزیکی و سنتز بسته پاسخ استاندارد DNS از طریق `InetAddress.getAllByName()`.
- **پایداری پشته Go در اندروید و ثبت کامل لاگ‌های هسته در حین اتصال:**
  - فعال‌سازی `fixAndroidStack = true` و `logMaxLines = 200` در `FoxifyApplication.kt` (`Libbox.setup`).
  - اتصال زودهنگام `CommandClient` (`CommandLog` + `CommandStatus`) پیش از `startOrReloadService()` در `FoxifyVpnService.kt` و نمایش دقیق علت خطاهای پروب در `ExitIpVerifier.kt`.

---

## [1.0.2-beta] — 2026-12-04

### رفع خطای برقراری اتصال VPN و اصلاحات نهایی رابط کاربری
- **رفع مشکل عدم برقراری اتصال VPN در اندروید ۱۱ و بالاتر (`FoxifyPlatformInterface.kt`):**
  - جایگزینی متدهای مسدودشده توسط SELinux در `java.net.NetworkInterface.getNetworkInterfaces()` با سنتز مستقیم اینترفیس‌های شبکه از طریق `ConnectivityManager.allNetworks`، `LinkProperties` و `NetworkCapabilities`.
  - پیاده‌سازی نگاشت کامل `Libbox.InterfaceType*`، آدرس‌های CIDR، سرورهای DNS، دروازه پیش‌فرض (Gateway)، وضعیت Metered و تخصیص پایدار `index > 0` بین `getInterfaces()` و `startDefaultInterfaceMonitor()`.
- **اصلاح چیدمان و بزرگ‌نمایی دکمه اتصال صفحه اصلی:**
  - وسط‌چین شدن عمودی محتوای `HomeScreen.kt`.
  - افزایش ابعاد دکمه گردابی پاور در `ParticleVortexButton.kt` به `300dp` (هسته `204dp`، آیکون `56dp` و برچسب `16sp`).
- **بهبود نوار ناوبری شناور پایینی (`FoxifyComponents.kt`):**
  - حفظ پس‌زمینه شیشه‌ای/مات (`alpha = 0.96f`) در تمام تب‌ها به‌ویژه در صفحه تنظیمات و حذف کادر/حاشیه ضخیم بیرونی از `FoxifyFloatingBottomNav`.
- **پاک‌سازی کارت حساب و بخش پروتکل (`SettingsScreen.kt`):**
  - حذف برچسب‌های `Keystore`، `Pass active` / `unavailable` و نشان `Check` از کارت حساب کاربری و بخش پروتکل.

---

## [1.0.1-beta] — 2026-12-04

### بازنگری رابط کاربری و رفع خطای شبکه در دستگاه‌های فیزیکی اندروید
- **رفع کامل خطای `Binding socket to network <id> failed: EPERM (Operation not permitted)`:**
  - حذف کامل فراخوانی‌های `Network.bindSocket()`، `network.socketFactory` و `network.getAllByName()` از `ControlPlaneHttp` و `FoxifyPlatformInterface`.
  - استفاده از مسیریابی استاندارد سیستم در زمان خاموش بودن تونل (سازگار با VPNهای کمکی، دو سیم‌کارت و سیاست‌های OEM) و اتکا به `VpnService.protect(socket)` + `addDisallowedApplication("app.foxify.vpn")` در زمان روشن بودن تونل Foxify.
- **آیکون اختصاصی برنامه (`Foxify_icon.png`):**
  - تولید آیکون‌های استاندارد `mipmap-{mdpi..xxxhdpi}` (`ic_launcher.png` و `ic_launcher_round.png`)، آیکون تطبیقی اندروید ۸ تا ۱۵ (`Adaptive Icon` بدون برش در ناحیه امن) و لوگوی هدر.
- **ادغام پک اورجینال Tabler Icons (`@tabler/icons` v3.28.1):**
  - جایگزینی تمامی آیکون‌های دست‌ساز و کاراکترهای یونیکد با مسیرهای برداری رسمی `24x24` پک Tabler Icons به همراه فایل مجوز `assets/notices/TABLER-LICENSE.txt`.
- **ساده‌سازی و پالایش رابط کاربری و متون:**
  - حذف کپسول وضعیت اتصال و دکمه تغییر زبان از هدر صفحه اصلی (تغییر زبان منحصراً از بخش تنظیمات انجام می‌شود).
  - حذف متن راهنمای زیر دکمه پاور و حذف کامل کارت IP خروجی عمومی از صفحه اصلی.
  - بازنویسی تمامی توضیحات در هر دو زبان فارسی و انگلیسی به صورت بسیار کوتاه، مختصر و بدون نقطه پایانی (همراه با تست واحد خودکار).

---

## [1.0.0-beta] — 2026-12-04

### انتشار اولیه بومی اندروید (Initial Native Android Release)
- رابط کاربری ۱۰۰٪ بومی با Kotlin + Jetpack Compose، تم تاریک اختصاصی و پشتیبانی کامل دو زبانه فارسی (RTL) و انگلیسی (LTR).
- احراز هویت واقعی حساب موزیلا (`PBKDF2` + `HKDF` + `Hawk` + `2FA` ایمیل/TOTP) و دریافت توکن کوتاه‌مدت HTTP/2 CONNECT از سرویس Guardian با ذخیره‌سازی امن در `AndroidKeystore`.
- موتور شبکه کامپایل‌شده `sing-box 1.15.0-foxify` (`libbox.aar`) برای معماری‌های `arm64-v8a`، `armeabi-v7a` و `x86_64`.
