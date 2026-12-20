package app.mpvnova.player

import android.content.Context
import android.content.res.ColorStateList
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import androidx.appcompat.widget.TooltipCompat
import androidx.core.view.isVisible

/**
 * Shared inline filter-as-you-type search bar controller for Storage and Network browsers.
 * Keeps the list visible while typing and supports D-pad navigation, quick editing, and IME handling.
 */
internal class ShellInlineSearchBar(
    private val container: View,
    private val icon: ImageView,
    private val input: EditText,
    private val clearButton: ImageButton,
    private val callbacks: Callbacks,
) {
    interface Callbacks {
        fun onQueryChanged(query: String)
        fun onLeftToRail()
        fun onUp(): Boolean
        fun onDown(): Boolean
        fun onFocused()
        fun onVisibilityChanged(open: Boolean)
    }

    private var suppressTextWatch = false
    private var openState = false
    private val accentTint = ColorStateList.valueOf(
        resolveAttrOrColor(container.context, R.attr.mpvAccentHot, R.color.tv_purple_hot),
    )
    private val dimTint = ColorStateList.valueOf(
        resolveAttrOrColor(container.context, R.attr.mpvTextDim, R.color.tv_text_dim),
    )

    val isOpen: Boolean
        get() = openState && container.isVisible

    val currentQuery: String
        get() = input.text?.toString()?.trim().orEmpty()

    init {
        container.setOnClickListener { focusInput(showKeyboard = true) }
        bindInputListeners()
        bindClearButtonListeners()
        updateVisualState()
    }

    fun openAndFocus(showKeyboard: Boolean = true) {
        val wasOpen = isOpen
        openState = true
        container.isVisible = true
        if (!wasOpen) callbacks.onVisibilityChanged(true)
        updateVisualState()
        focusInput(showKeyboard = showKeyboard)
    }

    fun focusInput(showKeyboard: Boolean = false): Boolean {
        if (!isOpen) return false
        val focused = input.requestFocus()
        input.setSelection(input.text?.length ?: 0)
        if (showKeyboard) {
            input.post {
                if (!isOpen || !input.isAttachedToWindow) return@post
                input.requestFocus()
                input.setSelection(input.text?.length ?: 0)
                val imm = input.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.showSoftInput(input, 0)
            }
        }
        return focused
    }

    fun close(clearQuery: Boolean = true, notifyQueryChange: Boolean = true): Boolean {
        val hadText = currentQuery.isNotEmpty()
        val wasOpen = openState || container.isVisible
        if (!wasOpen && !hadText) return false
        hideKeyboard()
        if (clearQuery && !input.text.isNullOrEmpty()) {
            suppressTextWatch = true
            input.setText("")
            suppressTextWatch = false
        }
        openState = false
        container.isVisible = false
        container.isSelected = false
        container.isActivated = false
        if (clearQuery && hadText && notifyQueryChange) {
            callbacks.onQueryChanged("")
        }
        if (wasOpen) callbacks.onVisibilityChanged(false)
        return true
    }

    fun setVisibleForContext(allowed: Boolean) {
        if (!allowed) {
            if (container.isVisible) {
                hideKeyboard()
                container.isVisible = false
            }
        } else if (openState && !container.isVisible) {
            container.isVisible = true
            updateVisualState()
        }
    }

    fun hideKeyboard() {
        val imm = input.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(input.windowToken, 0)
    }

    private fun bindInputListeners() {
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (suppressTextWatch) return
                updateVisualState()
                callbacks.onQueryChanged(s?.toString()?.trim().orEmpty())
            }
        })

        input.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                input.setSelection(input.text?.length ?: 0)
                callbacks.onFocused()
            } else if (!clearButton.hasFocus()) {
                hideKeyboard()
            }
            updateVisualState()
        }

        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                actionId == EditorInfo.IME_ACTION_DONE ||
                actionId == EditorInfo.IME_ACTION_GO ||
                actionId == EditorInfo.IME_ACTION_NEXT
            ) {
                hideKeyboard()
                callbacks.onDown()
                true
            } else {
                false
            }
        }

        input.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            handleInputKeyDown(keyCode)
        }
    }

    private fun handleInputKeyDown(keyCode: Int): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_UP -> {
            hideKeyboard()
            callbacks.onUp()
        }
        KeyEvent.KEYCODE_DPAD_DOWN -> {
            hideKeyboard()
            callbacks.onDown()
        }
        KeyEvent.KEYCODE_DPAD_LEFT -> {
            val start = input.selectionStart
            val end = input.selectionEnd
            if (start <= 0 && end <= 0) {
                hideKeyboard()
                callbacks.onLeftToRail()
                true
            } else {
                false
            }
        }
        KeyEvent.KEYCODE_DPAD_RIGHT -> {
            val len = input.text?.length ?: 0
            if (input.selectionStart >= len && input.selectionEnd >= len) {
                hideKeyboard()
                clearButton.requestFocus()
                true
            } else {
                false
            }
        }
        KeyEvent.KEYCODE_ESCAPE -> {
            callbacks.onUp()
            close(clearQuery = true, notifyQueryChange = true)
            true
        }
        else -> false
    }

    private fun bindClearButtonListeners() {
        clearButton.setOnClickListener {
            if (currentQuery.isNotEmpty()) {
                input.setText("")
                focusInput(showKeyboard = true)
            } else {
                callbacks.onUp()
                close(clearQuery = true, notifyQueryChange = true)
            }
        }

        clearButton.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) callbacks.onFocused()
            updateVisualState()
        }

        clearButton.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    focusInput(showKeyboard = false)
                    true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> true
                KeyEvent.KEYCODE_DPAD_UP -> callbacks.onUp()
                KeyEvent.KEYCODE_DPAD_DOWN -> callbacks.onDown()
                KeyEvent.KEYCODE_ESCAPE -> {
                    callbacks.onUp()
                    close(clearQuery = true, notifyQueryChange = true)
                    true
                }
                else -> false
            }
        }
    }

    private fun updateVisualState() {
        val hasQuery = currentQuery.isNotEmpty()
        val inputFocused = input.hasFocus()
        container.isSelected = inputFocused
        container.isActivated = hasQuery
        icon.imageTintList = if (inputFocused || hasQuery) accentTint else dimTint
        val descRes = if (hasQuery) R.string.shell_search_clear_input else R.string.shell_search_close
        val desc = container.context.getString(descRes)
        clearButton.contentDescription = desc
        TooltipCompat.setTooltipText(clearButton, desc)
    }
}
