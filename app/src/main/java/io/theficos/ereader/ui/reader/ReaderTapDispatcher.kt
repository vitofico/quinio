package io.theficos.ereader.ui.reader

import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import org.readium.r2.navigator.input.InputModifier
import org.readium.r2.navigator.input.Key
import org.readium.r2.navigator.input.KeyEvent

/**
 * Observes reader taps without consuming the WebView's touches. Swipes, long presses and
 * selection handles still belong to Readium. Selection mode bypasses every reader tap action,
 * including hiding the chrome; disabling tap navigation alone deliberately does not.
 */
internal class ReaderTapDispatcher(context: Context) : FrameLayout(context) {
    var onPrev: () -> Unit = {}
    var onNext: () -> Unit = {}
    var onToggleChrome: () -> Unit = {}
    var onScrollGesture: () -> Unit = {}
    var chromeVisible: Boolean = false
    var tapNavigationEnabled: Boolean = true

    var selectionModeEnabled: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            // A mode change can arrive between DOWN and UP. Cancel only our observer, leaving
            // the child's touch stream intact, and require a fresh DOWN before observing again.
            observeCurrentGesture = false
            val now = SystemClock.uptimeMillis()
            val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
            try {
                gesture.onTouchEvent(cancel)
            } finally {
                cancel.recycle()
            }
        }

    private var observeCurrentGesture = false

    private val gesture = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onScroll(first: MotionEvent?, current: MotionEvent, dx: Float, dy: Float): Boolean {
            onScrollGesture()
            return false
        }

    })

    // Readium invokes this only after checking links, decorations, selection and preventDefault.
    // Never act on raw UP, which must reach the publication before it can claim a tap.
    fun unhandledTap(x: Float, rtl: Boolean): Boolean {
        if (selectionModeEnabled || !observeCurrentGesture || width <= 0) return false
        observeCurrentGesture = false
        val fraction = x / width
        when {
            chromeVisible || fraction in 0.33f..0.67f -> onToggleChrome()
            !tapNavigationEnabled -> return false
            (fraction < 0.33f) == rtl -> onNext()
            else -> onPrev()
        }
        return true
    }

    /** Which way the book reads, for the arrow keys. */
    var rightToLeft: () -> Boolean = { false }

    /** Turns the page if [event] asks for it. Readium reports the keys a focused page received. */
    fun pageKey(event: KeyEvent): Boolean {
        val forward = pageTurnFor(event, rightToLeft()) ?: return false
        if (forward) onNext() else onPrev()
        return true
    }

    // After a touch, Android spends the next key press on leaving touch mode and delivers only its release.
    private var pressLost = false
    private val touchMode = ViewTreeObserver.OnTouchModeChangeListener { inTouchMode -> pressLost = !inTouchMode }

    // Mostly nothing in the reader has the focus, and then a key reaches no page at all.
    private val unhandledKeys = ViewCompat.OnUnhandledKeyEventListenerCompat { _, native ->
        val event = native.toReadium()
        val lost = pressLost && !chromeVisible
        pressLost = false
        event != null && pageKey(if (lost) event.copy(type = KeyEvent.Type.Down) else event)
    }

    /**
     * A page that gets the focus scrolls to its first link, far from the reader. The first key press
     * after a touch, an arrow key and Page Down all look for something to focus: only Tab may enter.
     */
    private fun mayEnterPage(direction: Int) = direction == View.FOCUS_FORWARD || direction == View.FOCUS_BACKWARD

    override fun onRequestFocusInDescendants(direction: Int, previouslyFocusedRect: Rect?): Boolean =
        mayEnterPage(direction) && super.onRequestFocusInDescendants(direction, previouslyFocusedRect)

    override fun addFocusables(views: ArrayList<View>, direction: Int, focusableMode: Int) {
        if (mayEnterPage(direction)) super.addFocusables(views, direction, focusableMode)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnTouchModeChangeListener(touchMode)
        ViewCompat.addOnUnhandledKeyEventListener(this, unhandledKeys)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnTouchModeChangeListener(touchMode)
        ViewCompat.removeOnUnhandledKeyEventListener(this, unhandledKeys)
        super.onDetachedFromWindow()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) observeCurrentGesture = !selectionModeEnabled
        if (!selectionModeEnabled && observeCurrentGesture) gesture.onTouchEvent(ev)
        if (ev.actionMasked == MotionEvent.ACTION_CANCEL) observeCurrentGesture = false
        return super.dispatchTouchEvent(ev)
    }
}

/** The page a key asks for: true for the next, false for the one before, null for any other key. */
internal fun pageTurnFor(event: KeyEvent, rtl: Boolean): Boolean? {
    val shift = InputModifier.Shift in event.modifiers
    if (event.type != KeyEvent.Type.Down || (event.modifiers - InputModifier.Shift).isNotEmpty()) return null
    if (event.key == Key.Space) return !shift
    if (shift) return null
    return when (event.key) {
        Key.PageDown -> true
        Key.PageUp -> false
        Key.ArrowRight -> !rtl
        Key.ArrowLeft -> rtl
        else -> null
    }
}

/** The keys that can turn a page, the way Readium names them. A key held down turns one page. */
internal fun android.view.KeyEvent.toReadium(): KeyEvent? {
    val key = when (keyCode) {
        android.view.KeyEvent.KEYCODE_PAGE_DOWN -> Key.PageDown
        android.view.KeyEvent.KEYCODE_PAGE_UP -> Key.PageUp
        android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> Key.ArrowRight
        android.view.KeyEvent.KEYCODE_DPAD_LEFT -> Key.ArrowLeft
        android.view.KeyEvent.KEYCODE_SPACE -> Key.Space
        else -> return null
    }
    if (repeatCount > 0) return null
    val modifiers = setOfNotNull(
        InputModifier.Shift.takeIf { isShiftPressed }, InputModifier.Alt.takeIf { isAltPressed },
        InputModifier.Control.takeIf { isCtrlPressed }, InputModifier.Meta.takeIf { isMetaPressed },
    )
    val type = if (action == android.view.KeyEvent.ACTION_DOWN) KeyEvent.Type.Down else KeyEvent.Type.Up
    return KeyEvent(type, key, modifiers, null)
}
