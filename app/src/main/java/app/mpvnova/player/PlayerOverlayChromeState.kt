package app.mpvnova.player

import android.app.Dialog
import android.os.Handler
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog

internal class PlayerOverlayChromeState(
    onHidePlayerToast: () -> Unit,
) {
    // Dialog stack & chrome.
    // The frontmost player dialog (set when shown). Toasts host inside its window so
    // they render above the panel instead of behind it.
    var topPlayerDialog: Dialog? = null
    val playerDialogStack = mutableListOf<Dialog>()
    var playerChromeSnapshot: PlayerChromeSnapshot? = null

    // Toasts.
    var overlayToastView: View? = null
    var overlayToastHideRunnable: Runnable? = null
    var playerToastState: PlayerToastState? = null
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
    var subtitleStyleReturnAction: (() -> Unit)? = null
    var subtitleStyleNavigationPending = false

    val hasOpenDialog: Boolean
        get() = playerDialogStack.any { it.isShowing }

    fun pruneDismissedDialogs() {
        playerDialogStack.removeAll { !it.isShowing }
        topPlayerDialog = playerDialogStack.lastOrNull { it.isShowing }
            ?: topPlayerDialog?.takeIf { it.isShowing }
    }

    fun currentDialogHost(): ViewGroup? {
        pruneDismissedDialogs()
        return topPlayerDialog?.window?.decorView as? ViewGroup
    }

    fun dismissAllForScreensaver() {
        drawerReopenPending = false
        drawerReopenScheduled = false
        playerDialogStack.toList().forEach { it.dismiss() }
        playerDialogStack.clear()
        topPlayerDialog = null
    }

    fun onDestroy(fadeHandler: Handler) {
        fadeHandler.removeCallbacks(playerToastHideRunnable)
        overlayToastHideRunnable?.let(fadeHandler::removeCallbacks)
        overlayToastHideRunnable = null
        overlayToastView?.let { view ->
            view.animate().cancel()
            (view.parent as? ViewGroup)?.removeView(view)
        }
        overlayToastView = null
        playerToastState = null
        playerDialogStack.clear()
        topPlayerDialog = null
        currentDrawerDialog = null
        playerChromeSnapshot = null
        subtitleStyleReturnAction = null
    }
}
