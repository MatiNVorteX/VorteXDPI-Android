# VorteX Android v4.0.0 — R8 / ProGuard Release Rules

# Preserve Moshi generated adapters & Kotlin data models
-keep class com.example.model.** { *; }
-keep class com.example.model.**JsonAdapter { *; }
-keepclassmembers class * {
    @com.squareup.moshi.Json <fields>;
}
-keep @com.squareup.moshi.JsonClass class *
-keep class kotlin.Metadata { *; }

# Keep Android VpnService and entry Activity
-keep public class com.example.vpn.VortexVpnService { *; }
-keep public class com.example.MainActivity { *; }

# Keep optional native core JNI / AAR bridges when bundled by users
-keep class io.nekohasekai.libbox.** { *; }
-keep class ca.psiphon.** { *; }
-keep class com.wireguard.** { *; }
-keep class org.amnezia.** { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}

# OkHttp / Okio
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn org.bouncycastle.**

# Kotlin Coroutines
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}

# Strip verbose debug logs in minified release builds (no secret leakage)
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}
