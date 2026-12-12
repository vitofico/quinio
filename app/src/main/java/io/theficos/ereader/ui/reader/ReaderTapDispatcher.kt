package io.theficos.ereader.ui.reader

import android.content.Context
import android.os.SystemClock
import android.view.GestureDetector
import android.view.MotionEvent
import android.widget.FrameLayout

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

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) observeCurrentGesture = !selectionModeEnabled
        if (!selectionModeEnabled && observeCurrentGesture) gesture.onTouchEvent(ev)
        if (ev.actionMasked == MotionEvent.ACTION_CANCEL) observeCurrentGesture = false
        return super.dispatchTouchEvent(ev)
    }
}
