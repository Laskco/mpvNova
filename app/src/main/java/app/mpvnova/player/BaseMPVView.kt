package app.mpvnova.player

import android.content.Context
import android.util.AttributeSet
import android.util.Log
import android.view.SurfaceHolder
import android.view.SurfaceView
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

// Contains only the essential code needed to get a picture on the screen

abstract class BaseMPVView(
    context: Context,
    attrs: AttributeSet,
) : SurfaceView(context, attrs), SurfaceHolder.Callback {
    /**
     * Initialize libmpv.
     *
     * Call this once before the view is shown.
     */
    @Suppress("TooGenericExceptionCaught")
    fun initialize(
        configDir: String,
        cacheDir: String,
        beforeInit: () -> Unit = {},
    ): Boolean {
        if (!MpvRuntimeOwnership.tryAcquire(this))
            return false
        ownsRuntime = true

        try {
            mpvCreate(context.applicationContext)
            BundledFfmpegVersionLogger.log(context.applicationContext)

            /* set normal options (user-supplied config can override) */
            mpvSetOptionString("config", "yes")
            mpvSetOptionString("config-dir", configDir)
            for (opt in arrayOf("gpu-shader-cache-dir", "icc-cache-dir"))
                mpvSetOptionString(opt, cacheDir)
            initOptions()
            beforeInit()

            mpvInit()

            /* set hardcoded options */
            postInitOptions()
            // could mess up VO init before surfaceCreated() is called
            mpvSetOptionString("force-window", "no")
            // need to idle at least once for playFile() logic to work
            mpvSetOptionString("idle", "once")

            holder.addCallback(this)
            observeProperties()
            return true
        } catch (error: Throwable) {
            ownsRuntime = false
            MpvRuntimeOwnership.destroyAndRelease(this) {
                runCatching { mpvDestroy() }
            }
            throw error
        }
    }

    /**
     * Deinitialize libmpv.
     *
     * Call this once before the view is destroyed.
     */
    fun destroy() {
        if (!ownsRuntime)
            return

        // Disable surface callbacks to avoid using uninitialized mpv state
        holder.removeCallback(this)

        try {
            MpvRuntimeOwnership.destroyAndRelease(this) {
                mpvDestroy()
            }
        } finally {
            ownsRuntime = false
        }
    }

    protected abstract fun initOptions()
    protected abstract fun postInitOptions()

    protected abstract fun observeProperties()

    private var filePath: String? = null
    private var queuedPrecedingPaths: List<String> = emptyList()
    private var queuedFollowingPaths: List<String> = emptyList()
    private var ownsRuntime = false
    private var lastSurfaceWidth = -1
    private var lastSurfaceHeight = -1

    /**
     * Set the initial file (and optional preceding/following playlist items) to play once ready.
     */
    fun playFile(
        filePath: String,
        followingPaths: List<String> = emptyList(),
        precedingPaths: List<String> = emptyList(),
    ) {
        this.filePath = filePath
        this.queuedPrecedingPaths = precedingPaths
        this.queuedFollowingPaths = followingPaths
    }

    /**
     * Clear any pending initial file/queue that has not yet been sent on surface creation.
     */
    fun clearPendingPlayFile() {
        filePath = null
        queuedPrecedingPaths = emptyList()
        queuedFollowingPaths = emptyList()
    }

    @Volatile
    private var voInUse: String? = null
    @Volatile
    private var detachedVoInUse: String? = null
    @Volatile
    private var detachedFileLocalVoActive = false

    /**
     * Sets the VO to use.
     * It is automatically disabled/enabled when the surface dis-/appears.
     */
    fun setVo(vo: String?) {
        voInUse = vo
        detachedVoInUse = null
        detachedFileLocalVoActive = false
        if (vo != null)
            mpvSetOptionString("vo", vo)
    }

    protected fun syncVoInUse(vo: String?) {
        voInUse = vo?.takeIf { it.isValidVoForRestore() }
    }

    internal fun onStartFileSurfaceVoReset() {
        detachedVoInUse = null
        if (detachedFileLocalVoActive) {
            detachedFileLocalVoActive = false
            voInUse?.let { vo ->
                mpvSetOptionString("vo", vo)
                mpvSetPropertyString("vo", vo)
            }
        }
    }

    // Surface callbacks

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (width == lastSurfaceWidth && height == lastSurfaceHeight)
            return
        lastSurfaceWidth = width
        lastSurfaceHeight = height
        mpvSetPropertyString("android-surface-size", "${width}x$height")
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        Log.w(TAG, "attaching surface")
        mpvAttachSurface(holder.surface)
        // This forces mpv to render subs/osd/whatever into our surface even if it would ordinarily not
        mpvSetOptionString("force-window", "yes")

        val pendingFilePath = filePath
        if (pendingFilePath != null) {
            mpvCommand(arrayOf("loadfile", pendingFilePath))
            filePath = null
            val preceding = queuedPrecedingPaths
            val following = queuedFollowingPaths
            queuedPrecedingPaths = emptyList()
            queuedFollowingPaths = emptyList()
            queuePlaylistNeighbors(preceding, following)
        } else {
            // We disable video output when the context disappears, enable it back
            val detachedVo = detachedVoInUse
            val configuredVo = voInUse
            if (detachedVo != null && configuredVo != null && detachedVo != configuredVo) {
                detachedFileLocalVoActive = true
            }
            val restoreVo = detachedVo ?: configuredVo
            detachedVoInUse = null
            restoreVo?.let { mpvSetPropertyString("vo", it) }
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        Log.w(TAG, "detaching surface")
        lastSurfaceWidth = -1
        lastSurfaceHeight = -1
        currentVoForSurfaceRestore()?.let { detachedVoInUse = it }
        mpvSetPropertyString("vo", "null")
        mpvSetPropertyString("force-window", "no")
        // detachSurface() assumes libmpv is done using the surface; setting
        // vo=null may not wait for VO deinit on every backend.
        mpvDetachSurface()
    }

    companion object {
        private const val TAG = "mpv"
    }
}

private fun currentVoForSurfaceRestore(): String? {
    return mpvGetPropertyString("current-vo")
        ?.takeIf { it.isValidVoForRestore() }
        ?: mpvGetPropertyString("options/vo")
            ?.takeIf { it.isValidVoForRestore() }
}

private fun String.isValidVoForRestore(): Boolean {
    val value = trim()
    return value.isNotEmpty() && value != "null"
}

private object BundledFfmpegVersionLogger {
    private val scheduled = AtomicBoolean(false)

    fun log(context: Context) {
        val nativeLibDir = context.applicationInfo.nativeLibraryDir ?: return
        if (!scheduled.compareAndSet(false, true))
            return
        // This diagnostic scans the binary; keep it off the playback startup path.
        thread(name = "ffmpeg-version") {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            logVersion(File(nativeLibDir, "libavcodec.so"))
        }
    }

    private fun logVersion(libavcodec: File) {
        try {
            if (!libavcodec.isFile) {
                Log.w(TAG, "Bundled FFmpeg check skipped: libavcodec.so not found in ${libavcodec.parent}")
                return
            }
            val result = NativeLibraryVersion.find(libavcodec, "FFmpeg version ")
            if (result != null) {
                Log.i(TAG, "Bundled $result")
            } else {
                Log.w(TAG, "Bundled FFmpeg version string not found in libavcodec.so")
            }
        } catch (e: IOException) {
            Log.w(TAG, "Bundled FFmpeg check failed", e)
        } catch (e: SecurityException) {
            Log.w(TAG, "Bundled FFmpeg check failed", e)
        }
    }

    private const val TAG = "mpv"
}
