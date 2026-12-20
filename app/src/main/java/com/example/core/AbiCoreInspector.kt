package com.example.core

import android.content.Context
import android.os.Build
import com.example.model.NativeCoreAvailability
import com.example.model.NativeCoreStatus
import java.io.File

/**
 * Inspects device CPU ABIs (arm64-v8a, x86_64, etc.) and checks whether optional native
 * sing-box / WireGuard-Amnezia / Psiphon / tun2socks shared libraries or AAR classes are bundled.
 */
object AbiCoreInspector {

    private val preferredAbis = setOf("arm64-v8a", "x86_64", "armeabi-v7a")

    private val expectedLibraries = listOf(
        "sing-box (libbox.so)" to "libbox.so",
        "WireGuard/AmneziaWG (libwg-go.so)" to "libwg-go.so",
        "Psiphon Core (libpsiphon.so)" to "libpsiphon.so",
        "TUN-to-SOCKS (libtun2socks.so)" to "libtun2socks.so"
    )

    private val optionalClasses = listOf(
        "sing-box AAR" to "io.nekohasekai.libbox.Libbox",
        "Psiphon Tunnel AAR" to "ca.psiphon.PsiphonTunnel"
    )

    fun inspect(context: Context): NativeCoreStatus {
        val supportedAbis = Build.SUPPORTED_ABIS?.toList().orEmpty()
        val primaryAbi = supportedAbis.firstOrNull() ?: "unknown"
        val abiSupported = supportedAbis.any { it in preferredAbis }

        val nativeDir = runCatching {
            context.applicationInfo?.nativeLibraryDir?.let(::File)
        }.getOrNull()

        val detected = mutableListOf<String>()
        val missing = mutableListOf<String>()

        for ((label, soName) in expectedLibraries) {
            val found = nativeDir != null && File(nativeDir, soName).exists()
            if (found) detected += label else missing += label
        }

        for ((label, fqcn) in optionalClasses) {
            val found = runCatching { Class.forName(fqcn) }.isSuccess
            if (found) detected += label
        }

        return when {
            !abiSupported -> NativeCoreStatus(
                availability = NativeCoreAvailability.ABI_UNSUPPORTED,
                supportedAbis = supportedAbis,
                primaryAbi = primaryAbi,
                detectedCores = detected,
                missingCores = missing,
                detailMessage = "Unsupported ABI ($primaryAbi). Expected arm64-v8a or x86_64 for native cores; running pure-Kotlin proxy relay."
            )
            detected.isNotEmpty() -> NativeCoreStatus(
                availability = NativeCoreAvailability.NATIVE_READY,
                supportedAbis = supportedAbis,
                primaryAbi = primaryAbi,
                detectedCores = detected,
                missingCores = missing,
                detailMessage = "Native core active on $primaryAbi (${detected.joinToString()})."
            )
            else -> NativeCoreStatus(
                availability = NativeCoreAvailability.PURE_KOTLIN_FALLBACK,
                supportedAbis = supportedAbis,
                primaryAbi = primaryAbi,
                detectedCores = emptyList(),
                missingCores = missing,
                detailMessage = "ABI $primaryAbi verified. No external .so/.aar native cores bundled in jniLibs/$primaryAbi; using built-in Kotlin SOCKS5/HTTP & VpnService relay. Add libbox.aar / libwg-go.so to unlock kernel/WireGuard packet engines."
            )
        }
    }
}
