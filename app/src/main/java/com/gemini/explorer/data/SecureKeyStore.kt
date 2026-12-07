package com.gemini.explorer.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores the API key encrypted with an AES-256-GCM key that lives in the Android Keystore
 * (the key material never leaves secure hardware / the keystore process).
 * Only ciphertext is written to SharedPreferences. Nothing here logs secrets.
 */
class SecureKeyStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    fun saveApiKey(apiKey: String): Boolean = try {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val encrypted = cipher.doFinal(apiKey.toByteArray(Charsets.UTF_8))
        prefs.edit()
            .putString(KEY_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString(KEY_DATA, Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .apply()
        true
    } catch (e: Exception) {
        false
    }

    fun loadApiKey(): String? = try {
        val iv = prefs.getString(KEY_IV, null)
        val data = prefs.getString(KEY_DATA, null)
        if (iv == null || data == null) {
            null
        } else {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                secretKey(),
                GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP))
            )
            String(cipher.doFinal(Base64.decode(data, Base64.NO_WRAP)), Charsets.UTF_8)
        }
    } catch (e: Exception) {
        null
    }

    fun clearApiKey() {
        prefs.edit().remove(KEY_IV).remove(KEY_DATA).remove(KEY_SCAN_MS).remove(KEY_SCAN_COUNT).apply()
    }

    fun saveScan(timeMs: Long, count: Int) {
        prefs.edit().putLong(KEY_SCAN_MS, timeMs).putInt(KEY_SCAN_COUNT, count).apply()
    }

    fun lastScanMs(): Long? = prefs.getLong(KEY_SCAN_MS, 0L).takeIf { it > 0L }

    fun lastModelCount(): Int? = if (prefs.contains(KEY_SCAN_COUNT)) prefs.getInt(KEY_SCAN_COUNT, 0) else null

    private companion object {
        const val PREFS = "gemini_explorer_secure_prefs"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "gemini_explorer_api_key_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val KEY_IV = "api_key_iv"
        const val KEY_DATA = "api_key_data"
        const val KEY_SCAN_MS = "last_scan_ms"
        const val KEY_SCAN_COUNT = "last_scan_count"
    }
}