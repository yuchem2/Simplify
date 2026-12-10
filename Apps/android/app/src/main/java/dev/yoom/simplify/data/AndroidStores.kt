package dev.yoom.simplify.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dev.yoom.simplify.core.caldav.CalDAVCredentials
import dev.yoom.simplify.core.calendar.SwiftJson
import dev.yoom.simplify.core.google.CalDAVCredentialStore
import dev.yoom.simplify.core.widget.Defaults
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * [Defaults] (Swift's `UserDefaults`) in SharedPreferences. The core keeps Booleans, Ints, Strings and
 * Doubles; SharedPreferences has no Double, so each value is filed under its type's prefix.
 */
class PreferenceDefaults(context: Context, name: String = "defaults") : Defaults {
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    override fun get(key: String): Any? = when {
        prefs.contains("b|$key") -> prefs.getBoolean("b|$key", false)
        prefs.contains("i|$key") -> prefs.getInt("i|$key", 0)
        prefs.contains("s|$key") -> prefs.getString("s|$key", null)
        prefs.contains("d|$key") -> Double.fromBits(prefs.getLong("d|$key", 0))
        else -> null
    }

    override fun set(key: String, value: Any?) {
        val edit = prefs.edit()
        PREFIXES.forEach { edit.remove("$it|$key") }
        when (value) {
            null -> Unit
            is Boolean -> edit.putBoolean("b|$key", value)
            is Int -> edit.putInt("i|$key", value)
            is String -> edit.putString("s|$key", value)
            is Double -> edit.putLong("d|$key", value.toRawBits())
            else -> throw IllegalArgumentException("$key: ${value::class}")
        }
        edit.apply()
    }

    private companion object {
        val PREFIXES = listOf("b", "i", "s", "d")
    }
}

/** App-specific passwords, AES-GCM sealed with a key that never leaves Android Keystore (Swift's keychain). */
class KeystoreCredentialStore(context: Context) : CalDAVCredentialStore {
    private val prefs = context.getSharedPreferences("caldav", Context.MODE_PRIVATE)

    /** Null also for a password its key can no longer open (the key was lost): the account then connects again. */
    override fun load(accountID: String): CalDAVCredentials? {
        val sealed = prefs.getString(accountID, null)?.let { Base64.decode(it, Base64.NO_WRAP) } ?: return null
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, IV))
        // Only a seal this key cannot open means the old key is gone; a Keystore hiccup above just throws.
        val json = try {
            cipher.doFinal(sealed, IV, sealed.size - IV).toString(Charsets.UTF_8)
        } catch (_: AEADBadTagException) {
            delete(accountID)
            return null
        }
        return SwiftJson.decodeFromString(CalDAVCredentials.serializer(), json)
    }

    override fun save(credentials: CalDAVCredentials, accountID: String) {
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val sealed = cipher.iv + cipher.doFinal(SwiftJson.encodeToString(CalDAVCredentials.serializer(), credentials).toByteArray())
        check(cipher.iv.size == IV)
        prefs.edit().putString(accountID, Base64.encodeToString(sealed, Base64.NO_WRAP)).apply()
    }

    override fun delete(accountID: String) = prefs.edit().remove(accountID).apply()

    @Synchronized
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    private companion object {
        const val ALIAS = "caldav"
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val IV = 12
    }
}
