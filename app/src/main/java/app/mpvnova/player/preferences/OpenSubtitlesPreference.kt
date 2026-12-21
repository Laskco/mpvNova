package app.mpvnova.player.preferences

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.WindowManager
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import app.mpvnova.player.OpenSubtitlesClient
import app.mpvnova.player.OpenSubtitlesException
import app.mpvnova.player.OpenSubtitlesFailureReason
import app.mpvnova.player.OpenSubtitlesSettings
import app.mpvnova.player.R
import app.mpvnova.player.SubDlSubtitlesClient
import app.mpvnova.player.SubtitleProvider
import app.mpvnova.player.SubtitleProviderSettings
import app.mpvnova.player.WyzieSubtitlesClient
import app.mpvnova.player.databinding.DialogOpensubtitlesLoginBinding
import java.io.IOException
import java.net.HttpURLConnection
import java.util.concurrent.Executors
import java.util.concurrent.Future

class OpenSubtitlesPreference : StyledPreferenceFragment(R.xml.pref_opensubtitles) {
    override fun onPreferencesLoaded() {
        val osController = OpenSubtitlesPreferenceController(this)
        lifecycle.addObserver(osController)
        osController.bind()

        val wyzieClient = WyzieSubtitlesClient()
        val wyzieController = ApiKeySubtitleProviderController(
            fragment = this,
            config = ApiKeyProviderUiConfig(
                provider = SubtitleProvider.WYZIE,
                enabledPrefKey = SubtitleProviderSettings.WYZIE_ENABLED,
                apiKeyPrefKey = "wyzie_api_key",
                setupPrefKey = "wyzie_setup",
                keyHelpRes = R.string.wyzie_settings_key_help,
                keyRejectedRes = R.string.wyzie_settings_key_rejected,
                setupUrl = "https://sub.wyzie.io/redeem",
            ),
            verifyKeyRemote = wyzieClient::verifyApiKey,
            cancelRemote = wyzieClient::cancel,
        )
        lifecycle.addObserver(wyzieController)
        wyzieController.bind()

        val subdlClient = SubDlSubtitlesClient()
        val subdlController = ApiKeySubtitleProviderController(
            fragment = this,
            config = ApiKeyProviderUiConfig(
                provider = SubtitleProvider.SUBDL,
                enabledPrefKey = SubtitleProviderSettings.SUBDL_ENABLED,
                apiKeyPrefKey = "subdl_api_key",
                setupPrefKey = "subdl_setup",
                keyHelpRes = R.string.subdl_settings_key_help,
                keyRejectedRes = R.string.subdl_settings_key_rejected,
                setupUrl = "https://subdl.com/panel/api",
            ),
            verifyKeyRemote = subdlClient::verifyApiKey,
            cancelRemote = subdlClient::cancel,
        )
        lifecycle.addObserver(subdlController)
        subdlController.bind()
    }
}

private class OpenSubtitlesPreferenceController(
    private val fragment: OpenSubtitlesPreference,
) : DefaultLifecycleObserver {
    private val context = fragment.requireContext().applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val client = OpenSubtitlesClient()
    private var pending: Future<*>? = null
    private var generation = 0
    private var closed = false
    private var loginDialog: AlertDialog? = null
    private val keyPreference = requireNotNull(fragment.findPreference<Preference>("opensubtitles_api_key"))
    private val accountPreference = requireNotNull(fragment.findPreference<Preference>("opensubtitles_account"))
    private val signOutPreference = requireNotNull(fragment.findPreference<Preference>("opensubtitles_sign_out"))
    private val enabledPreference = requireNotNull(
        fragment.findPreference<SwitchPreferenceCompat>(OpenSubtitlesSettings.ENABLED),
    )

    fun bind() {
        keyPreference.setOnPreferenceClickListener { editKey(); true }
        accountPreference.setOnPreferenceClickListener { signIn(); true }
        signOutPreference.setOnPreferenceClickListener { signOut(); true }
        enabledPreference.setOnPreferenceChangeListener { _, _ ->
            OpenSubtitlesSettings.credentials(context) != null
        }
        fragment.findPreference<Preference>("opensubtitles_setup")?.setOnPreferenceClickListener {
            try {
                fragment.startActivity(Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://www.opensubtitles.com/en/consumers")))
            } catch (_: ActivityNotFoundException) {
                toast(R.string.os_settings_browser_unavailable)
            }
            true
        }
        refresh()
    }

    private fun refresh() {
        val credentials = OpenSubtitlesSettings.credentials(context)
        val busy = pending != null
        keyPreference.isEnabled = !busy
        keyPreference.setSummary(
            when {
                credentials == null -> R.string.os_settings_key_missing
                OpenSubtitlesSettings.isKeyVerified(context) -> R.string.os_settings_key_saved
                else -> R.string.os_settings_key_unverified
            },
        )
        if (credentials == null && enabledPreference.isChecked) {
            enabledPreference.isChecked = false
        }
        enabledPreference.isEnabled = credentials != null && !busy
        accountPreference.isEnabled = credentials != null && !busy
        signOutPreference.isVisible = credentials?.token?.isNotBlank() == true
        signOutPreference.isEnabled = !busy
        val username = OpenSubtitlesSettings.username(context)
        accountPreference.summary = if (username.isBlank()) fragment.getString(R.string.os_settings_guest)
            else fragment.getString(R.string.os_settings_signed_in, username)
    }

    private fun editKey() {
        fragment.showSettingsInputDialog(
            title = fragment.getString(R.string.os_settings_api_key),
            message = fragment.getString(R.string.os_settings_key_help),
            initialValue = OpenSubtitlesSettings.credentials(context)?.apiKey.orEmpty(),
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            secure = true,
            showClearAll = true,
            validate = { if (it.isBlank() || OpenSubtitlesSettings.validApiKey(it.trim())) null
                else fragment.getString(R.string.os_settings_key_invalid) },
        ) { value -> verifyKey(value.trim()) }
    }

    private fun verifyKey(key: String) {
        if (key.isEmpty()) {
            cancel()
            try {
                OpenSubtitlesSettings.clear(context)
            } catch (_: IOException) {
                toast(R.string.os_settings_remove_failed)
            }
            enabledPreference.isChecked = false
            refresh()
            return
        }
        keyPreference.setSummary(R.string.os_settings_checking)
        runOperation(
            operation = { client.verifyApiKey(key); key },
            success = {
                OpenSubtitlesSettings.saveVerifiedKey(context, it)
                enabledPreference.isChecked = true
                toast(R.string.os_settings_key_saved)
            },
            failure = {
                val message = if ((it as? OpenSubtitlesException)?.status in
                    listOf(HttpURLConnection.HTTP_UNAUTHORIZED, HttpURLConnection.HTTP_FORBIDDEN))
                    R.string.os_settings_key_rejected else failureMessage(it)
                Toast.makeText(context, fragment.failureText(it, message), Toast.LENGTH_LONG).show()
            },
        )
    }

    private fun signIn() {
        val credentials = OpenSubtitlesSettings.credentials(context) ?: return
        val binding = DialogOpensubtitlesLoginBinding.inflate(fragment.layoutInflater)
        binding.osUsername.setText(OpenSubtitlesSettings.username(context))
        val dialog = AlertDialog.Builder(fragment.requireContext()).setView(binding.root).create()
        loginDialog = dialog
        binding.osLoginCancel.setOnClickListener { dialog.dismiss() }
        binding.osLoginClear.setOnClickListener {
            cancel()
            binding.osUsername.text?.clear()
            binding.osPassword.text?.clear()
            binding.osUsername.error = null
            binding.osPassword.error = null
            binding.osLoginStatus.text = ""
            binding.osLoginConfirm.isEnabled = true
            binding.osUsername.requestFocus()
            refresh()
        }
        binding.osLoginConfirm.setOnClickListener {
            val username = binding.osUsername.text.toString().trim()
            val password = binding.osPassword.text.toString()
            if (username.isEmpty() || password.isEmpty()) {
                binding.osLoginStatus.setText(R.string.os_settings_credentials_required)
            } else {
                binding.osLoginConfirm.isEnabled = false
                binding.osLoginStatus.setText(R.string.os_settings_signing_in)
                runOperation(
                    operation = { client.login(credentials.apiKey, username, password) },
                    success = {
                        OpenSubtitlesSettings.saveSession(context, it)
                        binding.osPassword.text?.clear()
                        dialog.dismiss()
                    },
                    failure = {
                        binding.osPassword.text?.clear()
                        binding.osLoginConfirm.isEnabled = true
                        val unauthorized = (it as? OpenSubtitlesException)?.status ==
                            HttpURLConnection.HTTP_UNAUTHORIZED
                        binding.osLoginStatus.text = fragment.failureText(it, if (unauthorized)
                            R.string.os_settings_login_failed else failureMessage(it))
                    },
                    saveFailure = {
                        binding.osPassword.text?.clear()
                        binding.osLoginConfirm.isEnabled = true
                        binding.osLoginStatus.setText(R.string.os_settings_save_failed)
                    },
                )
            }
        }
        dialog.setOnDismissListener {
            binding.osPassword.text?.clear()
            loginDialog = null
            cancel()
            if (!closed) refresh()
        }
        dialog.show()
        dialog.styleAsTvPanel()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        binding.osUsername.requestFocus()
    }

    private fun signOut() {
        val credentials = OpenSubtitlesSettings.credentials(context) ?: return
        try {
            OpenSubtitlesSettings.clearSession(context)
        } catch (_: IOException) {
            toast(R.string.os_settings_save_failed)
            return
        }
        refresh()
        runOperation(operation = { client.logout(credentials) }, success = {}, failure = {})
    }

    private fun <T> runOperation(
        operation: () -> T,
        success: (T) -> Unit,
        failure: (IOException) -> Unit,
        saveFailure: () -> Unit = { toast(R.string.os_settings_save_failed) },
    ) {
        cancel()
        val requestGeneration = generation
        pending = worker.submit {
            val result = try { Result.success(operation()) } catch (error: IOException) { Result.failure(error) }
            handler.post {
                if (closed || generation != requestGeneration || !fragment.isAdded) return@post
                pending = null
                result.fold(
                    onSuccess = { value ->
                        try { success(value) } catch (_: IOException) { saveFailure() }
                    },
                    onFailure = { failure(it as IOException) },
                )
                refresh()
            }
        }
        enabledPreference.isEnabled = false
        keyPreference.isEnabled = false
        accountPreference.isEnabled = false
        signOutPreference.isEnabled = false
    }

    private fun failureMessage(error: IOException): Int = when ((error as? OpenSubtitlesException)?.status) {
        HttpURLConnection.HTTP_FORBIDDEN -> R.string.os_search_forbidden
        HTTP_TOO_MANY_REQUESTS -> R.string.os_settings_rate_limit
        else -> when ((error as? OpenSubtitlesException)?.reason) {
            OpenSubtitlesFailureReason.NETWORK -> R.string.os_settings_unavailable
            OpenSubtitlesFailureReason.TIMEOUT -> R.string.os_settings_timeout
            OpenSubtitlesFailureReason.INVALID_RESPONSE -> R.string.os_settings_invalid_response
            else -> R.string.os_settings_request_failed
        }
    }

    private fun toast(resource: Int) = Toast.makeText(context, resource, Toast.LENGTH_LONG).show()

    private fun cancel() {
        generation++
        client.cancel()
        pending?.cancel(true)
        pending = null
    }

    override fun onDestroy(owner: LifecycleOwner) {
        closed = true
        loginDialog?.dismiss()
        cancel()
        worker.shutdownNow()
        handler.removeCallbacksAndMessages(null)
    }
}

private fun OpenSubtitlesPreference.failureText(error: IOException, resource: Int): String {
    val text = getString(resource)
    val status = (error as? OpenSubtitlesException)?.status ?: return text
    return getString(R.string.os_error_http_status, text, status)
}

private data class ApiKeyProviderUiConfig(
    val provider: SubtitleProvider,
    val enabledPrefKey: String,
    val apiKeyPrefKey: String,
    val setupPrefKey: String,
    val keyHelpRes: Int,
    val keyRejectedRes: Int,
    val setupUrl: String,
)

private class ApiKeySubtitleProviderController(
    private val fragment: OpenSubtitlesPreference,
    private val config: ApiKeyProviderUiConfig,
    private val verifyKeyRemote: (String) -> Unit,
    private val cancelRemote: () -> Unit,
) : DefaultLifecycleObserver {
    private val context = fragment.requireContext().applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var pending: Future<*>? = null
    private var generation = 0
    private var closed = false
    private val enabledPreference = requireNotNull(
        fragment.findPreference<SwitchPreferenceCompat>(config.enabledPrefKey),
    )
    private val keyPreference = requireNotNull(fragment.findPreference<Preference>(config.apiKeyPrefKey))

    fun bind() {
        keyPreference.setOnPreferenceClickListener { editKey(); true }
        enabledPreference.setOnPreferenceChangeListener { _, _ ->
            SubtitleProviderSettings.apiKey(context, config.provider) != null
        }
        fragment.findPreference<Preference>(config.setupPrefKey)?.setOnPreferenceClickListener {
            try {
                fragment.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(config.setupUrl)))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, R.string.os_settings_browser_unavailable, Toast.LENGTH_LONG).show()
            }
            true
        }
        refresh()
    }

    private fun refresh() {
        val hasKey = SubtitleProviderSettings.apiKey(context, config.provider) != null
        val busy = pending != null
        keyPreference.isEnabled = !busy
        keyPreference.setSummary(
            when {
                !hasKey -> R.string.os_settings_key_missing
                SubtitleProviderSettings.isKeyVerified(context, config.provider) -> R.string.os_settings_key_saved
                else -> R.string.os_settings_key_unverified
            },
        )
        enabledPreference.isEnabled = hasKey && !busy
        if (!hasKey && enabledPreference.isChecked) {
            enabledPreference.isChecked = false
        }
    }

    private fun editKey() {
        fragment.showSettingsInputDialog(
            title = fragment.getString(R.string.os_settings_api_key),
            message = fragment.getString(config.keyHelpRes),
            initialValue = SubtitleProviderSettings.apiKey(context, config.provider).orEmpty(),
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            secure = true,
            showClearAll = true,
            validate = {
                if (it.isBlank() || SubtitleProviderSettings.validApiKey(it.trim())) null
                else fragment.getString(R.string.os_settings_key_invalid)
            },
        ) { value -> verifyKey(value.trim()) }
    }

    private fun verifyKey(key: String) {
        if (key.isEmpty()) {
            cancel()
            try {
                SubtitleProviderSettings.clear(context, config.provider)
            } catch (_: IOException) {
                Toast.makeText(context, R.string.os_settings_remove_failed, Toast.LENGTH_LONG).show()
            }
            enabledPreference.isChecked = false
            refresh()
            return
        }
        keyPreference.setSummary(R.string.os_settings_checking)
        cancel()
        val requestGeneration = generation
        pending = worker.submit {
            val result = try {
                verifyKeyRemote(key)
                Result.success(key)
            } catch (error: IOException) {
                Result.failure(error)
            } catch (error: IllegalArgumentException) {
                Result.failure(IOException("Verification failed", error))
            } catch (error: SecurityException) {
                Result.failure(IOException("Verification failed", error))
            }
            handler.post {
                if (closed || generation != requestGeneration || !fragment.isAdded) return@post
                pending = null
                result.fold(
                    onSuccess = { verified ->
                        try {
                            SubtitleProviderSettings.saveVerifiedKey(context, config.provider, verified)
                            enabledPreference.isChecked = true
                            Toast.makeText(context, R.string.os_settings_key_saved, Toast.LENGTH_LONG).show()
                        } catch (_: IOException) {
                            Toast.makeText(context, R.string.sub_settings_save_failed, Toast.LENGTH_LONG).show()
                        }
                    },
                    onFailure = { err ->
                        val ioErr = (err as? IOException) ?: IOException("Verification failed", err)
                        val res = providerFailureRes(ioErr)
                        Toast.makeText(context, fragment.failureText(ioErr, res), Toast.LENGTH_LONG).show()
                    },
                )
                refresh()
            }
        }
        enabledPreference.isEnabled = false
        keyPreference.isEnabled = false
    }

    private fun providerFailureRes(error: IOException): Int {
        val osErr = error as? OpenSubtitlesException
        return when {
            osErr?.status in listOf(HttpURLConnection.HTTP_UNAUTHORIZED, HttpURLConnection.HTTP_FORBIDDEN) ||
                osErr?.reason == OpenSubtitlesFailureReason.AUTHENTICATION -> config.keyRejectedRes
            osErr?.status == HTTP_TOO_MANY_REQUESTS ||
                osErr?.reason == OpenSubtitlesFailureReason.RATE_LIMIT -> R.string.os_settings_rate_limit
            osErr?.reason == OpenSubtitlesFailureReason.QUOTA -> R.string.sub_settings_quota
            osErr?.reason == OpenSubtitlesFailureReason.NETWORK -> R.string.sub_settings_unavailable
            osErr?.reason == OpenSubtitlesFailureReason.TIMEOUT -> R.string.sub_settings_timeout
            osErr?.reason == OpenSubtitlesFailureReason.INVALID_RESPONSE -> R.string.sub_settings_invalid_response
            else -> R.string.sub_settings_request_failed
        }
    }

    private fun cancel() {
        generation++
        cancelRemote()
        pending?.cancel(true)
        pending = null
    }

    override fun onDestroy(owner: LifecycleOwner) {
        closed = true
        cancel()
        worker.shutdownNow()
        handler.removeCallbacksAndMessages(null)
    }
}

private const val HTTP_TOO_MANY_REQUESTS = 429
