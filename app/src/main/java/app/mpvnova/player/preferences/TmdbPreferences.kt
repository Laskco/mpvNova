package app.mpvnova.player.preferences

import android.text.InputType
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import app.mpvnova.player.R
import app.mpvnova.player.TmdbSettings
import app.mpvnova.player.TmdbKeyVerifier
import app.mpvnova.player.TmdbKeyVerification
import java.io.IOException
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

internal fun PreferenceFragmentCompat.bindTmdbPreferences() {
    val tokenPreference = findPreference<Preference>(TmdbSettings.TOKEN_ACTION) ?: return
    val verification = TmdbPreferenceVerification(this, tokenPreference)
    lifecycle.addObserver(verification)
    verification.restoreOrVerify()
    tokenPreference.setOnPreferenceClickListener {
        verification.openTokenDialog()
        true
    }
}

private class TmdbPreferenceVerification(
    private val fragment: PreferenceFragmentCompat,
    private val preference: Preference,
) : DefaultLifecycleObserver {
    private val context = fragment.requireContext().applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val worker = ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, LinkedBlockingQueue())
    private var pending: Future<*>? = null
    private val pendingSaves = AtomicInteger(0)
    @Volatile
    private var generation = 0
    @Volatile
    private var closed = false
    private var dialogLoadPending = false

    private fun submitWorker(task: () -> Unit): Future<*>? = try {
        worker.submit(task)
    } catch (_: RejectedExecutionException) {
        null
    }

    fun restoreOrVerify() {
        TmdbSettings.peekToken()?.let { cached ->
            applySummary(cached, TmdbSettings.verificationResult())
            if (cached.isNotEmpty() && TmdbSettings.verificationResult() == null) verifyKey(cached)
            return
        }
        val requestGeneration = generation
        submitWorker {
            if (closed) return@submitWorker
            val key = TmdbSettings.token(context)
            val result = TmdbSettings.verificationResult()
            handler.post {
                if (closed || generation != requestGeneration) return@post
                applySummary(key, result)
                if (key.isNotEmpty() && result == null) verifyKey(key)
            }
        }
    }

    fun openTokenDialog() {
        val cached = TmdbSettings.peekToken()
        if (cached != null) {
            showTokenInputDialog(cached)
            return
        }
        if (dialogLoadPending || closed) return
        dialogLoadPending = true
        val submitted = submitWorker {
            val loaded = if (closed) "" else TmdbSettings.token(context)
            handler.post {
                dialogLoadPending = false
                if (!closed && fragment.isAdded && fragment.isResumed) {
                    showTokenInputDialog(loaded)
                }
            }
        }
        if (submitted == null) {
            dialogLoadPending = false
        }
    }

    private fun showTokenInputDialog(initialToken: String) {
        if (closed || !fragment.isAdded) return
        fragment.showSettingsInputDialog(
            title = fragment.getString(R.string.tmdb_token_title),
            message = fragment.getString(R.string.tmdb_token_help),
            initialValue = initialToken,
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            validate = { value ->
                if (TmdbSettings.validApiKeyInput(TmdbSettings.normalizeToken(value))) null
                else fragment.getString(R.string.tmdb_token_invalid)
            },
        ) { value ->
            val token = TmdbSettings.normalizeToken(value)
            if (!TmdbSettings.validApiKeyInput(token)) {
                Toast.makeText(context, R.string.tmdb_token_invalid, Toast.LENGTH_LONG).show()
            } else {
                saveAndVerify(token)
            }
        }
    }

    private fun saveAndVerify(token: String) {
        cancelPending()
        if (closed) return
        preference.setSummary(if (token.isEmpty()) R.string.tmdb_token_missing else R.string.tmdb_key_checking)
        val requestGeneration = generation
        pendingSaves.incrementAndGet()
        pending = submitWorker {
            val saved = saveTokenSafely(token)
            if (!saved) {
                postSaveOutcome(requestGeneration, R.string.tmdb_token_save_failed, restoreCachedSummary = true)
                return@submitWorker
            }
            if (token.isEmpty()) {
                postSaveOutcome(requestGeneration, R.string.tmdb_token_removed, restoreCachedSummary = false)
                return@submitWorker
            }
            handler.post {
                if (!closed && generation == requestGeneration && fragment.isResumed) {
                    Toast.makeText(context, R.string.tmdb_key_checking, Toast.LENGTH_LONG).show()
                }
            }
            runVerificationOnWorker(token, requestGeneration)
        }
        if (pending == null) {
            pendingSaves.decrementAndGet()
        }
    }

    private fun saveTokenSafely(token: String): Boolean = try {
        TmdbSettings.saveToken(context, token)
        true
    } catch (_: IOException) {
        false
    } finally {
        pendingSaves.decrementAndGet()
    }

    private fun postSaveOutcome(
        requestGeneration: Int,
        toastRes: Int,
        restoreCachedSummary: Boolean,
    ) {
        handler.post {
            if (closed || generation != requestGeneration) return@post
            pending = null
            if (restoreCachedSummary) {
                applySummary(TmdbSettings.peekToken().orEmpty(), TmdbSettings.verificationResult())
            } else {
                applySummary("", null)
            }
            if (fragment.isResumed) {
                Toast.makeText(context, toastRes, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun applySummary(key: String, verification: TmdbKeyVerification?) {
        preference.setSummary(
            if (key.isEmpty()) R.string.tmdb_token_missing
            else verification?.summaryRes() ?: R.string.tmdb_token_saved,
        )
    }

    fun verifyKey(key: String) {
        cancelPending()
        applySummary(key, TmdbSettings.verificationResult())
        if (key.isEmpty() || closed) return
        preference.setSummary(R.string.tmdb_key_checking)
        val requestGeneration = generation
        pending = submitWorker {
            runVerificationOnWorker(key, requestGeneration)
        }
    }

    private fun runVerificationOnWorker(key: String, requestGeneration: Int) {
        if (closed || generation != requestGeneration) return
        val result = TmdbKeyVerifier().verify(key)
        if (closed || generation != requestGeneration) return
        val recorded = TmdbSettings.recordVerification(context, key, result)
        handler.post {
            if (!closed && generation == requestGeneration && recorded) {
                pending = null
                applySummary(key, result)
                if (fragment.isResumed) Toast.makeText(context, result.summaryRes(), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun cancelPending() {
        generation++
        if (pendingSaves.get() <= 0) {
            pending?.cancel(true)
        }
        pending = null
        worker.purge()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        closed = true
        val saving = pendingSaves.get() > 0
        cancelPending()
        if (saving) {
            // Allow an already-confirmed Keystore/AtomicFile save to finish cleanly.
            worker.shutdown()
        } else {
            worker.shutdownNow()
        }
        handler.removeCallbacksAndMessages(null)
    }
}

private fun TmdbKeyVerification.summaryRes(): Int = when (this) {
    TmdbKeyVerification.VERIFIED -> R.string.tmdb_key_verified
    TmdbKeyVerification.REJECTED -> R.string.tmdb_key_rejected
    TmdbKeyVerification.UNAVAILABLE -> R.string.tmdb_key_unavailable
}
