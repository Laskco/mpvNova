package app.mpvnova.player

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Log
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal object TmdbSettings {
    const val ENABLED = "tmdb_title_lookup"
    const val DEFAULT_ENABLED = true
    const val TOKEN_ACTION = "tmdb_read_token"
    @Volatile
    private var cachedToken: String? = null
    private var verification: TmdbKeyVerification? = null
    private const val KEY_ALIAS = "mpvnova-tmdb-token-v1"
    private const val MAX_TOKEN_LENGTH = 8192
    private const val MAX_ENCRYPTED_BYTES = 16384
    private const val AUTH_TAG_BITS = 128
    private const val IV_BYTES = 12
    private val ENCRYPTED_HEADER = byteArrayOf(0x01, 'T'.code.toByte(), 'M'.code.toByte(), 'D'.code.toByte())
    private val BEARER_PREFIX = Regex("^Bearer\\s+", RegexOption.IGNORE_CASE)
    // RFC 6750 bearer credentials can also contain ~, +, / and trailing = padding.
    private val BEARER_TOKEN = Regex("[A-Za-z0-9._~+/-]+=*")
    private val API_KEY = Regex("[a-fA-F0-9]{32}")

    fun isApiKey(value: String): Boolean = API_KEY.matches(value)

    fun validApiKeyInput(value: String): Boolean = value.isEmpty() || isApiKey(value)

    @Synchronized
    fun verificationResult(): TmdbKeyVerification? = verification

    @Synchronized
    fun recordVerification(context: Context, key: String, result: TmdbKeyVerification): Boolean {
        val current = key.isNotEmpty() && token(context) == key
        if (current) {
            verification = result
            try {
                TmdbVerificationStore(context).write(key, result)
            } catch (_: IOException) {
                Log.w("mpv-tmdb", "Could not persist key verification status")
            }
        }
        return current
    }

    fun peekToken(): String? = cachedToken

    @Synchronized
    fun token(context: Context): String {
        cachedToken?.let { return it }
        val file = tokenFile(context)
        val rawBytes = try {
            file.openRead().use { it.readBytes() }
        } catch (_: IOException) {
            ByteArray(0)
        }
        val token = decodeStoredToken(context, rawBytes)
        cachedToken = token
        verification = TmdbVerificationStore(context).read(token)
        return token
    }

    fun normalizeToken(value: String): String = value.trim()
        .removeSurrounding("\"").removeSurrounding("'")
        .replaceFirst(BEARER_PREFIX, "")
        .filterNot { it.isWhitespace() || it == '\u200B' || it == '\uFEFF' }

    fun validToken(value: String): Boolean = value.isEmpty() ||
        (value.length <= MAX_TOKEN_LENGTH && BEARER_TOKEN.matches(value))

    @Synchronized
    fun saveToken(context: Context, value: String) {
        require(validToken(value))
        val file = tokenFile(context)
        if (value.isEmpty()) {
            file.delete()
        } else {
            writeEncryptedToken(file, value)
        }
        cachedToken = value
        verification = null
        TmdbVerificationStore(context).clear()
        TmdbTitleCache.shared.clear()
    }

    private fun decodeStoredToken(context: Context, bytes: ByteArray): String {
        if (bytes.isEmpty() || bytes.size > MAX_ENCRYPTED_BYTES) return ""
        if (hasEncryptedHeader(bytes)) {
            return decryptToken(bytes).orEmpty()
        }
        val legacyPlaintext = String(bytes, Charsets.UTF_8)
        if (legacyPlaintext.isNotEmpty() && validToken(legacyPlaintext)) {
            runCatching { writeEncryptedToken(tokenFile(context), legacyPlaintext) }
                .onFailure { Log.w("mpv-tmdb", "Could not migrate TMDB token to Keystore encryption") }
            return legacyPlaintext
        }
        return ""
    }

    private fun hasEncryptedHeader(bytes: ByteArray): Boolean {
        if (bytes.size <= ENCRYPTED_HEADER.size + IV_BYTES) return false
        for (i in ENCRYPTED_HEADER.indices) {
            if (bytes[i] != ENCRYPTED_HEADER[i]) return false
        }
        return true
    }

    private fun decryptToken(bytes: ByteArray): String? = try {
        val key = existingSecretKey() ?: return null
        val headerSize = ENCRYPTED_HEADER.size
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            key,
            GCMParameterSpec(AUTH_TAG_BITS, bytes.copyOfRange(headerSize, headerSize + IV_BYTES)),
        )
        val payloadStart = headerSize + IV_BYTES
        String(cipher.doFinal(bytes, payloadStart, bytes.size - payloadStart), Charsets.UTF_8)
    } catch (_: GeneralSecurityException) {
        Log.w("mpv-tmdb", "Could not decrypt TMDB token")
        null
    } catch (_: ProviderException) {
        Log.w("mpv-tmdb", "Android Keystore unavailable while decrypting TMDB token")
        null
    } catch (_: IOException) {
        Log.w("mpv-tmdb", "Could not load Android Keystore while decrypting TMDB token")
        null
    }

    private fun encryptTokenPayload(value: String): ByteArray? {
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
            val iv = cipher.iv?.takeIf { it.size == IV_BYTES } ?: return null
            ENCRYPTED_HEADER + iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        } catch (error: GeneralSecurityException) {
            throw IOException("Could not encrypt TMDB token", error)
        } catch (error: ProviderException) {
            throw IOException("Android Keystore unavailable while encrypting TMDB token", error)
        }
    }

    private fun writeEncryptedToken(file: AtomicFile, value: String) {
        val encrypted = encryptTokenPayload(value)
            ?: throw IOException("Unexpected AES-GCM IV length")
        val stream = file.startWrite()
        try {
            stream.write(encrypted)
            file.finishWrite(stream)
        } catch (error: IOException) {
            file.failWrite(stream)
            throw error
        }
    }

    private fun existingSecretKey(): SecretKey? {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return store.getKey(KEY_ALIAS, null) as? SecretKey
    }

    private fun getOrCreateSecretKey(): SecretKey {
        existingSecretKey()?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
            generateKey()
        }
    }

    // Separate from preferences/config files collected by backups and support bundles.
    private fun tokenFile(context: Context) = AtomicFile(File(context.noBackupFilesDir, "tmdb-token"))
}
