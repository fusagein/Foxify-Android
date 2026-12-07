# Foxify Android — راهنمای ساخت و کامپایل (Build Guide)

این مستند نحوه ساخت تکرارپذیر (Reproducible Build) برنامه اندروید **Foxify** و همچنین بازسازی اختیاری موتور شبکه بومی **`libbox.aar`** از کد منبع را شرح می‌دهد.

---

## ۱. پیش‌نیازهای ساخت برنامه اندروید

- **JDK:** نسخه **OpenJDK 17** (مانند Eclipse Temurin 17)
- **Android SDK:**
  - `Platform API 35` (`android-35`)
  - `Android SDK Build-Tools 34.0.0+` / `35.0.0`
- **Gradle:** نسخه `8.11.1` (از طریق `./gradlew` موجود در مخزن به‌صورت خودکار اجرا می‌شود)

> نکته: فایل کامپایل‌شده `app/libs/libbox.aar` برای معماری‌های `arm64-v8a`، `armeabi-v7a` و `x86_64` از پیش در مخزن قرار دارد؛ بنابراین برای ساخت APK نیازی به نصب Go یا NDK نیست مگر اینکه بخواهید خود موتور `libbox.aar` را از سورس بازسازی کنید.

---

## ۲. اجرای تست‌های واحد و ساخت APK

در ریشه پروژه (`FoxifyAndroid/`):

### الف) اجرای تست‌های واحد (JUnit)
```bash
export JAVA_HOME=/path/to/jdk-17
export ANDROID_HOME=/path/to/android-sdk

./gradlew testDebugUnitTest
```

### ب) ساخت نسخه Debug
```bash
./gradlew assembleDebug
```
خروجی در مسیر `app/build/outputs/apk/debug/app-debug.apk` تولید می‌شود.

### ج) ساخت نسخه Release با کلید امضای خارجی (امن و بدون ذخیره کلید در مخزن)
طبق سیاست امنیتی پروژه، هیچ فایل `.jks` یا `.p12` در سورس‌کد ذخیره نمی‌شود. برای امضای نسخه Release، مشخصات Keystore خود را با متغیرهای محیطی بدهید:

```bash
export FOXIFY_KEYSTORE_PATH="/secure/path/release-signing.p12"
export FOXIFY_KEYSTORE_PASSWORD="YOUR_STORE_PASSWORD"
export FOXIFY_KEY_ALIAS="foxify_release"
export FOXIFY_KEY_PASSWORD="YOUR_KEY_PASSWORD"

./gradlew assembleRelease
```
خروجی امضاشده (با APK Signature Scheme v2 و v3) در مسیر `app/build/outputs/apk/release/app-release.apk` ایجاد می‌شود.  
*(اگر متغیرهای محیطی یا فایل محلی `keystore.properties` تعریف نشده باشند، تسک `assembleRelease` به‌طور خودکار از امضای محلی دیباگ Android Studio استفاده می‌کند تا بیلد توسعه‌دهندگان متوقف نشود.)*

---

## ۳. بازسازی کامل موتور `libbox.aar` از کد منبع (اختیاری)

در صورتی که بخواهید موتور شبکه `sing-box 1.15.0-foxify` را از سورس کامپایل کنید:

### پیش‌نیازهای موتور
- **Go:** نسخه `1.26.11` یا جدیدتر
- **Android NDK:** نسخه `28.0.13004108`
- **gomobile (نسخه فورک SagerNet):** `github.com/sagernet/gomobile/cmd/gomobile@v0.1.13`
- سورس `SagerNet/sing-box` (`testing`) پچ‌شده با فایل `scripts/patches/sing-box-dynamic-bearer-token.patch` (شامل پشتیبانی `dynamic_bearer_token` و `Libbox.setBearerToken` در خروجی HTTP/2)

### دستور ساخت
```bash
export JAVA_HOME=/path/to/jdk-17
export ANDROID_HOME=/path/to/android-sdk
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.0.13004108"
export SING_BOX_SRC=/path/to/sing-box-source

./scripts/build-libbox.sh
```
این اسکریپت فایل `app/libs/libbox.aar` را برای هر سه معماری `android/arm64`، `android/arm` و `android/amd64` با `minSdk 24` بازسازی می‌کند.
