package app.mpvnova.player

import android.app.Activity
import android.content.Context
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Parcelable
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.provider.Settings
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.text.InputType
import android.util.Log
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AlertDialog
import androidx.core.os.BundleCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.addTextChangedListener
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import app.mpvnova.player.databinding.DialogUrlInputBinding
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

private const val TAG = "mpv"
private const val SECONDS_PER_MINUTE = 60
private const val SECONDS_PER_HOUR = 3_600
private const val MAX_SINGLE_DIGIT = 9
private const val SYSTEM_BRIGHTNESS_MAX = 255f
private const val MILLIS_PER_SECOND = 1_000L
private const val MILLIS_PER_SECOND_FLOAT = 1_000f
private const val MILLIS_PER_SECOND_DOUBLE = 1_000.0
private const val DEFAULT_PSC_SUB_MARGIN_Y = 34
private const val DEFAULT_PSC_SUB_FONT_SIZE = 55.0
private const val DEFAULT_PSC_SUB_BORDER_SIZE = 3.0
private val IGNORED_MOUNT_PREFIXES = listOf("/proc", "/sys", "/dev", "/apex")

private object AssetCopier {
    fun copyFile(
        assetManager: AssetManager,
        filename: String,
        outFile: File,
        force: Boolean = false,
    ): Boolean {
        return try {
            assetManager.open(filename, AssetManager.ACCESS_STREAMING).use { input ->
                copyIfNeeded(input, outFile, filename, force)
            }
        } catch (e: IOException) {
            Log.e(TAG, "Failed to copy asset file: $filename", e)
            false
        }
    }

    private fun copyIfNeeded(
        input: InputStream,
        outFile: File,
        filename: String,
        force: Boolean,
    ): Boolean {
        // Note that .available() will return the full file size for asset streams, and it even works
        // for compressed assets. Though none of this is documented...
        val avail = input.available().toLong()
        if (!force && outFile.isFile && outFile.length() == avail) {
            Log.v(TAG, "Skipping copy of asset file (exists same size): $filename")
            return true
        }
        return copyStream(input, outFile, avail, filename)
    }

    private fun copyStream(input: InputStream, outFile: File, avail: Long, filename: String): Boolean {
        outFile.parentFile?.mkdirs()
        val temporaryFile = File(outFile.parentFile, ".${outFile.name}.tmp")
        try {
            temporaryFile.outputStream().use { output -> input.copyTo(output) }
            if (!temporaryFile.renameTo(outFile)) {
                if (outFile.exists() && !outFile.delete())
                    throw IOException("Could not replace ${outFile.path}")
                if (!temporaryFile.renameTo(outFile))
                    throw IOException("Could not move asset into ${outFile.path}")
            }
        } finally {
            temporaryFile.delete()
        }
        Log.w(TAG, "Copied asset file ($avail bytes): $filename")
        return true
    }
}

/** Write the 'fonts.conf' for fontconfig. */
private fun writeFontsConf(context: Context, configFile: File): Boolean {
    val parts = mutableListOf(
        "<fontconfig>",
        // Android system fonts reside here
        "<dir>/system/fonts/</dir>",
        "<dir>/product/fonts/</dir>",
        // Bundled + user-imported subtitle fonts (see copyAssets / importSubtitleFont)
        "<dir>${context.filesDir.path}/fonts</dir>",
        // Point fontconfig to the right cache path so that caching works
        "<cachedir>${context.cacheDir.path}</cachedir>",
        // Conveniently there is *no* Java API to query the system default fonts, but we can
        // manually specify the font families we know Android uses and provides by default.
        // (compare to 60-latin.conf shipped with fontconfig)
        "<alias><family>serif</family>",
        "<prefer><family>Noto Serif</family></prefer>",
        "</alias>",
        "<alias><family>sans-serif</family>",
        "<prefer>",
        "<family>Roboto</family>",
        "<family>Noto Sans</family>", // other languages
        "</prefer>",
        "</alias>",
        "<alias><family>monospace</family>",
        "<prefer><family>Droid Sans Mono</family></prefer>",
        "</alias>",
        "</fontconfig>"
    )
    try {
        configFile.writeText(parts.joinToString("\n"))
        return true
    } catch (e: IOException) {
        Log.w(TAG, "Failed to write fonts.conf", e)
        return false
    }
}

private fun twoDigits(value: Int): String {
    return if (value in 0..MAX_SINGLE_DIGIT) "0$value" else value.toString()
}

@RequiresApi(Build.VERSION_CODES.N)
private object StorageVolumeResolver {
    @Suppress("DEPRECATION")
    fun collectCandidates(context: Context): Set<String> {
        val candidates = linkedSetOf<String>()
        candidates.add(Environment.getExternalStorageDirectory().absolutePath)
        runCatching {
            context.externalMediaDirs.forEach {
                if (it != null)
                    candidates.add(it.absolutePath)
            }
        }.onFailure { error ->
            Log.w(TAG, "Failed to inspect external media directories", error)
        }
        runCatching {
            File("/proc/mounts").forEachLine { line -> addProcMountCandidate(candidates, line) }
        }.onFailure { error ->
            Log.w(TAG, "Failed to inspect /proc/mounts", error)
        }
        return candidates
    }

    fun findRoot(storageManager: StorageManager, path: String): Pair<File, StorageVolume>? {
        var root = File(path)
        val vol = getStorageVolumeSafely(storageManager, root)
        if (vol == null || !vol.isReadableMounted())
            return null

        while (true) {
            val parent = root.parentFile
            if (parent == null || getStorageVolumeSafely(storageManager, parent) != vol)
                break
            root = parent
        }
        return root to vol
    }

    private fun getStorageVolumeSafely(storageManager: StorageManager, file: File): StorageVolume? {
        return try {
            storageManager.getStorageVolume(file)
        } catch (ignored: SecurityException) {
            null
        } catch (ignored: IllegalArgumentException) {
            null
        }
    }

    private fun StorageVolume.isReadableMounted(): Boolean {
        return state == Environment.MEDIA_MOUNTED || state == Environment.MEDIA_MOUNTED_READ_ONLY
    }

    private fun addProcMountCandidate(candidates: MutableSet<String>, line: String) {
        val delimiter = line.indexOf(' ')
        if (delimiter < 0) return
        val start = delimiter + 1
        val end = line.indexOf(' ', start).takeIf { it >= 0 } ?: line.length
        val path = line.substring(start, end)
        // The rootfs mount ("/") shows up in /proc/mounts and, when
        // MANAGE_EXTERNAL_STORAGE is granted, StorageManager.getStorageVolume(/)
        // happily returns the primary volume — so "/" leaks into the list of
        // storage volumes. That breaks the picker two ways:
        //   1. File.startsWith("/") matches every absolute path, so "/"
        //      always wins as the "preferred volume" and the picker lands
        //      at filesystem root showing just ".." (see screenshot bug).
        //   2. Even after fixing the prefix match, "/" would still appear
        //      as a confusing entry in the multi-volume chooser popup.
        // Skip it outright.
        if (path == "/") return
        if (!IGNORED_MOUNT_PREFIXES.any { path.startsWith(it) }) {
            candidates.add(path)
        }
    }
}

fun visibleChildren(view: View): Int {
    if (view is ViewGroup && view.visibility == View.VISIBLE) {
        return (0 until view.childCount).sumOf { visibleChildren(view.getChildAt(it)) }
    }
    return if (view.visibility == View.VISIBLE) 1 else 0
}

inline fun <reified T: Parcelable> getParcelableArray(bundle: Bundle, key: String): Array<T> {
    val array = BundleCompat.getParcelableArray(bundle, key, T::class.java)
    return if (array == null)
        emptyArray()
    else // the result is not T[] nor castable because BundleCompat is stupid
        array.mapNotNull { it as? T }.toTypedArray()
}

/**
 * Sets the inset listener for the given view so that system bars are simply avoided by padding.
 * Note that this will modify the view's padding and probably leave ugly empty space at the top
 * (if using an action bar).
 */
fun handleInsetsAsPadding(view: View) {
    data class Padding(val left: Int, val top: Int, val right: Int, val bottom: Int)
    var originalPadding: Padding? = null
    ViewCompat.setOnApplyWindowInsetsListener(view) { _, insets ->
        val i = insets.getInsets(WindowInsetsCompat.Type.systemBars())
        // yes, really
        val orig = originalPadding ?: Padding(
            view.paddingLeft,
            view.paddingTop,
            view.paddingRight,
            view.paddingBottom
        ).also { originalPadding = it }
        view.setPadding(
            orig.left + i.left,
            orig.top + i.top,
            orig.right + i.right,
            orig.bottom + i.bottom
        )
        insets
    }
}

@RequiresApi(Build.VERSION_CODES.N)
private fun storageVolumeDisplayName(volume: StorageVolume, context: Context, root: File): String {
    val label = runCatching {
        volume.getDescription(context).trim()
    }.getOrDefault("").ifEmpty { root.path }
    val mountId = root.name
    return if (volume.isPrimary || mountId.isEmpty() || label.contains(mountId, ignoreCase = true)) {
        label
    } else {
        "$label ($mountId)"
    }
}

@Suppress("TooManyFunctions")
internal object Utils {
    @Volatile
    private var bundledAssetsReady = false

    fun copyAssets(context: Context) {
        if (bundledAssetsReady) return
        synchronized(this) {
            if (!bundledAssetsReady) {
                bundledAssetsReady = syncBundledAssets(context)
            }
        }
    }

    private fun syncBundledAssets(context: Context): Boolean {
        val configDir = context.filesDir.path
        val marker = File(configDir, ".bundled-assets-version")
        val sourceModified = File(context.applicationInfo.sourceDir).lastModified()
        val assetVersion = "${BuildConfig.VERSION_CODE}:$sourceModified"
        val refreshBundledAssets = runCatching { marker.readText() }.getOrNull() != assetVersion
        val scriptsDir = File("$configDir/scripts")
        val fontsConf = File("$configDir/fonts.conf")
        if (!refreshBundledAssets && hasCachedBundledAssets(configDir, scriptsDir, fontsConf)) {
            return true
        }
        return copyAllBundledAssets(
            context = context,
            configDir = configDir,
            scriptsDir = scriptsDir,
            fontsConf = fontsConf,
            marker = marker,
            assetVersion = assetVersion,
            refreshBundledAssets = refreshBundledAssets,
        )
    }

    private fun hasCachedBundledAssets(configDir: String, scriptsDir: File, fontsConf: File): Boolean {
        val fontsDir = File("$configDir/fonts")
        val coreReady = File("$configDir/cacert.pem").isFile &&
            File(scriptsDir, "shield_mpeg2_fallback.lua").isFile &&
            fontsConf.isFile
        return coreReady && fontsDir.isDirectory && fontsDir.list()?.isNotEmpty() == true
    }

    private fun copyAllBundledAssets(
        context: Context,
        configDir: String,
        scriptsDir: File,
        fontsConf: File,
        marker: File,
        assetVersion: String,
        refreshBundledAssets: Boolean,
    ): Boolean {
        val assetManager = context.assets
        var copiedSuccessfully = AssetCopier.copyFile(
            assetManager,
            "cacert.pem",
            File("$configDir/cacert.pem"),
            force = refreshBundledAssets,
        )
        File("$configDir/subfont.ttf").delete()
        File("$configDir/scripts/auto_subs.lua").delete()
        scriptsDir.mkdirs()
        copiedSuccessfully = AssetCopier.copyFile(
            assetManager,
            "scripts/shield_mpeg2_fallback.lua",
            File(scriptsDir, "shield_mpeg2_fallback.lua"),
            force = refreshBundledAssets,
        ) && copiedSuccessfully
        copiedSuccessfully = copyBundledFonts(
            assetManager,
            configDir,
            force = refreshBundledAssets,
        ) && copiedSuccessfully
        if (refreshBundledAssets || !fontsConf.isFile) {
            copiedSuccessfully = writeFontsConf(context, fontsConf) && copiedSuccessfully
        }
        if (copiedSuccessfully && refreshBundledAssets) {
            runCatching { marker.writeText(assetVersion) }
                .onFailure { Log.w(TAG, "Failed to record bundled asset version", it) }
        }
        return copiedSuccessfully
    }

    private fun copyBundledFonts(
        assetManager: android.content.res.AssetManager,
        configDir: String,
        force: Boolean,
    ): Boolean {
        val fontsDir = File("$configDir/fonts").apply { mkdirs() }
        val names = runCatching { assetManager.list("fonts") }
            .onFailure { error -> Log.e(TAG, "Failed to list bundled fonts", error) }
            .getOrNull()
        var copiedSuccessfully = true
        if (names == null) {
            copiedSuccessfully = false
        } else {
            for (name in names) {
                val dest = File(fontsDir, name)
                copiedSuccessfully = AssetCopier.copyFile(
                    assetManager,
                    "fonts/$name",
                    dest,
                    force = force,
                ) && copiedSuccessfully
            }
        }
        return copiedSuccessfully
    }

    fun findRealPath(fd: Int): String? {
        var realPath: String? = null
        try {
            val path = File("/proc/self/fd/${fd}").canonicalPath
            if (!path.startsWith("/proc") && File(path).canRead()) {
                File(path).inputStream().use { it.read() }
                realPath = path
            }
        } catch (ignored: IOException) {
            realPath = null
        } catch (ignored: SecurityException) {
            realPath = null
        }
        return realPath
    }

    fun convertDp(context: Context, dp: Float): Int {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp,
                context.resources.displayMetrics).toInt()
    }

    fun prettyTime(d: Int, sign: Boolean = false): String {
        val duration = abs(d)
        val hours = duration / SECONDS_PER_HOUR
        val minutes = duration % SECONDS_PER_HOUR / SECONDS_PER_MINUTE
        val seconds = duration % SECONDS_PER_MINUTE
        val formatted = if (hours == 0)
            "${twoDigits(minutes)}:${twoDigits(seconds)}"
        else
            "$hours:${twoDigits(minutes)}:${twoDigits(seconds)}"

        return if (sign)
            (if (d >= 0) "+" else "-") + formatted
        else
            formatted
    }

    fun getScreenBrightness(activity: Activity): Float? {
        val lp = activity.window.attributes
        if (lp.screenBrightness >= 0f)
            return lp.screenBrightness

        // read system pref: https://stackoverflow.com/questions/4544967/#answer-8114307
        // (doesn't work with auto-brightness mode)
        val resolver = activity.contentResolver
        return try {
            Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS) / SYSTEM_BRIGHTNESS_MAX
        } catch (e: Settings.SettingNotFoundException) {
            Log.d(TAG, "System brightness setting is not available", e)
            null
        }
    }

    data class StoragePath(val path: File, val description: String)

    @RequiresApi(Build.VERSION_CODES.N)
    fun getStorageVolumes(context: Context): List<StoragePath> {
        val list = mutableListOf<StoragePath>()
        val storageManager = context.getSystemService(Context.STORAGE_SERVICE) as StorageManager

        for (path in StorageVolumeResolver.collectCandidates(context)) {
            val (root, volume) = StorageVolumeResolver.findRoot(storageManager, path) ?: continue
            if (!list.any { it.path == root }) {
                list.add(StoragePath(root, storageVolumeDisplayName(volume, context, root)))
            }
        }
        return list
    }

    fun viewGroupReorder(group: ViewGroup, idOrder: IntArray) {
        val m = mutableMapOf<Int, View>()
        for (i in 0 until group.childCount) {
            val c = group.getChildAt(i)
            m[c.id] = c
        }

        val requestedIds = idOrder.toHashSet()
        val alreadyOrdered = group.childCount == m.size &&
                idOrder.size <= group.childCount &&
                idOrder.indices.all { i ->
                    val c = group.getChildAt(i)
                    c.id == idOrder[i] && c.visibility == View.VISIBLE
                } &&
                (idOrder.size until group.childCount).all { i ->
                    val c = group.getChildAt(i)
                    c.id !in requestedIds && c.visibility == View.GONE
                }
        if (alreadyOrdered)
            return

        group.removeAllViews()
        // Re-add children in specified order and unhide
        for (id in idOrder) {
            val c = m.remove(id) ?: error("$group did not have child with id=$id")
            c.visibility = View.VISIBLE
            group.addView(c)
        }
        // Keep unspecified children but hide them
        for (c in m.values) {
            c.visibility = View.GONE
            group.addView(c)
        }
    }

    fun fileBasename(str: String): String {
        val isURL = str.indexOf("://") != -1
        val last = str.replaceBeforeLast('/', "").trimStart('/')
        return if (isURL)
            Uri.decode(last.replaceAfter('?', "").trimEnd('?'))
        else
            last
    }

    @JvmStatic
    fun isLikelyMediaPath(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return MEDIA_EXTENSIONS.contains(ext)
    }

    class AudioMetadata {
        @Volatile
        var mediaTitle: String? = null
            private set
        @Volatile
        var mediaArtist: String? = null
            private set
        @Volatile
        var mediaAlbum: String? = null
            private set

        fun readAll() {
            mediaTitle = mpvGetPropertyString("media-title")
            update("metadata") // read artist & album
        }

        /** callback for properties of type <code>MPV_FORMAT_NONE</code> */
        fun update(property: String): Boolean {
            if (property == "metadata") {
                // If we observe individual keys libmpv won't notify us once they become
                // unavailable, so we observe "metadata" and read both keys on trigger.
                val nextArtist = mpvGetPropertyString("metadata/by-key/Artist")
                val nextAlbum = mpvGetPropertyString("metadata/by-key/Album")
                if (nextArtist == mediaArtist && nextAlbum == mediaAlbum) return false
                mediaArtist = nextArtist
                mediaAlbum = nextAlbum
                return true
            }
            return false
        }

        /** callback for properties of type <code>MPV_FORMAT_STRING</code> */
        fun update(property: String, value: String): Boolean {
            if (property != "media-title" || mediaTitle == value) return false
            mediaTitle = value
            return true
        }

        fun formatTitle(): String? = if (!mediaTitle.isNullOrEmpty()) mediaTitle else null

        fun formatArtistAlbum(): String? {
            val artistEmpty = mediaArtist.isNullOrEmpty()
            val albumEmpty = mediaAlbum.isNullOrEmpty()
            return when {
                !artistEmpty && !albumEmpty -> "$mediaArtist / $mediaAlbum"
                !artistEmpty -> mediaArtist
                !albumEmpty -> mediaAlbum
                else -> null
            }
        }
    }


    /**
     * Helper class that keeps much more state than <code>AudioMetadata</code>, in order to facilitate
     * updating a media session.
     * @see MediaSession
     */
    class PlaybackStateCache {
        val meta = AudioMetadata()
        @Volatile
        var cachePause = false
            private set
        @Volatile
        var pause = false
            private set
        /** playback position in ms */
        @Volatile
        var position = -1L
            private set
        /** duration in ms */
        @Volatile
        var duration = 0L
            private set
        /** Estimated end of demuxer-buffered data in milliseconds, not cache-fill percent. */
        @Volatile
        var bufferedPosition = 0L
            private set
        @Volatile
        var playlistPos = 0
            private set
        @Volatile
        var playlistCount = 0
            private set
        @Volatile
        var speed = 1f
            private set
        @Volatile
        var sid = -1
            private set
        @Volatile
        var secondarySid = -1
            private set
        @Volatile
        var aid = -1
            private set
        @Volatile
        var vid = -1
            private set
        @Volatile
        var hwdecCurrent = ""
            private set
        @Volatile
        var currentVo = ""
            private set
        @Volatile
        var videoIsImage: String? = null
            private set
        @Volatile
        var subDelay = 0.0
            private set
        @Volatile
        var secondarySubDelay = 0.0
            private set
        @Volatile
        var audioDelay = 0.0
            private set
        @Volatile
        var subMarginY = DEFAULT_PSC_SUB_MARGIN_Y
            private set
        @Volatile
        var subFontSize = DEFAULT_PSC_SUB_FONT_SIZE
            private set
        @Volatile
        var subBorderSize = DEFAULT_PSC_SUB_BORDER_SIZE
            private set
        @Volatile
        var keepOpen = "no"
            private set
        @Volatile
        var eofReached = false
            private set

        /** playback position in seconds */
        val positionSec get() = (position / MILLIS_PER_SECOND).toInt()
        /** duration in seconds */
        val durationSec get() = (duration / MILLIS_PER_SECOND_FLOAT).roundToInt()

        fun setSidOptimistic(id: Int) {
            sid = id
        }

        fun setSecondarySidOptimistic(id: Int) {
            secondarySid = id
        }

        fun setAidOptimistic(id: Int) {
            aid = id
        }

        fun setAudioDelayOptimistic(seconds: Double) {
            if (seconds.isFinite()) audioDelay = seconds
        }

        fun setSubDelayOptimistic(seconds: Double) {
            if (seconds.isFinite()) subDelay = seconds
        }

        fun setSecondarySubDelayOptimistic(seconds: Double) {
            if (seconds.isFinite()) secondarySubDelay = seconds
        }

        /** callback for properties of type <code>MPV_FORMAT_NONE</code> */
        @Synchronized
        fun update(property: String): Boolean {
            when (property) {
                "demuxer-cache-time" -> bufferedPosition = 0L
                "sid" -> sid = -1
                "secondary-sid" -> secondarySid = -1
                "aid" -> aid = -1
                "vid" -> vid = -1
                "hwdec-current" -> hwdecCurrent = ""
                "current-vo" -> currentVo = ""
                "current-tracks/video/image" -> videoIsImage = null
                "eof-reached" -> eofReached = false
            }
            return meta.update(property)
        }

        /** callback for properties of type <code>MPV_FORMAT_STRING</code> */
        @Synchronized
        fun update(property: String, value: String): Boolean {
            if (meta.update(property, value)) return true
            if (property == "speed") {
                val next = value.toFloatOrNull()
                val changed = next != null && next != speed
                if (changed) speed = next
                return changed
            }
            updateCachedStringProperty(property, value)
            return false
        }

        private fun updateCachedStringProperty(property: String, value: String) {
            when (property) {
                "sid" -> sid = value.toIntOrNull() ?: -1
                "secondary-sid" -> secondarySid = value.toIntOrNull() ?: -1
                "aid" -> aid = value.toIntOrNull() ?: -1
                "vid" -> vid = value.toIntOrNull() ?: -1
                "hwdec-current" -> hwdecCurrent = value
                "current-vo" -> currentVo = value
                "current-tracks/video/image" -> videoIsImage = value
                "keep-open" -> keepOpen = value
            }
        }

        /** callback for properties of type <code>MPV_FORMAT_FLAG</code> */
        @Synchronized
        fun update(property: String, value: Boolean): Boolean {
            return when (property) {
                "pause" -> {
                    if (pause == value) return false
                    pause = value
                    true
                }
                "paused-for-cache" -> {
                    if (cachePause == value) return false
                    cachePause = value
                    true
                }
                "eof-reached" -> {
                    eofReached = value
                    false
                }
                else -> false
            }
        }

        /** callback for properties of type <code>MPV_FORMAT_INT64</code> */
        @Synchronized
        fun update(property: String, value: Long): Boolean {
            return when (property) {
                "time-pos" -> {
                    val next = value * MILLIS_PER_SECOND
                    if (position == next) {
                        false
                    } else {
                        position = next
                        true
                    }
                }
                "playlist-pos" -> {
                    val next = value.toInt()
                    if (playlistPos == next) {
                        false
                    } else {
                        playlistPos = next
                        true
                    }
                }
                "playlist-count" -> {
                    val next = value.toInt()
                    if (playlistCount == next) {
                        false
                    } else {
                        playlistCount = next
                        true
                    }
                }
                "sub-margin-y" -> {
                    subMarginY = value.toInt()
                    false
                }
                else -> false
            }
        }

        /** callback for properties of type <code>MPV_FORMAT_DOUBLE</code> */
        fun update(property: String, value: Double): Boolean {
            return when (property) {
                "time-pos/full" -> {
                    position = value.times(MILLIS_PER_SECOND_DOUBLE).coerceAtLeast(0.0).toLong()
                    false
                }
                "duration/full" -> synchronized(this) {
                    val next = ceil(value * MILLIS_PER_SECOND_DOUBLE).coerceAtLeast(0.0).toLong()
                    if (duration == next) {
                        false
                    } else {
                        duration = next
                        true
                    }
                }
                "demuxer-cache-time" -> {
                    bufferedPosition = if (value.isFinite())
                        (value * MILLIS_PER_SECOND_DOUBLE).coerceAtLeast(0.0).toLong() else 0L
                    false
                }
                "sub-delay" -> {
                    subDelay = if (value.isFinite()) value else 0.0
                    false
                }
                "secondary-sub-delay" -> {
                    secondarySubDelay = if (value.isFinite()) value else 0.0
                    false
                }
                "audio-delay" -> {
                    audioDelay = if (value.isFinite()) value else 0.0
                    false
                }
                "sub-font-size" -> {
                    if (value.isFinite()) subFontSize = value
                    false
                }
                "sub-border-size" -> {
                    if (value.isFinite()) subBorderSize = value
                    false
                }
                else -> false
            }
        }

        /** reset playback data when a file ends */
        @Synchronized
        fun eof() {
            position = -1L
            duration = 0L
            bufferedPosition = 0L
            eofReached = false
        }

        private val publishLock = Any()
        private val mediaMetadataBuilder = MediaMetadata.Builder()
        private val playbackStateBuilder = PlaybackState.Builder()
        private var publishedSession: MediaSession? = null
        private var publishedMetadata: MetadataSnapshot? = null
        private var publishedActive: Boolean? = null
        private var publishedState: PublishedPlaybackState? = null

        private data class MetadataSnapshot(
            val album: String?,
            val artist: String?,
            val title: String?,
            val duration: Long,
            val artwork: Bitmap?,
        )

        private data class PlaybackSnapshot(
            val metadata: MetadataSnapshot,
            val stateInt: Int,
            val actions: Long,
            val position: Long,
            val speed: Float,
        )

        private data class PublishedPlaybackState(
            val stateInt: Int,
            val actions: Long,
            val speed: Float,
            val position: Long,
        )

        @Synchronized
        private fun captureSnapshot(includeThumb: Boolean): PlaybackSnapshot {
            val stateInt = when {
                position < 0 || duration <= 0 -> PlaybackState.STATE_NONE
                cachePause -> PlaybackState.STATE_BUFFERING
                pause -> PlaybackState.STATE_PAUSED
                else -> PlaybackState.STATE_PLAYING
            }
            var actions = PlaybackState.ACTION_PLAY or
                PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_PAUSE
            if (duration > 0) actions = actions or PlaybackState.ACTION_SEEK_TO
            if (playlistCount > 1) {
                actions = actions or PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                    PlaybackState.ACTION_SKIP_TO_NEXT
            }
            val metadata = MetadataSnapshot(
                meta.mediaAlbum,
                meta.mediaArtist,
                meta.mediaTitle,
                duration.takeIf { it > 0 } ?: -1,
                BackgroundPlaybackService.thumbnail.takeIf { includeThumb },
            )
            return PlaybackSnapshot(metadata, stateInt, actions, position, speed)
        }

        private fun buildMediaMetadata(metadata: MetadataSnapshot): MediaMetadata {
            return with (mediaMetadataBuilder) {
                putText(MediaMetadata.METADATA_KEY_ALBUM, metadata.album)
                // Include null so disabling artwork clears the previous image.
                putBitmap(MediaMetadata.METADATA_KEY_ART, metadata.artwork)
                putText(MediaMetadata.METADATA_KEY_ARTIST, metadata.artist)
                putLong(MediaMetadata.METADATA_KEY_DURATION, metadata.duration)
                putText(MediaMetadata.METADATA_KEY_TITLE, metadata.title)
                build()
            }
        }

        private fun buildPlaybackState(snapshot: PlaybackSnapshot): PlaybackState {
            return with (playbackStateBuilder) {
                setState(snapshot.stateInt, snapshot.position, snapshot.speed)
                setActions(snapshot.actions)
                build()
            }
        }

        fun write(session: MediaSession, includeThumb: Boolean = true) {
            val snapshot = captureSnapshot(includeThumb)
            // Keep MediaSession Binder IPCs outside the state lock so mpv's event thread never stalls.
            synchronized(publishLock) {
                val sameSession = publishedSession === session
                if (!sameSession || publishedMetadata != snapshot.metadata) {
                    session.setMetadata(buildMediaMetadata(snapshot.metadata))
                    publishedSession = session
                    publishedMetadata = snapshot.metadata
                }
                val active = snapshot.stateInt != PlaybackState.STATE_NONE
                if (!sameSession || publishedActive != active) {
                    session.isActive = active
                    publishedActive = active
                }
                val prev = publishedState
                val stateChanged = !sameSession ||
                    prev == null ||
                    prev.stateInt != snapshot.stateInt ||
                    prev.actions != snapshot.actions ||
                    prev.speed != snapshot.speed ||
                    kotlin.math.abs(snapshot.position - prev.position) >= MILLIS_PER_SECOND
                if (stateChanged) {
                    session.setPlaybackState(buildPlaybackState(snapshot))
                    publishedState = PublishedPlaybackState(
                        snapshot.stateInt, snapshot.actions, snapshot.speed, snapshot.position,
                    )
                }
            }
        }
    }

    fun isValidOpenUrl(rawText: String): Boolean {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return false
        val uri = Uri.parse(trimmed)
        val scheme = uri.scheme?.lowercase() ?: return false
        if (!PROTOCOLS.contains(scheme)) return false
        if (scheme == "data") return !uri.schemeSpecificPart.isNullOrBlank()
        return uri.isHierarchical && !uri.isRelative &&
            !(uri.host.isNullOrEmpty() && uri.path.isNullOrEmpty())
    }

    class OpenUrlDialog(context: Context) {
        val builder = MaterialAlertDialogBuilder(context)
        private val binding = DialogUrlInputBinding.inflate(LayoutInflater.from(builder.context))
        private val editText = binding.editText
        private lateinit var dialog: AlertDialog

        init {
            editText.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            editText.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_GO
            editText.setSingleLine(true)
            editText.addTextChangedListener {
                val positiveButton = if (::dialog.isInitialized)
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                else
                    null
                val trimmed = it?.toString()?.trim().orEmpty()
                if (trimmed.isEmpty()) {
                    binding.inputLayout.error = null
                    positiveButton?.isEnabled = false
                } else if (validate(trimmed)) {
                    binding.inputLayout.error = null
                    positiveButton?.isEnabled = true
                } else {
                    binding.inputLayout.error = context.getString(R.string.uri_invalid_protocol)
                    positiveButton?.isEnabled = false
                }
            }
            editText.setOnEditorActionListener { _, actionId, event ->
                val isSubmit = actionId == android.view.inputmethod.EditorInfo.IME_ACTION_GO ||
                    actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE ||
                    (event?.keyCode == android.view.KeyEvent.KEYCODE_ENTER &&
                        event.action == android.view.KeyEvent.ACTION_DOWN)
                if (!isSubmit || !::dialog.isInitialized) return@setOnEditorActionListener false
                val positiveButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                if (positiveButton?.isEnabled == true) {
                    positiveButton.performClick()
                    true
                } else {
                    false
                }
            }

            builder.apply {
                setTitle(R.string.action_open_url)
                setView(binding.root)
            }
        }

        private fun validate(rawText: String): Boolean {
            val trimmed = rawText.trim()
            if (trimmed.isEmpty()) return false
            val uri = Uri.parse(trimmed)
            val scheme = uri.scheme?.lowercase() ?: return false
            if (!PROTOCOLS.contains(scheme)) return false
            if (scheme == "data") return !uri.schemeSpecificPart.isNullOrBlank()
            return uri.isHierarchical && !uri.isRelative &&
                !(uri.host.isNullOrEmpty() && uri.path.isNullOrEmpty())
        }

        fun create(): AlertDialog {
            dialog = builder.create()
            editText.post { // initial state
                dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = validate(text)
                editText.requestFocus()
            }
            return dialog
        }

        val text: String
            get() = editText.text?.toString()?.trim().orEmpty()
    }

    // Categorized extensions used to filter files in Storage / Open Folder / File Picker.
    val PLAYLIST_EXTENSIONS = setOf(
        "cue", "m3u", "m3u8", "pls", "strm", "vlc",
    )

    val AUDIO_EXTENSIONS = setOf(
        "3ga", "3ga2", "a52", "aac", "ac3", "ac4", "adt", "adts", "aif", "aifc", "aiff", "alac",
        "amr", "ape", "au", "awb", "dsf", "dts", "dts-hd", "dtshd", "eac3", "f4a", "flac",
        "lc3", "lpcm", "m1a", "m2a", "m4a", "mka", "mlp", "mp+", "mp1", "mp2", "mp3",
        "mpa", "mpc", "mpga", "mpp", "oga", "ogg", "opus", "pcm", "qoa", "ra", "ram", "rax",
        "shn", "snd", "spx", "tak", "thd", "thd+ac3", "true-hd", "truehd", "tta", "wav", "weba",
        "wma", "wv", "wvp",
    )

    val VIDEO_EXTENSIONS = setOf(
        "264", "265", "266", "3g2", "3ga", "3gp", "3gp2", "3gpp", "3gpp2", "amr", "asf",
        "asx", "av1", "avc", "avf", "avi", "bdm", "bdmv", "clpi", "cpi", "divx", "dv", "evo",
        "evob", "f4v", "flc", "fli", "flic", "flv", "gxf", "h264", "h265", "h266", "hdmov",
        "hdv", "hevc", "lrv", "m1u", "m1v", "m2t", "m2ts", "m2v", "m4u", "m4v", "mk3d", "mkv",
        "mj2", "mov", "mp2", "mp2v", "mp4", "mp4v", "mpe", "mpeg", "mpeg2", "mpeg4", "mpg",
        "mpg4", "mpl", "mpv", "mpv2", "mts", "mtv", "mxf", "mxu", "nsv", "nut", "ogg", "ogm",
        "ogv", "ogx", "qt", "qtvr", "rm", "rmj", "rmm", "rms", "rmvb", "rmx", "rv", "rvx",
        "sdp", "tod", "trp", "ts", "tsa", "tsv", "tts", "vc1", "vfw", "vob", "vro", "vvc",
        "webm", "wm", "wmv", "wmx", "x264", "x265", "xvid", "y4m", "yuv",
    )

    val PICTURE_EXTENSIONS = setOf(
        "apng", "avif", "bmp", "exr", "gif", "heic", "heif", "j2c", "j2k", "jfif", "jp2", "jpc",
        "jpe", "jpeg", "jpg", "jpg2", "png", "qoi", "tga", "tif", "tiff", "webp",
    )

    val MEDIA_EXTENSIONS = PLAYLIST_EXTENSIONS + AUDIO_EXTENSIONS + VIDEO_EXTENSIONS + PICTURE_EXTENSIONS

    // cf. AndroidManifest.xml and MPVActivity.resolveUri()
    val PROTOCOLS = setOf(
        "file", "content", "http", "https", "data", "ftp",
        "rtmp", "rtmps", "rtp", "rtsp", "mms", "mmst", "mmsh", "tcp", "udp", "lavf"
    )
}
