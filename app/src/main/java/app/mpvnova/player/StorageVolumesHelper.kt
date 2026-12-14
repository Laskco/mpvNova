package app.mpvnova.player

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.util.concurrent.Executors

internal data class StoragePlace(
    val id: String,
    val label: String,
    val rootDir: File,
    val initialDir: File,
    val isShortcut: Boolean = false,
)

internal object StorageVolumesHelper {
    private const val TAG = "mpv"
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "mpvNova-storage-volumes").apply { isDaemon = true }
    }

    @Volatile
    private var cachedPlaces: List<StoragePlace>? = null

    fun cachedPlacesOrNull(): List<StoragePlace>? = cachedPlaces

    fun prefetchAsync(context: Context) {
        val appContext = context.applicationContext
        ioExecutor.execute {
            cachedPlaces = loadStoragePlaces(appContext)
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
        if (volumes.isEmpty()) {
            if (primaryRaw.isDirectory && primaryRaw.canRead()) {
                places.add(StoragePlace("internal", internalLabel, primaryRaw, primaryRaw))
            }
        } else {
            volumes.forEachIndexed { index, volume ->
                val isPrimary = canonicalOrSelf(volume.path) == primaryCanonical
                val label = if (isPrimary) internalLabel else volume.description
                val id = if (isPrimary) "internal" else "vol_$index:${volume.path.absolutePath}"
                places.add(StoragePlace(id, label, volume.path, volume.path))
            }
        }
        cachedPlaces = places
        return places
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
            places.add(
                StoragePlace(
                    id = id,
                    label = label,
                    rootDir = target,
                    initialDir = target,
                    isShortcut = true,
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
            places.add(
                StoragePlace(
                    id = id,
                    label = label,
                    rootDir = target,
                    initialDir = target,
                    isShortcut = true,
                ),
            )
        }
    }

    private fun canonicalOrSelf(file: File): File =
        runCatching { file.canonicalFile }.getOrDefault(file)
}
