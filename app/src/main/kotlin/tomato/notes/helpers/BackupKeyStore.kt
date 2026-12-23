package tomato.notes.helpers

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.simplemobiletools.commons.helpers.logIgnored
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// Keeps the automatic backup password usable without the user: it is stored in preferences as
// Base64(iv(12) | AES-256-GCM ciphertext + 128-bit tag), encrypted with a key that never leaves the AndroidKeyStore.
// The key needs no user authentication, so the 6:00 alarm can read the password. It does not survive a reinstall
// or a move to another phone: unwrap() then returns null and the user has to set the password again.
object BackupKeyStore {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "auto_backup_key"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    // Throws when the Keystore is unusable
    @Synchronized
    fun wrap(password: String): String {
        return try {
            encrypt(password)
        } catch (_: Exception) {
            // A damaged key can't be repaired, so make a new one and try once more
            deleteKey()
            encrypt(password)
        }
    }

    // Returns null when nothing is stored, the key is gone or the stored value is damaged
    @Synchronized
    fun unwrap(wrapped: String): String? {
        if (wrapped.isEmpty()) {
            return null
        }

        return try {
            val key = getKey() ?: return null
            val combined = Base64.decode(wrapped, Base64.NO_WRAP)
            if (combined.size < IV_BYTES + TAG_BITS / 8) {
                return null
            }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, combined, 0, IV_BYTES))
            String(cipher.doFinal(combined, IV_BYTES, combined.size - IV_BYTES), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private fun encrypt(password: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        // The Keystore makes the random IV itself
        cipher.init(Cipher.ENCRYPT_MODE, getKey() ?: createKey())
        val encrypted = cipher.doFinal(password.toByteArray(Charsets.UTF_8))
        val iv = cipher.iv
        check(iv.size == IV_BYTES)
        return Base64.encodeToString(iv + encrypted, Base64.NO_WRAP)
    }

    private fun loadKeyStore() = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private fun getKey(): SecretKey? = loadKeyStore().getKey(KEY_ALIAS, null) as? SecretKey

    private fun createKey(): SecretKey {
        val spec = KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
            init(spec)
            generateKey()
        }
    }

    private fun deleteKey() {
        try {
            loadKeyStore().deleteEntry(KEY_ALIAS)
        } catch (e: Exception) {
            logIgnored(e)
        }
    }
}
