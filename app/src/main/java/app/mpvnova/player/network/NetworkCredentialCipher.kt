package app.mpvnova.player.network

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val CIPHER_TAG = "NetworkCredentialCipher"
private const val ANDROID_KEYSTORE = "AndroidKeyStore"
private const val KEY_ALIAS = "mpvnova_network_creds_v1"
private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
private const val CIPHER_PREFIX = "enc:v1:"
private const val AES_KEY_BITS = 256
private const val GCM_IV_BYTES = 12
private const val GCM_TAG_BITS = 128

internal data class DecryptedCredential(
    val plaintext: String,
    val needsReEncryption: Boolean,
)

/**
 * Encrypts saved network server credentials at rest using an app-scoped
 * Android Keystore AES-256-GCM key, with transparent migration from legacy
 * plaintext entries stored in no-backup storage.
 */
internal object NetworkCredentialCipher {
    private val keyLock = Any()
    @Volatile
    private var cachedKey: SecretKey? = null

    fun isEncrypted(stored: String): Boolean = stored.startsWith(CIPHER_PREFIX)

    fun isAvailable(): Boolean = getOrCreateKey() != null

    fun encrypt(plaintext: String): String {
        if (plaintext.isEmpty() || isEncrypted(plaintext)) return plaintext
        val key = getOrCreateKey() ?: return plaintext
        return try {
            encryptWithKey(key, plaintext)
        } catch (e: GeneralSecurityException) {
            retryEncryptWithFreshKey(plaintext, e)
        } catch (e: ProviderException) {
            retryEncryptWithFreshKey(plaintext, e)
        }
    }

    private fun retryEncryptWithFreshKey(plaintext: String, firstError: Throwable): String {
        invalidateCachedKey()
        val refreshed = getOrCreateKey() ?: return plaintext
        return try {
            encryptWithKey(refreshed, plaintext)
        } catch (e: GeneralSecurityException) {
            Log.w(CIPHER_TAG, "Keystore encrypt failed (${firstError.javaClass.simpleName}/${e.javaClass.simpleName})")
            plaintext
        } catch (e: ProviderException) {
            Log.w(CIPHER_TAG, "Keystore provider error (${e.javaClass.simpleName}); storing unencrypted")
            plaintext
        }
    }

    fun decrypt(stored: String): DecryptedCredential {
        if (stored.isEmpty()) return DecryptedCredential("", needsReEncryption = false)
        if (!isEncrypted(stored)) {
            return DecryptedCredential(stored, needsReEncryption = true)
        }
        val key = getExistingKey() ?: return DecryptedCredential("", needsReEncryption = false)
        val payload = try {
            Base64.decode(stored.removePrefix(CIPHER_PREFIX), Base64.NO_WRAP)
        } catch (_: IllegalArgumentException) {
            return DecryptedCredential("", needsReEncryption = false)
        }
        if (payload.size <= GCM_IV_BYTES) {
            return DecryptedCredential("", needsReEncryption = false)
        }
        val iv = payload.copyOfRange(0, GCM_IV_BYTES)
        val ciphertext = payload.copyOfRange(GCM_IV_BYTES, payload.size)
        return try {
            decryptWithKey(key, iv, ciphertext)
        } catch (e: GeneralSecurityException) {
            retryDecryptWithFreshKey(iv, ciphertext, e)
        } catch (e: ProviderException) {
            retryDecryptWithFreshKey(iv, ciphertext, e)
        }
    }

    private fun decryptWithKey(key: SecretKey, iv: ByteArray, ciphertext: ByteArray): DecryptedCredential {
        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val plainBytes = cipher.doFinal(ciphertext)
        return DecryptedCredential(String(plainBytes, Charsets.UTF_8), needsReEncryption = false)
    }

    private fun retryDecryptWithFreshKey(
        iv: ByteArray,
        ciphertext: ByteArray,
        firstError: Throwable,
    ): DecryptedCredential {
        invalidateCachedKey()
        val refreshed = getExistingKey() ?: return DecryptedCredential("", needsReEncryption = false)
        return try {
            decryptWithKey(refreshed, iv, ciphertext)
        } catch (e: GeneralSecurityException) {
            Log.w(CIPHER_TAG, "Keystore decrypt failed (${firstError.javaClass.simpleName}/${e.javaClass.simpleName})")
            DecryptedCredential("", needsReEncryption = false)
        } catch (e: ProviderException) {
            Log.w(CIPHER_TAG, "Keystore provider decrypt failed (${e.javaClass.simpleName})")
            DecryptedCredential("", needsReEncryption = false)
        }
    }

    private fun invalidateCachedKey() {
        synchronized(keyLock) {
            cachedKey = null
        }
    }

    private fun encryptWithKey(key: SecretKey, plaintext: String): String {
        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        if (iv == null || iv.size != GCM_IV_BYTES) {
            throw GeneralSecurityException("Unexpected GCM IV length")
        }
        val encrypted = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + encrypted.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
        val encoded = Base64.encodeToString(combined, Base64.NO_WRAP)
        return "$CIPHER_PREFIX$encoded"
    }

    private fun getExistingKey(): SecretKey? {
        cachedKey?.let { return it }
        return synchronized(keyLock) {
            cachedKey?.let { return@synchronized it }
            try {
                val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.also { cachedKey = it }
            } catch (e: GeneralSecurityException) {
                Log.w(CIPHER_TAG, "Unable to open Android Keystore (${e.javaClass.simpleName})")
                null
            } catch (e: IOException) {
                Log.w(CIPHER_TAG, "Keystore IO error (${e.javaClass.simpleName})")
                null
            } catch (e: ProviderException) {
                Log.w(CIPHER_TAG, "Keystore provider unavailable (${e.javaClass.simpleName})")
                null
            }
        }
    }

    private fun getOrCreateKey(): SecretKey? {
        cachedKey?.let { return it }
        return synchronized(keyLock) {
            cachedKey?.let { return@synchronized it }
            try {
                val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.also { cachedKey = it }?.let { return@synchronized it }
                val spec = KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(AES_KEY_BITS)
                    .setRandomizedEncryptionRequired(true)
                    .build()
                val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
                generator.init(spec)
                generator.generateKey().also { cachedKey = it }
            } catch (e: GeneralSecurityException) {
                Log.w(CIPHER_TAG, "Unable to initialize Android Keystore key (${e.javaClass.simpleName})")
                null
            } catch (e: IOException) {
                Log.w(CIPHER_TAG, "Keystore IO error (${e.javaClass.simpleName})")
                null
            } catch (e: ProviderException) {
                Log.w(CIPHER_TAG, "Keystore provider unavailable (${e.javaClass.simpleName})")
                null
            }
        }
    }
}
