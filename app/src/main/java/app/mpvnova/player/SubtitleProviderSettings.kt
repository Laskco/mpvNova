package app.mpvnova.player

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import androidx.preference.PreferenceManager
import org.json.JSONException
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypted credential and toggle storage for Wyzie Subs and SubDL, plus unified multi-provider helpers.
 */
@Suppress("TooManyFunctions")
internal object SubtitleProviderSettings {
    const val WYZIE_ENABLED = "wyzie_subtitles_enabled"
    const val SUBDL_ENABLED = "subdl_subtitles_enabled"
    const val SELECTED_PROVIDER = "online_subtitles_provider"
    const val PROVIDER_ALL = "all"

    private const val KEY_ALIAS = "mpvnova-subtitle-providers-v1"
    private const val MAX_AUTH_BYTES = 16384
    private const val AUTH_TAG_BITS = 128
    private const val IV_BYTES = 12
    private const val MIN_KEY_LENGTH = 8
    private const val MAX_KEY_LENGTH = 512
    private const val FIRST_HEADER_CHARACTER = 33
    private const val LAST_HEADER_CHARACTER = 126

    private class CachedSecret(
        val path: String,
        val state: JSONObject?,
    )

    private val cache = mutableMapOf<SubtitleProvider, CachedSecret>()
    private val prewarmStarted = AtomicBoolean(false)

    fun prewarmAsync(context: Context) {
        if (!prewarmStarted.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        Thread(
            {
                val ok = warmStep { OpenSubtitlesSettings.isAvailable(appContext) } and
                    warmStep { isWyzieAvailable(appContext) } and
                    warmStep { isSubDlAvailable(appContext) } and
                    warmStep { loadSubtitleStylePresets(PreferenceManager.getDefaultSharedPreferences(appContext)) }
                if (!ok) prewarmStarted.set(false)
            },
            "mpvNova-sub-prewarm",
        ).apply { isDaemon = true }.start()
    }

    @Suppress("TooGenericExceptionCaught")
    private fun warmStep(block: () -> Unit): Boolean = try {
        block()
        true
    } catch (_: RuntimeException) {
        false
    }

    fun validApiKey(value: String): Boolean = value.length in MIN_KEY_LENGTH..MAX_KEY_LENGTH &&
        value.all { it.code in FIRST_HEADER_CHARACTER..LAST_HEADER_CHARACTER }

    fun isAnyProviderAvailable(context: Context): Boolean =
        OpenSubtitlesSettings.isAvailable(context) ||
            isWyzieAvailable(context) ||
            isSubDlAvailable(context)

    fun enabledProviders(context: Context): List<SubtitleProvider> = buildList {
        if (OpenSubtitlesSettings.isAvailable(context)) add(SubtitleProvider.OPENSUBTITLES)
        if (isWyzieAvailable(context)) add(SubtitleProvider.WYZIE)
        if (isSubDlAvailable(context)) add(SubtitleProvider.SUBDL)
    }

    fun configuredSummary(context: Context): String {
        val enabled = enabledProviders(context)
        return if (enabled.isEmpty()) {
            context.getString(R.string.sub_providers_summary_none)
        } else {
            enabled.joinToString(", ") { it.displayName }
        }
    }

    fun allSecrets(context: Context): List<String> = buildList {
        OpenSubtitlesSettings.credentials(context)?.let { auth ->
            if (auth.apiKey.isNotEmpty()) add(auth.apiKey)
            if (auth.token.isNotEmpty()) add(auth.token)
        }
        apiKey(context, SubtitleProvider.WYZIE)?.takeIf { it.isNotEmpty() }?.let(::add)
        apiKey(context, SubtitleProvider.SUBDL)?.takeIf { it.isNotEmpty() }?.let(::add)
    }

    fun selectedProviderFilter(context: Context): String =
        PreferenceManager.getDefaultSharedPreferences(context)
            .getString(SELECTED_PROVIDER, PROVIDER_ALL)
            ?: PROVIDER_ALL

    fun setSelectedProviderFilter(context: Context, value: String) {
        PreferenceManager.getDefaultSharedPreferences(context)
            .edit()
            .putString(SELECTED_PROVIDER, value)
            .apply()
    }

    fun isWyzieAvailable(context: Context): Boolean =
        PreferenceManager.getDefaultSharedPreferences(context).getBoolean(WYZIE_ENABLED, false) &&
            apiKey(context, SubtitleProvider.WYZIE) != null

    fun isSubDlAvailable(context: Context): Boolean =
        PreferenceManager.getDefaultSharedPreferences(context).getBoolean(SUBDL_ENABLED, false) &&
            apiKey(context, SubtitleProvider.SUBDL) != null

    fun apiKey(context: Context, provider: SubtitleProvider): String? {
        if (provider == SubtitleProvider.OPENSUBTITLES) {
            return OpenSubtitlesSettings.credentials(context)?.apiKey
        }
        return read(context, provider)?.optString("key")?.takeIf(::validApiKey)
    }

    fun isKeyVerified(context: Context, provider: SubtitleProvider): Boolean {
        if (provider == SubtitleProvider.OPENSUBTITLES) {
            return OpenSubtitlesSettings.isKeyVerified(context)
        }
        return read(context, provider)?.optBoolean("key_verified", false) == true
    }

    fun saveVerifiedKey(context: Context, provider: SubtitleProvider, key: String) {
        require(provider != SubtitleProvider.OPENSUBTITLES)
        require(validApiKey(key))
        val state = JSONObject().put("key", key).put("key_verified", true)
        write(context, provider, state)
    }

    @Synchronized
    fun clear(context: Context, provider: SubtitleProvider) {
        require(provider != SubtitleProvider.OPENSUBTITLES)
        cache.remove(provider)
        val enabledPref = enabledPrefKey(provider)
        PreferenceManager.getDefaultSharedPreferences(context)
            .edit()
            .putBoolean(enabledPref, false)
            .apply()
        val file = authFile(context, provider)
        file.delete()
        val base = file.baseFile
        if (listOf(base, File(base.path + ".bak"), File(base.path + ".new")).any { it.exists() }) {
            throw IOException("Could not remove ${provider.displayName} credentials")
        }
    }

    private fun enabledPrefKey(provider: SubtitleProvider): String = when (provider) {
        SubtitleProvider.WYZIE -> WYZIE_ENABLED
        SubtitleProvider.SUBDL -> SUBDL_ENABLED
        SubtitleProvider.OPENSUBTITLES -> OpenSubtitlesSettings.ENABLED
    }

    @Synchronized
    private fun read(context: Context, provider: SubtitleProvider): JSONObject? {
        val file = authFile(context, provider)
        val base = file.baseFile
        val cached = cache[provider]?.takeIf { it.path == base.absolutePath }
        if (cached != null) return cached.state
        val decoded = readUncached(file)
        if (decoded != null || !base.exists()) {
            cache[provider] = CachedSecret(base.absolutePath, decoded)
        }
        return decoded
    }

    private fun readUncached(file: AtomicFile): JSONObject? = try {
        file.openRead().use { stream ->
            val buffer = ByteArray(MAX_AUTH_BYTES + 1)
            var size = 0
            while (size < buffer.size) {
                val count = stream.read(buffer, size, buffer.size - size)
                if (count < 0) break
                size += count
            }
            val bytes = buffer.copyOf(size)
            if (bytes.size !in (IV_BYTES + 1)..MAX_AUTH_BYTES || bytes[0].toInt() != 1) {
                null
            } else {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(
                    Cipher.DECRYPT_MODE,
                    secretKey(),
                    GCMParameterSpec(AUTH_TAG_BITS, bytes.copyOfRange(1, IV_BYTES + 1)),
                )
                val raw = String(cipher.doFinal(bytes, IV_BYTES + 1, bytes.size - IV_BYTES - 1), Charsets.UTF_8)
                JSONObject(raw)
            }
        }
    } catch (_: IOException) {
        null
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: JSONException) {
        null
    }

    @Synchronized
    private fun write(context: Context, provider: SubtitleProvider, state: JSONObject) {
        cache.remove(provider)
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey())
            val bytes = byteArrayOf(1) + cipher.iv + cipher.doFinal(state.toString().toByteArray(Charsets.UTF_8))
            requireAuthSize(bytes)
            val file = authFile(context, provider)
            val stream = file.startWrite()
            try {
                stream.write(bytes)
                file.finishWrite(stream)
            } catch (error: IOException) {
                file.failWrite(stream)
                throw error
            }
            verifyWritten(file, bytes)
            cache[provider] = CachedSecret(file.baseFile.absolutePath, state)
        } catch (error: GeneralSecurityException) {
            throw IOException("Could not save ${provider.displayName} credentials", error)
        }
    }

    private fun requireAuthSize(bytes: ByteArray) {
        if (bytes.size > MAX_AUTH_BYTES) throw IOException("Credentials exceed size limit")
    }

    private fun verifyWritten(file: AtomicFile, expected: ByteArray) {
        file.openRead().use { input ->
            val saved = ByteArray(expected.size)
            DataInputStream(input).readFully(saved)
            if (!saved.contentEquals(expected) || input.read() != -1) {
                throw IOException("Could not verify saved subtitle credentials")
            }
        }
    }

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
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

    private fun authFile(context: Context, provider: SubtitleProvider): AtomicFile {
        val name = when (provider) {
            SubtitleProvider.WYZIE -> "wyzie-subtitles-auth"
            SubtitleProvider.SUBDL -> "subdl-subtitles-auth"
            SubtitleProvider.OPENSUBTITLES -> "opensubtitles-auth"
        }
        return AtomicFile(File(context.noBackupFilesDir, name))
    }
}
