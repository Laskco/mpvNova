package app.mpvnova.player

import androidx.preference.PreferenceManager
import app.mpvnova.player.autosync.AutoSyncFailureReason
import app.mpvnova.player.autosync.AutoSyncRequest
import app.mpvnova.player.autosync.AutoSyncResult
import app.mpvnova.player.autosync.ExternalSubtitleAutoSync
import java.io.File
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal const val PREF_AUTO_SYNC_EXTERNAL_SUBTITLES = "auto_sync_external_subtitles"

internal class AutoSyncSessionState {
    private val activeCancel = AtomicReference<AtomicBoolean?>(null)

    fun startNew(): AtomicBoolean {
        val next = AtomicBoolean(false)
        activeCancel.getAndSet(next)?.set(true)
        return next
    }

    fun clearIfCurrent(flag: AtomicBoolean) {
        activeCancel.compareAndSet(flag, null)
    }

    fun cancelActive() {
        activeCancel.getAndSet(null)?.set(true)
    }
}

private val AUTO_SYNC_EXECUTOR = Executors.newSingleThreadExecutor { task ->
    Thread(task, "SubAutoSync").apply { isDaemon = true }
}

private val BITMAP_SUB_CODECS = setOf(
    "hdmv_pgs_subtitle",
    "dvd_subtitle",
    "dvb_subtitle",
    "xsub",
    "hdmv_text_subtitle",
)

private val BITMAP_SUB_EXTENSIONS = setOf("sup", "idx", "sub", "pgs")

internal fun MPVActivity.canAutoSyncCurrentSubtitle(): Boolean {
    if (psc.sid == -1) return false
    val selectedSub = player.trackSnapshot.firstOrNull { it.type == "sub" && it.id == psc.sid }
    val isExternal = selectedSub?.external ?: (mpvGetPropertyBoolean("current-tracks/sub/external") == true)
    if (!isExternal) return false
    val extPath = (selectedSub?.externalFilename ?: mpvGetPropertyString("current-tracks/sub/external-filename"))
        ?.takeIf { it.isNotBlank() } ?: return false
    if (!isSupportedAutoSyncPath(extPath) || hasBitmapSubExtension(extPath)) return false
    val mediaPath = currentMpvPath()?.takeIf { it.isNotBlank() } ?: return false
    if (!isSupportedAutoSyncPath(mediaPath)) return false
    return hasEmbeddedTextSubtitleTrack()
}

internal fun MPVActivity.triggerExternalSubtitleAutoSync(
    manual: Boolean,
    onComplete: () -> Unit = {},
) {
    val requestContext = buildAutoSyncContext()
    if (requestContext == null) {
        if (manual) {
            showToast(getString(R.string.sub_auto_sync_title), getString(R.string.sub_auto_sync_unavailable))
        }
        onComplete()
        return
    }
    val cancelFlag = autoSync.startNew()
    if (manual) {
        showToast(getString(R.string.sub_auto_sync_title), getString(R.string.sub_auto_sync_running), cancel = true)
    }
    val activityRef = WeakReference(this)
    AUTO_SYNC_EXECUTOR.execute {
        val result = ExternalSubtitleAutoSync.run(requestContext.request, cancelFlag)
        val activity = activityRef.get()
        if (activity == null) {
            discardRetimedOutput(result)
            return@execute
        }
        activity.runOnUiThread {
            activity.finishAutoSyncResult(requestContext, cancelFlag, result, manual, onComplete)
        }
    }
}

internal fun MPVActivity.maybeAutoSyncExternalSubtitleAfterAdd() {
    val enabled = PreferenceManager.getDefaultSharedPreferences(this)
        .getBoolean(PREF_AUTO_SYNC_EXTERNAL_SUBTITLES, false)
    if (!enabled) return
    eventUiHandler.postDelayed({
        if (!activityIsDestroying && !isFinishing && !isDestroyed && canAutoSyncCurrentSubtitle()) {
            triggerExternalSubtitleAutoSync(manual = false)
        }
    }, AUTO_SYNC_AFTER_ADD_DELAY_MS)
}

internal fun MPVActivity.cancelAutoSyncAndCleanupCache() {
    autoSync.cancelActive()
    val dir: File = cacheDir
    AUTO_SYNC_EXECUTOR.execute { ExternalSubtitleAutoSync.cleanupCacheDir(dir) }
}

private data class AutoSyncRunContext(
    val request: AutoSyncRequest,
    val fileGeneration: Long,
    val originalSid: Int,
)

private fun MPVActivity.buildAutoSyncContext(): AutoSyncRunContext? {
    if (!canAutoSyncCurrentSubtitle()) return null
    val mediaPath = currentMpvPath()?.takeIf { it.isNotBlank() } ?: return null
    val externalPath = mpvGetPropertyString("current-tracks/sub/external-filename")
        ?.takeIf { it.isNotBlank() } ?: return null
    val preferredLang = mpvGetPropertyString("current-tracks/sub/lang")
    return AutoSyncRunContext(
        request = AutoSyncRequest(
            mediaPath = mediaPath,
            externalSubtitlePath = externalPath,
            preferredLanguage = preferredLang,
            httpHeaders = collectCurrentMpvHttpHeaders(),
            cacheDir = cacheDir,
        ),
        fileGeneration = playbackSession.fileReplacementGeneration,
        originalSid = player.sid,
    )
}

private fun MPVActivity.finishAutoSyncResult(
    ctx: AutoSyncRunContext,
    cancelFlag: AtomicBoolean,
    result: AutoSyncResult,
    manual: Boolean,
    onComplete: () -> Unit,
) {
    autoSync.clearIfCurrent(cancelFlag)
    if (activityIsDestroying || isFinishing || isDestroyed) {
        discardRetimedOutput(result)
        return
    }
    if (cancelFlag.get() || playbackSession.fileReplacementGeneration != ctx.fileGeneration) {
        discardRetimedOutput(result)
        onComplete()
        return
    }
    val currentExt = mpvGetPropertyString("current-tracks/sub/external-filename")
    if (currentExt != ctx.request.externalSubtitlePath) {
        discardRetimedOutput(result)
        onComplete()
        return
    }
    applyAutoSyncResult(result, manual)
    onComplete()
}

private fun discardRetimedOutput(result: AutoSyncResult) {
    if (result is AutoSyncResult.LoadRetimedFile) {
        AUTO_SYNC_EXECUTOR.execute { File(result.filePath).delete() }
    }
}

private fun MPVActivity.applyAutoSyncResult(result: AutoSyncResult, manual: Boolean) {
    when (result) {
        is AutoSyncResult.ApplyDelay -> {
            val clamped = result.offsetMs.coerceIn(
                secondsToDelayMillis(SUB_DELAY_MIN_SEC),
                secondsToDelayMillis(SUB_DELAY_MAX_SEC),
            )
            setPrimarySubDelayMs(clamped)
            if (result.alreadySynced) {
                if (manual) {
                    showToast(
                        getString(R.string.sub_auto_sync_title),
                        getString(R.string.sub_auto_sync_already_synced),
                        cancel = true,
                    )
                }
            } else {
                showToast(
                    getString(R.string.sub_auto_sync_title),
                    getString(R.string.sub_auto_sync_applied_delay, formatAudioDelayMs(clamped)),
                    cancel = true,
                )
            }
        }
        is AutoSyncResult.LoadRetimedFile -> {
            mpvCommand(arrayOf("sub-add", result.filePath, "select"))
            setPrimarySubDelayMs(0L)
            showToast(
                getString(R.string.sub_auto_sync_title),
                getString(R.string.sub_auto_sync_applied_retime),
                cancel = true,
            )
        }
        is AutoSyncResult.Failed -> {
            if (manual && result.reason != AutoSyncFailureReason.CANCELLED) {
                showToast(
                    getString(R.string.sub_auto_sync_title),
                    getString(autoSyncFailureMessageRes(result.reason)),
                    cancel = true,
                )
            }
        }
    }
}

private fun autoSyncFailureMessageRes(reason: AutoSyncFailureReason): Int = when (reason) {
    AutoSyncFailureReason.UNSUPPORTED_SOURCE -> R.string.sub_auto_sync_unsupported
    AutoSyncFailureReason.NO_EMBEDDED_REFERENCE -> R.string.sub_auto_sync_no_reference
    AutoSyncFailureReason.NO_EXTERNAL_CUES -> R.string.sub_auto_sync_no_external_cues
    AutoSyncFailureReason.NO_RELIABLE_FIT -> R.string.sub_auto_sync_no_fit
    AutoSyncFailureReason.IO_ERROR -> R.string.sub_auto_sync_failed_io
    AutoSyncFailureReason.CANCELLED -> R.string.sub_auto_sync_unavailable
}

private fun MPVActivity.hasEmbeddedTextSubtitleTrack(): Boolean {
    val snapshot = player.trackSnapshot
    if (snapshot.isNotEmpty()) {
        return snapshot.any { entry ->
            entry.type == "sub" && !entry.external && entry.codec.lowercase(Locale.ROOT) !in BITMAP_SUB_CODECS
        }
    }
    val count = mpvGetPropertyInt("track-list/count") ?: return false
    for (index in 0 until count) {
        val prefix = "track-list/$index"
        val isEmbeddedSub = mpvGetPropertyString("$prefix/type") == "sub" &&
            mpvGetPropertyBoolean("$prefix/external") != true
        if (isEmbeddedSub) {
            val codec = mpvGetPropertyString("$prefix/codec")?.lowercase(Locale.ROOT).orEmpty()
            if (codec !in BITMAP_SUB_CODECS) return true
        }
    }
    return false
}

internal fun collectCurrentMpvHttpHeaders(): Map<String, String> {
    val headers = linkedMapOf<String, String>()
    mpvGetPropertyString("user-agent")?.takeIf { it.isNotBlank() }?.let { headers["User-Agent"] = it }
    mpvGetPropertyString("referrer")?.takeIf { it.isNotBlank() }?.let { headers["Referer"] = it }
    val rawFields = mpvGetPropertyString("http-header-fields")?.takeIf { it.isNotBlank() }
    if (rawFields != null) {
        rawFields.split(HTTP_HEADER_SPLIT_REGEX).forEach { entry ->
            val colon = entry.indexOf(':')
            if (colon > 0) {
                val key = entry.substring(0, colon).trim()
                val value = entry.substring(colon + 1).trim()
                if (key.isNotEmpty() && value.isNotEmpty()) headers[key] = value
            }
        }
    }
    return headers
}

private fun isSupportedAutoSyncPath(path: String): Boolean {
    val lower = path.trim().lowercase(Locale.ROOT)
    return lower.startsWith("http://") ||
        lower.startsWith("https://") ||
        lower.startsWith("file://") ||
        !lower.contains("://")
}

private fun hasBitmapSubExtension(path: String): Boolean {
    val clean = path.substringBefore('?').substringBefore('#')
    val ext = clean.substringAfterLast('.', "").lowercase(Locale.ROOT)
    return ext in BITMAP_SUB_EXTENSIONS
}

private fun secondsToDelayMillis(seconds: Double): Long {
    return kotlin.math.round(seconds * MPV_MILLIS_PER_SECOND_DOUBLE).toLong()
}

private val HTTP_HEADER_SPLIT_REGEX = Regex("""\r?\n|,(?=[A-Za-z0-9-]+:)""")
private const val AUTO_SYNC_AFTER_ADD_DELAY_MS = 250L
