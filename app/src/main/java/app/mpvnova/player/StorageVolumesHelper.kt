package app.mpvnova.player

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.util.concurrent.Executors

internal data class StoragePlace(
    val id: String,
    val label: String,
    val rootDir: File,
    val initialDir: File,
    val isShortcut: Boolean = false,
    val canonicalRootPath: String = rootDir.absolutePath.trimEnd('/'),
    val canonicalInitialPath: String = initialDir.absolutePath.trimEnd('/'),
)

internal object StorageVolumesHelper {
    private const val TAG = "mpv"
    private const val PREFETCH_TTL_MS = 2_000L
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "mpvNova-storage-volumes").apply { isDaemon = true }
    }

    @Volatile
    private var cachedPlaces: List<StoragePlace>? = null
    private val prefetchLock = Any()
    private var prefetchInFlight = false
    private var lastPrefetchUptimeMs = 0L

    fun cachedPlacesOrNull(): List<StoragePlace>? = cachedPlaces

    fun prefetchAsync(context: Context) {
        val now = SystemClock.uptimeMillis()
        synchronized(prefetchLock) {
            if (prefetchInFlight) return
            if (cachedPlaces != null && now - lastPrefetchUptimeMs < PREFETCH_TTL_MS) return
            prefetchInFlight = true
        }
        val appContext = context.applicationContext
        ioExecutor.execute {
            try {
                cachedPlaces = loadStoragePlaces(appContext)
                synchronized(prefetchLock) {
                    lastPrefetchUptimeMs = SystemClock.uptimeMillis()
                }
            } finally {
                synchronized(prefetchLock) {
                    prefetchInFlight = false
                }
            }
        }
    }

    fun loadStoragePlacesAsync(
        context: Context,
        onResult: (List<StoragePlace>) -> Unit,
    ) {
        val appContext = context.applicationContext
        ioExecutor.execute {
            val loaded = loadStoragePlaces(appContext)
            cachedPlaces = loaded
            mainHandler.post { onResult(loaded) }
        }
    }

    fun loadStoragePlaces(context: Context): List<StoragePlace> {
        val volumes = loadAvailableVolumes(context)
        val primaryRaw = Environment.getExternalStorageDirectory()
        val primaryCanonical = canonicalOrSelf(primaryRaw)
        val primaryVolume = volumes.firstOrNull { canonicalOrSelf(it.path) == primaryCanonical }
            ?: volumes.firstOrNull()
        val primaryRoot = primaryVolume?.path ?: primaryRaw

        val places = mutableListOf<StoragePlace>()
        addShortcutIfReadable(
            places = places,
            id = "downloads",
            label = context.getString(R.string.shell_place_downloads),
            dir = resolvePublicShortcutDir(primaryRoot, Environment.DIRECTORY_DOWNLOADS),
        )
        addShortcutIfReadable(
            places = places,
            id = "movies",
            label = context.getString(R.string.shell_place_movies),
            dir = resolvePublicShortcutDir(primaryRoot, Environment.DIRECTORY_MOVIES),
        )
        addNonEmptyShortcutIfReadable(
            places = places,
            id = "videos",
            label = context.getString(R.string.shell_place_videos),
            dir = File(primaryRoot, "Videos"),
        )
        addNonEmptyShortcutIfReadable(
            places = places,
            id = "music",
            label = context.getString(R.string.shell_place_music),
            dir = resolvePublicShortcutDir(primaryRoot, Environment.DIRECTORY_MUSIC),
        )

        val internalLabel = context.getString(R.string.shell_place_internal)
        addVolumePlaces(places, volumes, primaryRaw, primaryCanonical, internalLabel)
        cachedPlaces = places
        return places
    }

    private fun addVolumePlaces(
        places: MutableList<StoragePlace>,
        volumes: List<Utils.StoragePath>,
        primaryRaw: File,
        primaryCanonical: File,
        internalLabel: String,
    ) {
        if (volumes.isEmpty()) {
            if (primaryRaw.isDirectory && primaryRaw.canRead()) {
                val canonicalPath = primaryCanonical.absolutePath.trimEnd('/')
                places.add(
                    StoragePlace(
                        id = "internal",
                        label = internalLabel,
                        rootDir = primaryRaw,
                        initialDir = primaryRaw,
                        canonicalRootPath = canonicalPath,
                        canonicalInitialPath = canonicalPath,
                    ),
                )
            }
            return
        }
        volumes.forEachIndexed { index, volume ->
            val canonicalVol = canonicalOrSelf(volume.path)
            val isPrimary = canonicalVol == primaryCanonical
            val label = if (isPrimary) internalLabel else volume.description
            val id = if (isPrimary) "internal" else "vol_$index:${volume.path.absolutePath}"
            val canonicalPath = canonicalVol.absolutePath.trimEnd('/')
            places.add(
                StoragePlace(
                    id = id,
                    label = label,
                    rootDir = volume.path,
                    initialDir = volume.path,
                    canonicalRootPath = canonicalPath,
                    canonicalInitialPath = canonicalPath,
                ),
            )
        }
    }

    fun loadAvailableVolumes(context: Context): List<Utils.StoragePath> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching { Utils.getStorageVolumes(context) }
                .onFailure { error -> Log.w(TAG, "Failed to enumerate storage volumes", error) }
                .getOrDefault(emptyList())
        } else {
            val primary = Environment.getExternalStorageDirectory()
            if (primary.canRead()) {
                listOf(Utils.StoragePath(primary, context.getString(R.string.shell_place_internal)))
            } else {
                emptyList()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun resolvePublicShortcutDir(primaryRoot: File, type: String): File {
        val publicDir = Environment.getExternalStoragePublicDirectory(type)
        if (publicDir.isDirectory && publicDir.canRead()) return publicDir
        return File(primaryRoot, type)
    }

    private fun addShortcutIfReadable(
        places: MutableList<StoragePlace>,
        id: String,
        label: String,
        dir: File,
    ) {
        val target = canonicalOrSelf(dir)
        if (target.isDirectory && target.canRead()) {
            val canonicalPath = target.absolutePath.trimEnd('/')
            places.add(
                StoragePlace(
                    id = id,
                    label = label,
                    rootDir = target,
                    initialDir = target,
                    isShortcut = true,
                    canonicalRootPath = canonicalPath,
                    canonicalInitialPath = canonicalPath,
                ),
            )
        }
    }

    private fun addNonEmptyShortcutIfReadable(
        places: MutableList<StoragePlace>,
        id: String,
        label: String,
        dir: File,
    ) {
        val target = canonicalOrSelf(dir)
        if (target.isDirectory && target.canRead() && !target.list().isNullOrEmpty()) {
            val canonicalPath = target.absolutePath.trimEnd('/')
            places.add(
                StoragePlace(
                    id = id,
                    label = label,
                    rootDir = target,
                    initialDir = target,
                    isShortcut = true,
                    canonicalRootPath = canonicalPath,
                    canonicalInitialPath = canonicalPath,
                ),
            )
        }
    }

    private fun canonicalOrSelf(file: File): File =
        runCatching { file.canonicalFile }.getOrDefault(file)
}
