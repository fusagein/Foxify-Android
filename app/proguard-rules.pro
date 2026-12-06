# Keep gomobile / libbox JNI bridge classes untouched by R8
-keep class go.** { *; }
-keep class io.nekohasekai.libbox.** { *; }
-dontwarn go.**
-dontwarn io.nekohasekai.libbox.**

# Keep kotlinx.serialization generated serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class app.foxify.vpn.**$$serializer { *; }
-keepclassmembers class app.foxify.vpn.** {
    *** Companion;
}
-keepclasseswithmembers class app.foxify.vpn.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**

# Keep WebView @JavascriptInterface bridges (used by Browser Sign-In WebChannel)
-keepattributes JavascriptInterface
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
