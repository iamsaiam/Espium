package com.aroet.espium.ui

import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import org.mozilla.geckoview.GeckoView
import kotlin.math.abs
import kotlin.math.roundToInt

/** Keeps Gecko's layout viewport stable while its visible viewport follows the toolbars. */
internal class BrowserChromeViewport {
    private var view: GeckoView? = null
    private var toolbarHeight = 0
    private var hiddenHeight = 0
    private var appliedHeight = -1
    private var appliedOffset = Int.MIN_VALUE

    val isFullyVisible: Boolean get() = hiddenHeight == 0

    fun attach(geckoView: GeckoView) {
        view = geckoView
        appliedHeight = -1
        appliedOffset = Int.MIN_VALUE
        applyGeometry()
    }

    fun detach(geckoView: GeckoView) {
        if (view === geckoView) view = null
    }

    fun update(height: Int, hidden: Int) {
        toolbarHeight = height.coerceAtLeast(0)
        hiddenHeight = hidden.coerceIn(0, toolbarHeight)
        applyGeometry()
    }

    private fun applyGeometry() {
        val target = view ?: return
        if (appliedHeight != toolbarHeight) {
            target.setDynamicToolbarMaxHeight(toolbarHeight)
            appliedHeight = toolbarHeight
        }
        val offset = -hiddenHeight
        if (appliedOffset != offset) {
            target.setVerticalClipping(offset)
            appliedOffset = offset
        }
    }
}

/**
 * Toolbars remain composed, measured and opaque. Only their positions change; the Gecko surface
 * never shrinks or grows as a toolbar hides. Reading animation state during placement also avoids
 * recomposing toolbar icons on every frame.
 */
@Composable
internal fun BrowserChromeLayout(
    barsVisible: Boolean,
    dynamicPage: Boolean,
    dynamicBottomBar: Boolean,
    viewport: BrowserChromeViewport,
    modifier: Modifier = Modifier,
    topBar: @Composable () -> Unit,
    content: @Composable () -> Unit,
    bottomBar: @Composable () -> Unit,
) {
    val visibility by animateFloatAsState(
        targetValue = if (barsVisible || !(dynamicPage || dynamicBottomBar)) 1f else 0f,
        animationSpec = tween(180, easing = LinearOutSlowInEasing),
        label = "Browser toolbar visibility",
    )
    Layout(
        modifier = modifier.clipToBounds(),
        content = {
            Box { topBar() }
            Box { content() }
            Box { bottomBar() }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val top = measurables[0].measure(Constraints(width, width, 0, height))
        val bottom = measurables[2].measure(Constraints(width, width, 0, height - top.height))
        val toolbarHeight = top.height + bottom.height
        val fraction = if (dynamicPage || dynamicBottomBar) visibility.coerceIn(0f, 1f) else 1f
        val topVisibleForMeasure = if (dynamicPage) (top.height * fraction).roundToInt() else top.height
        val bottomVisibleForMeasure = if (dynamicPage || dynamicBottomBar) (bottom.height * fraction).roundToInt() else bottom.height
        val pageHeight = if (dynamicPage) height else
            (height - topVisibleForMeasure - bottomVisibleForMeasure).coerceAtLeast(0)
        val page = measurables[1].measure(Constraints.fixed(width, pageHeight))

        layout(width, height) {
            val topVisible = topVisibleForMeasure
            val bottomVisible = bottomVisibleForMeasure
            // Derive clipping from the exact pixel positions, including the fully hidden endpoint.
            viewport.update(
                height = if (dynamicPage) toolbarHeight else 0,
                hidden = if (dynamicPage) toolbarHeight - topVisible - bottomVisible else 0,
            )
            page.placeRelative(0, topVisible, zIndex = 0f)
            top.placeRelative(0, topVisible - top.height, zIndex = 1f)
            bottom.placeRelative(0, height - bottomVisible, zIndex = 1f)
        }
    }
}

/** Observes genuine finger movement, independently of scroll events caused by viewport changes. */
internal class BrowserChromeGestureTracker(context: Context) {
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val directionThreshold = maxOf(touchSlop.toFloat(), 20f * context.resources.displayMetrics.density)
    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var accumulated = 0f
    private var axis = 0 // 0: undecided, 1: vertical, 2: horizontal/multitouch

    fun onTouch(event: MotionEvent, canHide: Boolean, scrollY: Int, setVisible: (Boolean) -> Unit) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX
                downY = event.rawY
                lastY = downY
                accumulated = 0f
                axis = 0
                if (scrollY <= 0) setVisible(true)
            }
            MotionEvent.ACTION_POINTER_DOWN -> { axis = 2; accumulated = 0f }
            MotionEvent.ACTION_MOVE -> {
                val y = event.rawY
                val delta = lastY - y
                lastY = y
                if (!canHide || event.pointerCount != 1 || axis == 2) return
                if (axis == 0) {
                    val dx = abs(event.rawX - downX)
                    val dy = abs(y - downY)
                    if (maxOf(dx, dy) <= touchSlop) return
                    axis = if (dy > dx) 1 else 2
                }
                if (axis != 1 || delta == 0f) return
                accumulated = if (accumulated == 0f || (accumulated > 0f) == (delta > 0f)) accumulated + delta else delta
                if (accumulated >= directionThreshold && scrollY > 0) {
                    setVisible(false)
                    accumulated = 0f
                } else if (accumulated <= -directionThreshold) {
                    setVisible(true)
                    accumulated = 0f
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { axis = 2; accumulated = 0f }
        }
    }
}

/** A refresh gesture must start at the top; reaching the top mid-gesture must not take over a drag. */
internal class BrowserRefreshLayout(context: Context) : SwipeRefreshLayout(context) {
    var onPageTouch: (MotionEvent) -> Unit = {}
    var canStartRefresh: () -> Boolean = { false }
    var pageCanScrollUp: () -> Boolean = { true }
    private var refreshGestureAllowed = false
    private var downX = 0f
    private var downY = 0f
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    init {
        setOnChildScrollUpCallback { _, _ -> !refreshGestureAllowed || pageCanScrollUp() }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX
                downY = event.rawY
                refreshGestureAllowed = canStartRefresh()
            }
            MotionEvent.ACTION_MOVE -> {
                // Once a gesture scrolls the page downward, PTR must not steal its reversal.
                if (event.rawY < downY - touchSlop) refreshGestureAllowed = false
                val dx = abs(event.rawX - downX)
                if (dx > touchSlop && dx > abs(event.rawY - downY)) refreshGestureAllowed = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> refreshGestureAllowed = false
        }
        onPageTouch(event)
        return try {
            super.dispatchTouchEvent(event)
        } finally {
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                refreshGestureAllowed = false
            }
        }
    }
}
