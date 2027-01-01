package app.mpvnova.player

import android.app.Dialog
import android.os.Handler
import android.view.View
import androidx.appcompat.app.AlertDialog

internal class PlayerOverlayChromeState(
    onHidePlayerToast: () -> Unit,
) {
    // Dialog stack & chrome.
    var topPlayerDialog: Dialog? = null
    val playerDialogStack = mutableListOf<Dialog>()
    var playerChromeSnapshot: PlayerChromeSnapshot? = null
    val fadingDialogChromeViews = mutableSetOf<View>()

    // Toasts.
    var overlayToastDialog: Dialog? = null
    var overlayToastView: View? = null
    var overlayToastAnchorDialog: Dialog? = null
    var overlayToastObservedDecor: View? = null
    var overlayToastLayoutListener: View.OnLayoutChangeListener? = null
    var overlayToastHideRunnable: Runnable? = null
    var playerToastState: PlayerToastState? = null
    var playerToastHiding = false
    var playerToastTargetX: Float? = null
    var playerToastTargetY: Float? = null
    var playerToastSolid: Boolean? = null
    var overlayToastSolid: Boolean? = null
    var playerToastToken = 0
    val playerToastHideRunnable = Runnable { onHidePlayerToast() }

    // Depth-counted so stacked dialogs don't leave keep-open stuck on (which froze the file at EOF).
    var keepOpenDialogDepth = 0
    var keepOpenSavedValue: String? = null

    // Drawer & child-transition flags.
    var lastDrawerTab: DrawerTab = DrawerTab.VIDEO
    var drawerReopenPending = false
    var drawerReopenScheduled = false
    var currentDrawerDialog: AlertDialog? = null
    var trackPanelChildTransition = false
    var choicePanelReturnActive = false
    var subtitleStyleReturnAction: (() -> Unit)? = null
    var subtitleStyleNavigationPending = false

    val hasOpenDialog: Boolean
        get() = playerDialogStack.any { it.isShowing }

    fun pruneDismissedDialogs() {
        playerDialogStack.removeAll { !it.isShowing }
        topPlayerDialog = playerDialogStack.lastOrNull { it.isShowing }
            ?: topPlayerDialog?.takeIf { it.isShowing }
    }

    fun detachOverlayToastObserver() {
        val listener = overlayToastLayoutListener
        if (listener != null) {
            overlayToastObservedDecor?.removeOnLayoutChangeListener(listener)
        }
        overlayToastLayoutListener = null
        overlayToastObservedDecor = null
    }

    fun dismissOverlayToastDialog() {
        detachOverlayToastObserver()
        overlayToastView?.animate()?.cancel()
        overlayToastDialog?.let { dialog ->
            runCatching { if (dialog.isShowing) dialog.dismiss() }
        }
        overlayToastDialog = null
        overlayToastView = null
        overlayToastAnchorDialog = null
        overlayToastSolid = null
    }

    fun dismissAllForScreensaver() {
        drawerReopenPending = false
        drawerReopenScheduled = false
        trackPanelChildTransition = false
        choicePanelReturnActive = false
        dismissOverlayToastDialog()
        fadingDialogChromeViews.toList().forEach { view ->
            view.animate().setListener(null).cancel()
            if (view.alpha != 1f) view.alpha = 1f
        }
        fadingDialogChromeViews.clear()
        playerChromeSnapshot = null
        playerToastHiding = false
        playerToastTargetX = null
        playerToastTargetY = null
        playerDialogStack.toList().forEach { it.dismiss() }
        playerDialogStack.clear()
        topPlayerDialog = null
    }

    fun onDestroy(fadeHandler: Handler) {
        trackPanelChildTransition = false
        choicePanelReturnActive = false
        fadeHandler.removeCallbacks(playerToastHideRunnable)
        overlayToastHideRunnable?.let(fadeHandler::removeCallbacks)
        overlayToastHideRunnable = null
        dismissOverlayToastDialog()
        fadingDialogChromeViews.toList().forEach { it.animate().setListener(null).cancel() }
        fadingDialogChromeViews.clear()
        playerToastState = null
        playerToastHiding = false
        playerToastTargetX = null
        playerToastTargetY = null
        playerDialogStack.clear()
        topPlayerDialog = null
        currentDrawerDialog = null
        playerChromeSnapshot = null
        subtitleStyleReturnAction = null
    }
}
