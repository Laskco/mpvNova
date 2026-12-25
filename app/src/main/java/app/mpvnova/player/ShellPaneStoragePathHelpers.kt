package app.mpvnova.player

import android.content.Intent
import android.content.IntentFilter
import android.os.Environment
import java.io.File

private const val INITIAL_DIR_MATCH_BONUS = 1000

internal fun resolveStorageFolderTitle(
    currentDir: File?,
    place: StoragePlace?,
    fallbackLocation: String,
): String {
    if (currentDir == null) return place?.label ?: fallbackLocation
    val currentPath = currentDir.absolutePath.trimEnd('/')
    val initialPath = place?.initialDir?.absolutePath?.trimEnd('/')
    if (place != null && initialPath == currentPath) return place.label
    val rootPath = place?.rootDir?.absolutePath?.trimEnd('/')
    if (place != null && rootPath == currentPath) return place.label
    return currentDir.name.ifBlank { place?.label ?: currentPath }
}

internal fun computeDirectoryDepth(rootDir: File?, currentDir: File?): Int {
    if (rootDir == null || currentDir == null) return 0
    val rootPath = rootDir.absolutePath.trimEnd('/')
    val currentPath = currentDir.absolutePath.trimEnd('/')
    if (currentPath == rootPath || !currentPath.startsWith("$rootPath/")) return 0
    return currentPath.removePrefix("$rootPath/").split('/').count { it.isNotEmpty() }
}

internal fun StorageSortMode.toPickerSortMode(): MPVFilePickerFragment.SortMode = when (this) {
    StorageSortMode.NAME_ASC -> MPVFilePickerFragment.SortMode.NAME_ASC
    StorageSortMode.DATE_DESC -> MPVFilePickerFragment.SortMode.DATE_DESC
    StorageSortMode.SIZE_DESC -> MPVFilePickerFragment.SortMode.SIZE_DESC
}

internal fun resolveCustomDefaultStorageDir(rawPath: String?): File? {
    val trimmed = rawPath?.trim().orEmpty()
    if (trimmed.isEmpty() || trimmed == "/sdcard" || trimmed == "/sdcard/") return null
    val candidate = File(trimmed)
    val canonical = runCatching { candidate.canonicalFile }.getOrDefault(candidate)
    val primary = Environment.getExternalStorageDirectory()
    val canonicalPrimary = runCatching { primary.canonicalFile }.getOrDefault(primary)
    if (canonical == canonicalPrimary) return null
    return canonical.takeIf { it.isDirectory && it.canRead() }
}

internal fun findBestMatchingPlace(places: List<StoragePlace>, dir: File): StoragePlace? {
    val targetPath = dir.absolutePath.trimEnd('/')
    return places
        .filter { place ->
            val rootPath = place.canonicalRootPath
            targetPath == rootPath || targetPath.startsWith("$rootPath/")
        }
        .maxByOrNull { place ->
            val initialPath = place.canonicalInitialPath
            val rootPath = place.canonicalRootPath
            val exactInitialBonus = if (targetPath == initialPath || targetPath.startsWith("$initialPath/")) {
                initialPath.length + INITIAL_DIR_MATCH_BONUS
            } else {
                0
            }
            maxOf(rootPath.length, exactInitialBonus)
        }
}

internal fun buildStorageVolumeIntentFilter(): IntentFilter = IntentFilter().apply {
    addAction(Intent.ACTION_MEDIA_MOUNTED)
    addAction(Intent.ACTION_MEDIA_UNMOUNTED)
    addAction(Intent.ACTION_MEDIA_REMOVED)
    addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
    addAction(Intent.ACTION_MEDIA_EJECT)
    addDataScheme("file")
}
