package com.james.ytbrowser

import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.PanZoomController
import kotlin.math.abs

/**
 * GeckoView with a "pull down at the top of the page to go back" gesture.
 *
 * Swiping down is also how you scroll a page up, so the gesture only starts when the page is
 * already at the very top AND Gecko says the page itself didn't take the touch (so swiping inside
 * a comments panel, a carousel or a video player that handles its own gestures never triggers it).
 */
class SwipeBackGeckoView(context: Context) : GeckoView(context) {

    interface Listener {
        /** Gesture may start right now (e.g. false on Shorts, in full screen, or with no page to go back to). */
        fun swipeBackAllowed(): Boolean
        /** Pull distance as 0..1+ of the trigger distance; 0 means hide the indicator. */
        fun onSwipeBackProgress(progress: Float)
        /** Finger lifted past the trigger distance. */
        fun onSwipeBack()
    }

    var listener: Listener? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val triggerDistance = 140 * resources.displayMetrics.density   // 140dp pull to go back

    private var startX = 0f
    private var startY = 0f
    private var atTopAndUnhandled = false   // answered by Gecko for this touch
    private var detailKnown = false
    private var pulling = false
    private var abandoned = false

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = event.x
                startY = event.y
                pulling = false
                abandoned = false
                atTopAndUnhandled = false
                detailKnown = false
                // Send the touch to Gecko and ask what it did with it
                onTouchEventForDetailResult(event).accept { detail ->
                    detailKnown = true
                    if (detail == null) return@accept
                    val pageTookIt = detail.handledResult() == PanZoomController.INPUT_RESULT_HANDLED_CONTENT
                    val canScrollUp = (detail.scrollableDirections() and PanZoomController.SCROLLABLE_FLAG_TOP) != 0
                    atTopAndUnhandled = !pageTookIt && !canScrollUp
                }
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> abandon()   // second finger = pinch, not a swipe

            MotionEvent.ACTION_MOVE -> if (!abandoned) {
                val dy = event.y - startY
                val dx = event.x - startX
                if (!pulling && detailKnown) {   // wait for Gecko's answer before deciding
                    if (dy > touchSlop && dy > abs(dx) * 1.5f) {
                        if (atTopAndUnhandled && listener?.swipeBackAllowed() == true) pulling = true
                        else abandoned = true
                    } else if (abs(dx) > touchSlop || dy < -touchSlop) {
                        abandoned = true   // sideways or upward: not our gesture
                    }
                }
                if (pulling) listener?.onSwipeBackProgress((dy / triggerDistance).coerceAtLeast(0f))
            }

            MotionEvent.ACTION_UP -> {
                if (pulling) {
                    listener?.onSwipeBackProgress(0f)
                    if (event.y - startY >= triggerDistance) listener?.onSwipeBack()
                }
                pulling = false
            }

            MotionEvent.ACTION_CANCEL -> abandon()
        }
        return super.onTouchEvent(event)
    }

    private fun abandon() {
        if (pulling) listener?.onSwipeBackProgress(0f)
        pulling = false
        abandoned = true
    }
}
