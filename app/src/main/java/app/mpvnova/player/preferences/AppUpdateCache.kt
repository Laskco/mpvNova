package app.mpvnova.player.preferences

import android.app.Activity
import android.content.Context
import androidx.preference.PreferenceManager
import app.mpvnova.player.BuildConfig
import app.mpvnova.player.R
import org.json.JSONArray
import java.io.File
import java.lang.ref.WeakReference

private val updateApkOwners = mutableMapOf<File, WeakReference<Activity>>()
private val installerUpdateApks = mutableMapOf<File, InstallerApkOwner>()
private const val INSTALLER_ORPHAN_GRACE_MS = 7L * 24 * 60 * 60 * 1000

private data class InstallerApkOwner(val activity: WeakReference<Activity>, var retainedAt: Long)

internal fun AppUpdateManager.retainDownloadedApk(apkFile: File): File {
    synchronized(updateApkOwners) {
        if (activity.isFinishing || activity.isDestroyed) {
            apkFile.delete()
        } else {
            updateApkOwners[apkFile] = WeakReference(activity)
        }
    }
    return apkFile
}

internal fun releaseDownloadedApk(apkFile: File) = synchronized(updateApkOwners) {
    updateApkOwners.remove(apkFile)
    if (apkFile !in installerUpdateApks)
        apkFile.delete()
}

internal fun releaseActivityUpdateApks(activity: Activity) = synchronized(updateApkOwners) {
    val downloads = updateApkOwners.entries.iterator()
    while (downloads.hasNext()) {
        val (file, owner) = downloads.next()
        if (owner.get() === activity) {
            downloads.remove()
            if (file !in installerUpdateApks) file.delete()
        }
    }
    installerUpdateApks.forEach { (file, owner) ->
        if (owner.activity.get() === activity) {
            owner.activity.clear()
            owner.retainedAt = System.currentTimeMillis()
            file.setLastModified(owner.retainedAt)
        }
    }
}

internal fun AppUpdateManager.retainUpdateInstaller(apkFile: File) = synchronized(updateApkOwners) {
    val now = System.currentTimeMillis()
    installerUpdateApks.forEach { (file, owner) ->
        if (owner.activity.get() === activity) {
            owner.activity.clear()
            owner.retainedAt = now
            file.setLastModified(now)
        }
    }
    installerUpdateApks[apkFile] = InstallerApkOwner(WeakReference(activity), now)
    apkFile.setLastModified(now)
    updateApkOwners.remove(apkFile)
}

internal fun Context.finishUpdateInstaller(apkFile: File) = synchronized(updateApkOwners) {
    installerUpdateApks.remove(apkFile)
    apkFile.delete()
    val preferences = PreferenceManager.getDefaultSharedPreferences(this)
    if (preferences.getString(PENDING_UPDATE_APK_PATH_KEY, null) == apkFile.absolutePath) {
        preferences.edit().remove(PENDING_UPDATE_TAG_KEY).remove(PENDING_UPDATE_APK_PATH_KEY).apply()
    }
}

internal fun AppUpdateManager.cleanupUpdateCache(
    now: Long = System.currentTimeMillis(),
) = synchronized(updateApkOwners) {
    installerUpdateApks.keys.removeAll { !it.exists() }
    updateApkOwners.entries.removeAll { (_, owner) ->
        owner.get()?.let { it.isFinishing || it.isDestroyed } != false
    }
    val updatesDir = File(activity.cacheDir, UPDATE_CACHE_DIR)
    updatesDir.listFiles()?.forEach { file ->
        val isRemovable = file.extension.equals("part", ignoreCase = true) ||
            (file.extension.equals("apk", ignoreCase = true) && !isProtectedInstallerApk(file, now))
        if (isRemovable && file !in updateApkOwners) {
            installerUpdateApks.remove(file)
            file.delete()
        }
    }
}

private fun isProtectedInstallerApk(file: File, now: Long): Boolean {
    val installer = installerUpdateApks[file]
    val activity = installer?.activity?.get()
    if (activity?.isDestroyed == true) {
        installer.activity.clear()
        installer.retainedAt = now
        file.setLastModified(now)
    }
    val hasActiveOwner = activity != null && !activity.isDestroyed
    val retainedAt = installer?.retainedAt ?: file.lastModified()
    return hasActiveOwner || now - retainedAt < INSTALLER_ORPHAN_GRACE_MS
}

internal fun AppUpdateManager.rememberPendingUpdate(tagName: String?, apkFile: File) {
    if (tagName.isNullOrBlank())
        return
    PreferenceManager.getDefaultSharedPreferences(activity)
        .edit()
        .putString(PENDING_UPDATE_TAG_KEY, tagName)
        .putString(PENDING_UPDATE_APK_PATH_KEY, apkFile.absolutePath)
        .apply()
}

internal fun AppUpdateManager.cleanupInstalledUpdateIfNeeded() {
    val preferences = PreferenceManager.getDefaultSharedPreferences(activity)
    val pendingTag = preferences.getString(PENDING_UPDATE_TAG_KEY, null)?.takeIf { it.isNotBlank() }
        ?: return
    val currentVersion = normalizedVersion(BuildConfig.VERSION_NAME)
    if (!versionsMatch(pendingTag, currentVersion))
        return

    preferences.getString(PENDING_UPDATE_APK_PATH_KEY, null)
        ?.takeIf { it.isNotBlank() }
        ?.let { path ->
            synchronized(updateApkOwners) {
                val file = File(path)
                if (activity.isUpdateCacheApk(file) && file !in updateApkOwners && file !in installerUpdateApks)
                    file.delete()
            }
        }
    cleanupUpdateCache()
    preferences.edit()
        .remove(PENDING_UPDATE_TAG_KEY)
        .remove(PENDING_UPDATE_APK_PATH_KEY)
        .apply()
}

internal data class ReleaseHistoryEntry(
    val tag: String,
    val title: String?,
    val notes: String,
    val timestampMs: Long,
)

internal fun AppUpdateManager.releaseHistory(): JSONArray {
    val raw = PreferenceManager.getDefaultSharedPreferences(activity)
        .getString(RELEASE_HISTORY_KEY, null)
        ?: return JSONArray()
    return runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
}

internal fun Context.readReleaseHistoryEntries(): List<ReleaseHistoryEntry> {
    val raw = PreferenceManager.getDefaultSharedPreferences(this)
        .getString(RELEASE_HISTORY_KEY, null)
        ?: return emptyList()
    val array = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
    return buildList {
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val tag = item.optString("tag")
                .ifBlank { getString(R.string.update_history_unknown_version) }
            val title = item.optString("name")
                .takeIf { it.isNotBlank() && it != tag }
                ?.cleanMarkdown()
            val notes = item.optString("notes")
                .ifBlank { getString(R.string.update_notes_empty) }
                .cleanMarkdown()
            add(
                ReleaseHistoryEntry(
                    tag = tag,
                    title = title,
                    notes = notes,
                    timestampMs = item.optLong("time", 0L),
                ),
            )
        }
    }
}

internal fun Context.cachedPendingUpdateApk(): Pair<String, File>? {
    val prefs = PreferenceManager.getDefaultSharedPreferences(this)
    val tag = prefs.getString(PENDING_UPDATE_TAG_KEY, null)?.takeIf { it.isNotBlank() } ?: return null
    val path = prefs.getString(PENDING_UPDATE_APK_PATH_KEY, null)?.takeIf { it.isNotBlank() } ?: return null
    val file = File(path)
    if (!file.isFile || !isUpdateCacheApk(file)) return null
    return tag to file
}
