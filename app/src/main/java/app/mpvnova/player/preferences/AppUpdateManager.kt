package app.mpvnova.player.preferences

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import app.mpvnova.player.R
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class AppUpdateManager(internal val activity: Activity) {
    var onDialogHostStateChanged: ((showing: Boolean) -> Unit)? = null
    var onDialogKeyEvent: (() -> Unit)? = null

    internal var busyDialog: ActiveUpdateDialog? = null
    internal var installProgressDialog: AlertDialog? = null
    internal var pendingInstallApk: File? = null
    internal var pendingInstallTag: String? = null
    internal var permissionSettingsOpened = false
    private val installLaunchers = mutableMapOf<File, ActivityResultLauncher<Intent>>()
    private val activeDialogs = mutableSetOf<AlertDialog>()
    private var dialogHostShowing = false
    private val dialogHandler = Handler(Looper.getMainLooper())

    init {
        (activity as? LifecycleOwner)?.lifecycle?.addObserver(LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumeProfiledUpdateUi()
            if (event == Lifecycle.Event.ON_PAUSE) pauseProfiledUpdateUi()
            if (event == Lifecycle.Event.ON_DESTROY) {
                hideProfiledInstallProgress()
                hideBusy()
                cancelPendingInstall()
                releaseActivityUpdateApks(activity)
                installLaunchers.values.forEach { it.unregister() }
                installLaunchers.clear()
                clearHostedDialogs()
            }
        })
        if (cleanupInProgress.compareAndSet(false, true)) {
            Thread(
                {
                    try {
                        cleanupInstalledUpdateIfNeeded()
                        cleanupUpdateCache()
                    } finally {
                        cleanupInProgress.set(false)
                    }
                },
                "mpvNova-update-cache-clean",
            ).apply {
                isDaemon = true
                start()
            }
        }
    }

    internal fun showInPlayerUpdateDialog(release: ReleaseInfo) {
        showAvailableUpdateDialog(release)
    }

    fun checkForUpdates(
        showIfCurrent: Boolean = true,
        respectIgnored: Boolean = false,
        showProgress: Boolean = true
    ) {
        runUpdateOperation(
            message = if (showProgress) activity.getString(R.string.update_checking) else null,
            operation = { fetchLatestRelease() }
        ) { result ->
            result.fold(
                onSuccess = { release -> showUpdateResult(release, showIfCurrent, respectIgnored) },
                onFailure = { error ->
                    if (showProgress)
                        showError(activity.getString(R.string.update_check_failed, error.cleanMessage()))
                }
            )
        }
    }

    internal fun <T> runUpdateOperation(
        message: String?,
        operation: () -> T,
        onDiscard: (T) -> Unit = {},
        onResult: (Result<T>) -> Unit
    ): Boolean {
        val unavailable = activity.isFinishing || activity.isDestroyed
        if (unavailable || hasProfiledInstallProgress() ||
            !updateInProgress.compareAndSet(false, true))
            return false
        var workerStarted = false
        try {
            if (message != null)
                showBusy(message)
            Thread {
                executeUpdateOperation(operation, onDiscard, onResult)
            }.start()
            workerStarted = true
        } finally {
            if (!workerStarted) {
                try {
                    hideBusy()
                } finally {
                    updateInProgress.set(false)
                }
            }
        }
        return true
    }

    private fun <T> executeUpdateOperation(
        operation: () -> T,
        onDiscard: (T) -> Unit,
        onResult: (Result<T>) -> Unit,
    ) {
        val result = runCatching(operation)
        var resultPosted = false
        try {
            activity.runOnUiThread { finishUpdateOperation(result, onDiscard, onResult) }
            resultPosted = true
        } finally {
            if (!resultPosted) {
                try {
                    result.onSuccess(onDiscard)
                } finally {
                    updateInProgress.set(false)
                }
            }
        }
    }

    private fun <T> finishUpdateOperation(
        result: Result<T>,
        onDiscard: (T) -> Unit,
        onResult: (Result<T>) -> Unit,
    ) {
        var delivered = false
        try {
            if (activity.isFinishing || activity.isDestroyed) {
                busyDialog = null
                return
            }
            val currentBusy = busyDialog
            onResult(result)
            if (busyDialog === currentBusy) {
                hideBusy()
            }
            delivered = true
        } finally {
            try {
                if (!delivered)
                    result.onSuccess(onDiscard)
            } finally {
                updateInProgress.set(false)
            }
        }
    }

    fun resumePendingInstallIfAllowed() {
        val apk = pendingInstallApk ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || activity.packageManager.canRequestPackageInstalls()) {
            val tagName = pendingInstallTag
            pendingInstallApk = null
            pendingInstallTag = null
            permissionSettingsOpened = false
            installDownloadedApk(tagName, apk)
        } else if (permissionSettingsOpened) {
            cancelPendingInstall()
        }
    }

    internal fun hasPendingInstall(tagName: String? = null): Boolean {
        val inMemoryMatch = pendingInstallApk?.isFile == true &&
            (tagName == null || pendingInstallTag?.let { versionsMatch(it, tagName) } == true)
        if (inMemoryMatch) return true
        val cached = activity.cachedPendingUpdateApk() ?: return false
        return tagName == null || versionsMatch(cached.first, tagName)
    }

    internal fun installPendingOrDownload(release: ReleaseInfo) {
        if (pendingInstallApk?.isFile == true) {
            if (pendingInstallTag?.let { versionsMatch(it, release.tagName) } == true) {
                resumePendingInstallIfAllowed()
                return
            }
            cancelPendingInstall()
        }
        val cached = activity.cachedPendingUpdateApk()
        if (cached != null && versionsMatch(cached.first, release.tagName)) {
            installDownloadedApk(cached.first, cached.second)
            return
        }
        downloadUpdate(release)
    }

    internal fun cancelPendingInstall() {
        pendingInstallApk?.let(::releaseDownloadedApk)
        pendingInstallApk = null
        pendingInstallTag = null
        permissionSettingsOpened = false
    }

    internal fun launchApkInstaller(tagName: String?, apkFile: File, intent: Intent) {
        val launcher = (activity as? ComponentActivity)?.activityResultRegistry?.register(
            "AppUpdateManager.install.${apkFile.name}",
            ActivityResultContracts.StartActivityForResult(),
        ) {
            activity.finishUpdateInstaller(apkFile)
            installLaunchers.remove(apkFile)?.unregister()
        }
        if (launcher != null)
            installLaunchers[apkFile] = launcher
        retainUpdateInstaller(apkFile)
        var launched = false
        try {
            rememberPendingUpdate(tagName, apkFile)
            if (launcher != null) launcher.launch(intent) else activity.startActivity(intent)
            launched = true
        } finally {
            if (!launched) {
                activity.finishUpdateInstaller(apkFile)
                installLaunchers.remove(apkFile)?.unregister()
            }
        }
    }

    internal fun onHostedDialogShowing(dialog: AlertDialog) {
        if (!dialogHostShowing) {
            dialogHostShowing = true
            onDialogHostStateChanged?.invoke(true)
        }
        activeDialogs.add(dialog)
    }

    internal fun onHostedDialogFailedToShow(dialog: AlertDialog) {
        activeDialogs.remove(dialog)
        scheduleDialogHostIdleCheck()
    }

    internal fun onHostedDialogDismissed(dialog: AlertDialog) {
        activeDialogs.remove(dialog)
        scheduleDialogHostIdleCheck()
    }

    internal fun onHostedDialogDetached() {
        scheduleDialogHostIdleCheck()
    }

    private fun scheduleDialogHostIdleCheck() {
        dialogHandler.post {
            pruneInactiveDialogs()
            if (activeDialogs.isEmpty() && dialogHostShowing) {
                dialogHostShowing = false
                onDialogHostStateChanged?.invoke(false)
            }
        }
    }

    private fun pruneInactiveDialogs() {
        val iterator = activeDialogs.iterator()
        while (iterator.hasNext()) {
            if (!iterator.next().isShowing) {
                iterator.remove()
            }
        }
    }

    internal fun clearHostedDialogs() {
        dialogHandler.removeCallbacksAndMessages(null)
        activeDialogs.toList().forEach { dialog ->
            if (dialog.isShowing) {
                dialog.dismiss()
            }
        }
        activeDialogs.clear()
        if (dialogHostShowing) {
            dialogHostShowing = false
            onDialogHostStateChanged?.invoke(false)
        }
    }

    private companion object {
        val updateInProgress = AtomicBoolean(false)
        val cleanupInProgress = AtomicBoolean(false)
    }
}
