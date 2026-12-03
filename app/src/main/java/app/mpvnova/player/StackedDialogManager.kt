package app.mpvnova.player

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.View
import android.view.WindowManager
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/**
 * Activity-scoped stacked-dialog coordinator shared across player and settings screens.
 *
 * When a child dialog opens on top of an existing parent dialog, the parent window is
 * hidden via WindowManager alpha + dim suppression instead of setting decorView GONE,
 * keeping Dialog.isShowing(), window bounds, and focus trees intact across all flows.
 */
internal object StackedDialogManager {
    private const val MAX_CONTEXT_WRAPPER_DEPTH = 32
    private const val PRE_ATTACH_RECHECK_DELAY_MS = 50L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val hosts = WeakHashMap<Activity, ActivityDialogHost>()

    fun register(
        context: Context,
        dialog: Dialog,
        onClosed: (() -> Unit)? = null,
        onTopRestored: (() -> Unit)? = null,
    ) {
        val activity = findHostActivity(context) ?: return
        if (activity.isFinishing || activity.isDestroyed || !dialog.isShowing) return
        val host = hostFor(activity)
        val closed = host.pruneDismissed()
        val isNew = dialog !in host.stack
        if (isNew) {
            host.stack += dialog
            attachLifecycleCleanup(activity, dialog)
        }
        if (onClosed != null) {
            host.onClosedCallbacks[dialog] = onClosed
        }
        if (onTopRestored != null) {
            host.onTopRestored = onTopRestored
        }
        host.syncVisibility()
        closed.forEach { it.invoke() }
    }

    fun sync(context: Context) {
        val activity = findHostActivity(context) ?: return
        val host = hosts[activity] ?: return
        val closed = host.pruneDismissed()
        host.syncVisibility()
        closed.forEach { it.invoke() }
    }

    fun onDialogDismissed(context: Context, dialog: Dialog) {
        val activity = findHostActivity(context) ?: return
        val host = hosts[activity] ?: return
        val closedCallbacks = host.removeDialog(dialog)
        host.syncVisibility()
        closedCallbacks.forEach { it.invoke() }
    }

    fun isHidden(context: Context, dialog: Dialog): Boolean {
        val activity = findHostActivity(context) ?: return false
        val host = hosts[activity] ?: return false
        return dialog in host.hiddenStates
    }

    fun clear(activity: Activity) {
        hosts[activity]?.clear()
    }

    fun findHostActivity(context: Context): Activity? {
        var current: Context? = context
        var depth = 0
        while (current is ContextWrapper && depth < MAX_CONTEXT_WRAPPER_DEPTH) {
            if (current is Activity) return current
            val base = current.baseContext
            if (base === current) return null
            current = base
            depth++
        }
        return current as? Activity
    }

    private fun hostFor(activity: Activity): ActivityDialogHost {
        hosts[activity]?.let { return it }
        val host = ActivityDialogHost()
        hosts[activity] = host
        (activity as? LifecycleOwner)?.lifecycle?.addObserver(
            object : DefaultLifecycleObserver {
                override fun onDestroy(owner: LifecycleOwner) {
                    owner.lifecycle.removeObserver(this)
                    hosts.remove(activity)?.clear()
                }
            },
        )
        return host
    }

    private fun attachLifecycleCleanup(activity: Activity, dialog: Dialog) {
        val decor = dialog.window?.decorView ?: return
        var sawAttach = decor.isAttachedToWindow
        val listener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                sawAttach = true
            }

            override fun onViewDetachedFromWindow(view: View) {
                view.removeOnAttachStateChangeListener(this)
                mainHandler.post { onDialogDismissed(activity, dialog) }
            }
        }
        decor.addOnAttachStateChangeListener(listener)
        if (!sawAttach) {
            watchPreAttachDismissal(activity, dialog, decor, listener) { sawAttach }
        }
    }

    private fun watchPreAttachDismissal(
        activity: Activity,
        dialog: Dialog,
        decor: View,
        listener: View.OnAttachStateChangeListener,
        sawAttach: () -> Boolean,
    ) {
        Choreographer.getInstance().postFrameCallback {
            if (sawAttach()) return@postFrameCallback
            if (!dialog.isShowing) {
                decor.removeOnAttachStateChangeListener(listener)
                onDialogDismissed(activity, dialog)
            } else {
                mainHandler.postDelayed(
                    {
                        if (!sawAttach() && !dialog.isShowing) {
                            decor.removeOnAttachStateChangeListener(listener)
                            onDialogDismissed(activity, dialog)
                        }
                    },
                    PRE_ATTACH_RECHECK_DELAY_MS,
                )
            }
        }
    }

    private class ActivityDialogHost {
        val stack = mutableListOf<Dialog>()
        val hiddenStates = mutableMapOf<Dialog, HiddenWindowState>()
        val onClosedCallbacks = mutableMapOf<Dialog, () -> Unit>()
        var onTopRestored: (() -> Unit)? = null

        fun pruneDismissed(): List<() -> Unit> {
            val closed = mutableListOf<() -> Unit>()
            val iterator = stack.iterator()
            while (iterator.hasNext()) {
                val dialog = iterator.next()
                if (!dialog.isShowing) {
                    iterator.remove()
                    hiddenStates.remove(dialog)
                    onClosedCallbacks.remove(dialog)?.let(closed::add)
                }
            }
            val active = stack.toSet()
            hiddenStates.keys.retainAll(active)
            onClosedCallbacks.keys.retainAll(active)
            return closed
        }

        fun removeDialog(dialog: Dialog): List<() -> Unit> {
            val closed = mutableListOf<() -> Unit>()
            stack.remove(dialog)
            hiddenStates.remove(dialog)
            onClosedCallbacks.remove(dialog)?.let(closed::add)
            closed += pruneDismissed()
            return closed
        }

        fun syncVisibility() {
            val top = stack.lastOrNull { it.isShowing }
            stack.forEach { dialog ->
                if (!dialog.isShowing) return@forEach
                if (dialog === top) {
                    restoreIfHidden(dialog)
                } else {
                    hideIfVisible(dialog)
                }
            }
        }

        fun clear() {
            stack.clear()
            hiddenStates.clear()
            onClosedCallbacks.clear()
            onTopRestored = null
        }

        private fun hideIfVisible(dialog: Dialog) {
            if (dialog in hiddenStates) return
            val window = dialog.window ?: return
            val lp = window.attributes
            hiddenStates[dialog] = HiddenWindowState(
                alpha = lp.alpha,
                dimAmount = lp.dimAmount,
                hadDimBehind = (lp.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND) != 0,
                savedFocus = dialog.currentFocus?.let(::WeakReference),
            )
            lp.alpha = 0f
            lp.dimAmount = 0f
            lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND.inv()
            runCatching { window.attributes = lp }
        }

        private fun restoreIfHidden(dialog: Dialog) {
            val saved = hiddenStates.remove(dialog) ?: return
            val window = dialog.window ?: return
            val lp = window.attributes
            lp.alpha = saved.alpha
            lp.dimAmount = saved.dimAmount
            lp.flags = if (saved.hadDimBehind) {
                lp.flags or WindowManager.LayoutParams.FLAG_DIM_BEHIND
            } else {
                lp.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND.inv()
            }
            runCatching { window.attributes = lp }
            val decor = window.decorView
            decor.post {
                if (!dialog.isShowing || stack.lastOrNull { it.isShowing } !== dialog) return@post
                val target = saved.savedFocus?.get()?.takeIf {
                    it.isAttachedToWindow && it.isEnabled && it.isFocusable && it.isShown
                }
                if (target?.requestFocus() != true && dialog.currentFocus == null) {
                    decor.requestFocus()
                }
                onTopRestored?.invoke()
            }
        }
    }

    private data class HiddenWindowState(
        val alpha: Float,
        val dimAmount: Float,
        val hadDimBehind: Boolean,
        val savedFocus: WeakReference<View>?,
    )
}
