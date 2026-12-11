package com.gemini.explorer.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class SavedKey(val id: String, val label: String, val key: String)

/**
 * Stores all saved API keys as one JSON blob encrypted with an AES-256-GCM key that lives in the
 * Android Keystore. Only ciphertext is written to SharedPreferences. Nothing here logs secrets.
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

    private fun encrypt(plain: String): Pair<String, String>? = try {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        Base64.encodeToString(cipher.iv, Base64.NO_WRAP) to Base64.encodeToString(encrypted, Base64.NO_WRAP)
    } catch (e: Exception) {
        null
    }

    private fun decrypt(iv: String, data: String): String? = try {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            secretKey(),
            GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP))
        )
        String(cipher.doFinal(Base64.decode(data, Base64.NO_WRAP)), Charsets.UTF_8)
    } catch (e: Exception) {
        null
    }

    private fun readList(): List<SavedKey> {
        val iv = prefs.getString(LIST_IV, null)
        val data = prefs.getString(LIST_DATA, null)
        if (iv == null || data == null) return emptyList()
        val json = decrypt(iv, data) ?: return emptyList()
        return try {
            val arr = JSONArray(json)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val k = o.optString("key")
                if (k.isBlank()) null else SavedKey(o.optString("id"), o.optString("label"), k)
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun writeList(list: List<SavedKey>): Boolean {
        if (list.isEmpty()) {
            prefs.edit().remove(LIST_IV).remove(LIST_DATA).apply()
            return true
        }
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("id", it.id).put("label", it.label).put("key", it.key)) }
        val (iv, data) = encrypt(arr.toString()) ?: return false
        prefs.edit().putString(LIST_IV, iv).putString(LIST_DATA, data).apply()
        return true
    }

    /** Returns all saved keys. Migrates the single key from the previous app version if present. */
    fun loadKeys(): List<SavedKey> {
        val list = readList()
        if (list.isNotEmpty()) return list

        val legacyIv = prefs.getString(LEGACY_IV, null)
        val legacyData = prefs.getString(LEGACY_DATA, null)
        if (legacyIv != null && legacyData != null) {
            val legacy = decrypt(legacyIv, legacyData)
            if (legacy != null) {
                val migrated = SavedKey(UUID.randomUUID().toString(), "Key 1", legacy)
                if (writeList(listOf(migrated))) {
                    prefs.edit()
                        .remove(LEGACY_IV).remove(LEGACY_DATA)
                        .putString(KEY_ACTIVE, migrated.id)
                        .apply()
                    return listOf(migrated)
                }
            }
        }
        return emptyList()
    }

    /** Adds a key (or re-selects it if already saved) and makes it active. Null if storing failed. */
    fun addKey(label: String, key: String): SavedKey? {
        val current = loadKeys()
        val existing = current.firstOrNull { it.key == key }
        if (existing != null) {
            setActive(existing.id)
            return existing
        }
        val name = label.trim().ifBlank { "Key ${current.size + 1}" }
        val added = SavedKey(UUID.randomUUID().toString(), name, key)
        if (!writeList(current + added)) return null
        setActive(added.id)
        return added
    }

    fun deleteKey(id: String): Boolean {
        val remaining = loadKeys().filter { it.id != id }
        if (!writeList(remaining)) return false
        if (remaining.none { it.id == activeId() }) {
            val next = remaining.firstOrNull()?.id
            val editor = prefs.edit()
            if (next != null) editor.putString(KEY_ACTIVE, next) else editor.remove(KEY_ACTIVE)
            editor.apply()
        }
        if (remaining.isEmpty()) {
            prefs.edit().remove(KEY_SCAN_MS).remove(KEY_SCAN_COUNT).apply()
        }
        return true
    }

    fun activeId(): String? = prefs.getString(KEY_ACTIVE, null)

    fun setActive(id: String) {
        prefs.edit().putString(KEY_ACTIVE, id).apply()
    }

    /** The key currently used for API calls. */
    fun loadApiKey(): String? {
        val keys = loadKeys()
        if (keys.isEmpty()) return null
        return (keys.firstOrNull { it.id == activeId() } ?: keys.first()).key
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
        const val LEGACY_IV = "api_key_iv"
        const val LEGACY_DATA = "api_key_data"
        const val LIST_IV = "keys_list_iv"
        const val LIST_DATA = "keys_list_data"
        const val KEY_ACTIVE = "active_key_id"
        const val KEY_SCAN_MS = "last_scan_ms"
        const val KEY_SCAN_COUNT = "last_scan_count"
    }
}