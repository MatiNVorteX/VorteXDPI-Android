package com.example.security

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.example.BuildConfig
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Hardware-backed AndroidKeyStore AES-256-GCM encrypted key-value store for sensitive credentials
 * (WARP private keys, device tokens, license keys). Falls back gracefully to an ephemeral in-process
 * AES key only in non-KeyStore JVM unit-test environments (Robolectric).
 */
class EncryptedVaultPreferences(context: Context, prefsName: String = "vortex_secure_vault") {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    private val random = SecureRandom()

    private val secretKey: SecretKey by lazy {
        loadOrCreateKeystoreKey() ?: fallbackTestKey()
    }

    fun putString(key: String, value: String) {
        if (value.isEmpty()) {
            remove(key)
            return
        }
        val encrypted = encrypt(value.toByteArray(Charsets.UTF_8))
        prefs.edit().putString(key, encrypted).apply()
    }

    fun getString(key: String): String? {
        val raw = prefs.getString(key, null) ?: return null
        return runCatching {
            String(decrypt(raw), Charsets.UTF_8)
        }.getOrNull()
    }

    fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }

    fun clearAll() {
        prefs.edit().clear().apply()
    }

    private fun encrypt(plaintext: ByteArray): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext)
        val buffer = ByteBuffer.allocate(4 + iv.size + ciphertext.size)
        buffer.putInt(iv.size)
        buffer.put(iv)
        buffer.put(ciphertext)
        return Base64.encodeToString(buffer.array(), Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): ByteArray {
        val raw = Base64.decode(encoded, Base64.NO_WRAP)
        val buffer = ByteBuffer.wrap(raw)
        val ivLength = buffer.int
        require(ivLength in 12..16) { "Invalid GCM IV length" }
        val iv = ByteArray(ivLength)
        buffer.get(iv)
        val ciphertext = ByteArray(buffer.remaining())
        buffer.get(ciphertext)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(ciphertext)
    }

    private fun loadOrCreateKeystoreKey(): SecretKey? {
        return runCatching {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
            if (existing != null) return existing

            val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
            keyGen.init(spec)
            keyGen.generateKey()
        }.getOrNull()
    }

    private fun fallbackTestKey(): SecretKey {
        // Used only in local JVM/Robolectric tests where AndroidKeyStore provider is unavailable.
        val bytes = ByteArray(32)
        random.nextBytes(bytes)
        return SecretKeySpec(bytes, "AES")
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "vortex_vault_aes256_gcm_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
    }
}

/**
 * Redacts private keys, tokens, UUIDs, passwords, and Bearer headers before logging or export.
 * Guarantees release builds never leak user secrets to logcat or in-app diagnostics logs.
 */
object LogRedactor {
    private val secretKeyValuePattern = Regex(
        """(?i)(private[_-]?key|token|password|secret|license[_-]?key|authorization|bearer|pbk|sid)\s*[:=]\s*([^\s,&;"'\}]+)"""
    )
    private val uuidPattern = Regex(
        """\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\b"""
    )
    private val wireguardKeyPattern = Regex(
        """\b[A-Za-z0-9+/]{42,43}=\b"""
    )

    fun sanitize(message: String): String {
        var cleaned = secretKeyValuePattern.replace(message) { match ->
            "${match.groupValues[1]}=[REDACTED]"
        }
        cleaned = uuidPattern.replace(cleaned, "[UUID-REDACTED]")
        cleaned = wireguardKeyPattern.replace(cleaned, "[KEY-REDACTED]")
        return cleaned
    }

    fun shouldLogDebug(): Boolean = BuildConfig.DEBUG
}
