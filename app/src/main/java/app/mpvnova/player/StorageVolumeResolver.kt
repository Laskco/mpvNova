package app.mpvnova.player

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.util.Log
import androidx.annotation.RequiresApi
import java.io.File

private const val STORAGE_VOLUME_TAG = "mpv"
private val IGNORED_MOUNT_PREFIXES = listOf("/proc", "/sys", "/dev", "/apex")

@RequiresApi(Build.VERSION_CODES.N)
internal object StorageVolumeResolver {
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
            Log.w(STORAGE_VOLUME_TAG, "Failed to inspect external media directories", error)
        }
        runCatching {
            File("/proc/mounts").forEachLine { line -> addProcMountCandidate(candidates, line) }
        }.onFailure { error ->
            Log.w(STORAGE_VOLUME_TAG, "Failed to inspect /proc/mounts", error)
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
        // Skip rootfs mount ("/") so it never shadows the primary volume or leaks into chooser lists.
        if (path == "/") return
        if (!IGNORED_MOUNT_PREFIXES.any { path.startsWith(it) }) {
            candidates.add(path)
        }
    }
}

@RequiresApi(Build.VERSION_CODES.N)
internal fun storageVolumeDisplayName(volume: StorageVolume, context: Context, root: File): String {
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
