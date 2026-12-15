package app.mpvnova.player.preferences

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import app.mpvnova.player.BuildConfig
import app.mpvnova.player.R
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal fun createRetainedExportArchive(
    directory: File,
    filenamePrefix: String,
    timestamp: String,
    writeArchive: (File) -> Unit,
): File {
    if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
        throw IOException("Could not create export cache directory")
    }
    synchronized(ARCHIVE_RETENTION_LOCK) {
        val cutoff = System.currentTimeMillis() - ARCHIVE_RETENTION_MS
        directory.listFiles()?.forEach { file ->
            val isExportArchive = file.name.startsWith(filenamePrefix) && file.extension == "zip"
            if (isExportArchive && file.isFile && file.lastModified() in 1L..cutoff) {
                file.delete()
            }
        }
    }
    val archive = File.createTempFile("$filenamePrefix$timestamp-", ".zip", directory)
    var completed = false
    try {
        writeArchive(archive)
        refreshExportArchiveRetention(archive)
        scheduleExportArchiveCleanup(archive, ARCHIVE_RETENTION_MS)
        completed = true
        return archive
    } finally {
        if (!completed) archive.delete()
    }
}

private fun refreshExportArchiveRetention(archive: File) {
    synchronized(ARCHIVE_RETENTION_LOCK) {
        if (!archive.setLastModified(System.currentTimeMillis())) {
            throw IOException("Export archive is unavailable")
        }
    }
}

private fun scheduleExportArchiveCleanup(archive: File, delayMs: Long) {
    ARCHIVE_EXPORT_IO_EXECUTOR.schedule({
        synchronized(ARCHIVE_RETENTION_LOCK) {
            val modified = archive.lastModified()
            if (modified == 0L) return@synchronized
            val remaining = ARCHIVE_RETENTION_MS - (System.currentTimeMillis() - modified)
            if (remaining <= 0L) archive.delete()
            else scheduleExportArchiveCleanup(archive, minOf(remaining, ARCHIVE_RETENTION_MS))
        }
    }, delayMs, TimeUnit.MILLISECONDS)
}

internal fun showSupportBundleExportFlow(activity: Activity, bundle: File) {
    ArchiveExportFlow(activity, bundle, SUPPORT_EXPORT_LABELS).show()
}

internal fun showFullBackupExportFlow(activity: Activity, backup: File) {
    ArchiveExportFlow(activity, backup, FULL_BACKUP_EXPORT_LABELS).show()
}

private class ArchiveExportFlow(
    private val activity: Activity,
    private val archive: File,
    private val labels: ArchiveExportLabels,
) {
    fun show() {
        ARCHIVE_EXPORT_IO_EXECUTOR.execute {
            val shareTargets = queryShareTargets()
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                showChooserWithTargets(shareTargets)
            }
        }
    }

    private fun showChooserWithTargets(shareTargets: List<ArchiveShareTarget>) {
        val options = mutableListOf(
            ArchiveExportOption(activity.getString(R.string.support_export_save_downloads)) {
                saveToDownloads()
            }
        )
        shareTargets
            .firstOrNull { it.packageName == LOCALSEND_PACKAGE }
            ?.let { target ->
                options += ArchiveExportOption(
                    activity.getString(R.string.support_export_share_localsend)
                ) { launchShareTarget(target) }
            }
        options += ArchiveExportOption(activity.getString(R.string.support_export_share_other)) {
            showShareTargetDialog(shareTargets)
        }
        activity.showSettingsChoiceDialog(
            activity.getString(labels.chooser),
            options.map { SettingsChoiceItem(title = it.label, onClick = it.action) },
        )
    }

    private fun saveToDownloads() {
        if (needsLegacyDownloadsPermission()) {
            pendingLegacyDownloadsFlow = PendingLegacyDownloadsExport(
                WeakReference(activity), archive, labels,
            )
            ActivityCompat.requestPermissions(
                activity,
                arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE),
                REQUEST_WRITE_DOWNLOADS,
            )
        } else {
            saveToDownloadsAfterPermission()
        }
    }

    fun saveToDownloadsAfterPermission() {
        if (activity.isFinishing || activity.isDestroyed) return
        val progress = activity.showSettingsProgressDialog(activity.getString(labels.saving))
        ARCHIVE_EXPORT_IO_EXECUTOR.execute {
            val result = runCatching {
                refreshExportArchiveRetention(archive)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    saveToDownloadsMediaStore()
                } else {
                    saveToLegacyDownloads()
                }
            }
            activity.runOnUiThread {
                progress.dismiss()
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                result.onSuccess { savedName ->
                    Toast.makeText(
                        activity,
                        activity.getString(R.string.support_export_saved, savedName),
                        Toast.LENGTH_LONG,
                    ).show()
                }.onFailure {
                    showSaveFailure()
                }
            }
        }
    }

    fun showSaveFailure() {
        Toast.makeText(activity, labels.saveFailed, Toast.LENGTH_LONG).show()
    }

    private fun needsLegacyDownloadsPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(
                activity,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) != PackageManager.PERMISSION_GRANTED

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun saveToDownloadsMediaStore(): String {
        val resolver = activity.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, archive.name)
            put(MediaStore.Downloads.MIME_TYPE, ARCHIVE_MIME_TYPE)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = checkNotNull(
            resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        ) { "Could not create Downloads entry" }
        runCatching {
            checkNotNull(resolver.openOutputStream(uri)) {
                "Could not open Downloads entry"
            }.use { output -> archive.inputStream().use { input -> input.copyTo(output) } }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            if (resolver.update(uri, values, null, null) != 1) {
                throw IOException("Could not publish Downloads entry")
            }
        }.onFailure { error ->
            runCatching { resolver.delete(uri, null, null) }.onFailure(error::addSuppressed)
        }.getOrThrow()
        return archive.name
    }

    @Suppress("DEPRECATION")
    private fun saveToLegacyDownloads(): String {
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (!downloads.isDirectory && !downloads.mkdirs() && !downloads.isDirectory) {
            throw IOException("Could not create Downloads directory")
        }
        val target = reserveLegacyDownloadFile(downloads, archive.name)
        runCatching {
            archive.inputStream().use { input -> target.outputStream().use { input.copyTo(it) } }
        }.onFailure { error ->
            runCatching {
                if (!target.delete() && target.exists()) throw IOException("Could not remove partial download")
            }.onFailure(error::addSuppressed)
        }.getOrThrow()
        return target.name
    }

    private fun showShareTargetDialog(allTargets: List<ArchiveShareTarget>) {
        val targets = allTargets.filter { it.packageName != LOCALSEND_PACKAGE }
        if (targets.isEmpty()) {
            Toast.makeText(activity, labels.noTarget, Toast.LENGTH_SHORT).show()
            return
        }
        activity.showSettingsChoiceDialog(
            activity.getString(labels.shareTargetTitle),
            targets.map { target ->
                SettingsChoiceItem(title = target.label) { launchShareTarget(target) }
            },
        )
    }

    private fun queryShareTargets(): List<ArchiveShareTarget> {
        val shareIntent = buildShareIntent().first
        val packageManager = activity.packageManager
        val targets = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.queryIntentActivities(
                shareIntent,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()),
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.queryIntentActivities(shareIntent, PackageManager.MATCH_DEFAULT_ONLY)
        }
        val seen = hashSetOf<ComponentName>()
        return targets
            .mapNotNull { it.toArchiveShareTarget(activity, seen) }
            .sortedBy { it.label.lowercase(Locale.US) }
    }

    private fun launchShareTarget(target: ArchiveShareTarget) {
        val (shareIntent, uri) = buildShareIntent()
        shareIntent.component = ComponentName(target.packageName, target.className)
        try {
            refreshExportArchiveRetention(archive)
            activity.grantUriPermission(target.packageName, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            activity.startActivity(shareIntent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, labels.shareFailed, Toast.LENGTH_SHORT).show()
        } catch (_: SecurityException) {
            Toast.makeText(activity, labels.shareFailed, Toast.LENGTH_SHORT).show()
        } catch (_: IOException) {
            Toast.makeText(activity, labels.shareFailed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun buildShareIntent(): Pair<Intent, Uri> {
        val uri = FileProvider.getUriForFile(
            activity,
            "${BuildConfig.APPLICATION_ID}.fileprovider",
            archive,
        )
        val shareIntent = Intent(Intent.ACTION_SEND)
            .setType(ARCHIVE_MIME_TYPE)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_TITLE, archive.name)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        shareIntent.clipData = ClipData.newUri(activity.contentResolver, archive.name, uri)
        return shareIntent to uri
    }
}

private fun reserveLegacyDownloadFile(directory: File, filename: String): File {
    var target = File(directory, filename)
    val base = target.nameWithoutExtension
    val extension = target.extension.takeIf(String::isNotBlank)?.let { ".$it" }.orEmpty()
    var index = 2
    // Claim the path before copying so a colliding file is never truncated or removed.
    while (!target.createNewFile()) {
        target = File(directory, "$base-$index$extension")
        index++
    }
    return target
}

private fun ResolveInfo.toArchiveShareTarget(
    context: Context, seen: MutableSet<ComponentName>,
): ArchiveShareTarget? {
    val info = activityInfo?.takeIf { seen.add(ComponentName(it.packageName, it.name)) } ?: return null
    val label = loadLabel(context.packageManager).toString().takeIf(String::isNotBlank)
        ?: info.packageName
    return ArchiveShareTarget(info.packageName, info.name, label)
}

fun handleSupportExportPermissionResult(
    requestCode: Int,
    grantResults: IntArray,
) {
    if (requestCode != REQUEST_WRITE_DOWNLOADS) return
    val pendingExport = pendingLegacyDownloadsFlow
    pendingLegacyDownloadsFlow = null
    val activity = pendingExport?.activity?.get() ?: return
    if (!activity.isFinishing && !activity.isDestroyed) {
        val flow = ArchiveExportFlow(activity, pendingExport.archive, pendingExport.labels)
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            flow.saveToDownloadsAfterPermission()
        } else {
            flow.showSaveFailure()
        }
    }
}

fun clearPendingSupportExportFlow() {
    pendingLegacyDownloadsFlow = null
}

private data class ArchiveExportOption(val label: String, val action: () -> Unit)

private data class ArchiveExportLabels(
    val chooser: Int,
    val saving: Int,
    val saveFailed: Int,
    val noTarget: Int,
    val shareTargetTitle: Int,
    val shareFailed: Int,
)

private data class ArchiveShareTarget(
    val packageName: String,
    val className: String,
    val label: String,
)

private const val LOCALSEND_PACKAGE = "org.localsend.localsend_app"
private const val ARCHIVE_MIME_TYPE = "application/zip"
private const val REQUEST_WRITE_DOWNLOADS = 24061
private const val ARCHIVE_RETENTION_MS = 60 * 60 * 1000L
private val ARCHIVE_RETENTION_LOCK = Any()
private val ARCHIVE_EXPORT_IO_EXECUTOR = Executors.newSingleThreadScheduledExecutor { runnable ->
    Thread(runnable, "mpvNova-archive-export")
}

private val SUPPORT_EXPORT_LABELS = ArchiveExportLabels(
    chooser = R.string.support_export_chooser,
    saving = R.string.support_export_saving,
    saveFailed = R.string.support_export_save_failed,
    noTarget = R.string.support_export_no_target,
    shareTargetTitle = R.string.support_export_share_target_title,
    shareFailed = R.string.support_export_share_failed,
)

private val FULL_BACKUP_EXPORT_LABELS = ArchiveExportLabels(
    chooser = R.string.full_backup_export_destination,
    saving = R.string.full_backup_export_saving,
    saveFailed = R.string.full_backup_export_failed,
    noTarget = R.string.full_backup_export_no_target,
    shareTargetTitle = R.string.full_backup_export_share_target_title,
    shareFailed = R.string.full_backup_export_share_failed,
)

// Retain the request data, not the flow (which strongly owns its Activity).
// A weak flow reference could lose a live request while the permission dialog is open.
private data class PendingLegacyDownloadsExport(
    val activity: WeakReference<Activity>,
    val archive: File,
    val labels: ArchiveExportLabels,
)

private var pendingLegacyDownloadsFlow: PendingLegacyDownloadsExport? = null
