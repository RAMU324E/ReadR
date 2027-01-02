package io.legado.app.ui.widget.text

import android.view.GestureDetector
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.animation.Interpolator
import android.widget.OverScroller
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Shared nested inertial-scroll touch helper for scrollable TextView subclasses.
 */
internal class NestedScrollTextHelper(private val view: TextView) {

    private var disallowIntercept = true
    private var scrollState = SCROLL_STATE_IDLE
    private var lastTouchY = 0
    var offsetHeight = 0
        private set

    private val touchSlop: Int
    private val minFlingVelocity: Int
    private val maxFlingVelocity: Int
    private val viewFling by lazy { ViewFling() }
    private val velocityTracker by lazy { VelocityTracker.obtain() }

    private val gestureDetector = GestureDetector(
        view.context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                disallowIntercept = true
                return super.onDown(e)
            }

            override fun onScroll(
                e1: MotionEvent?,
                e2: MotionEvent,
                distanceX: Float,
                distanceY: Float
            ): Boolean {
                val y = view.scrollY + distanceY
                if (y < 0 || y > offsetHeight) {
                    disallowIntercept = false
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                } else {
                    disallowIntercept = true
                }
                return true
            }
        }
    )

    init {
        val vc = ViewConfiguration.get(view.context)
        touchSlop = vc.scaledTouchSlop
        minFlingVelocity = vc.scaledMinimumFlingVelocity
        maxFlingVelocity = vc.scaledMaximumFlingVelocity
    }

    fun initOffsetHeight() {
        val layout = view.layout ?: return
        offsetHeight = layout.height + view.totalPaddingTop + view.totalPaddingBottom - view.measuredHeight
        if (offsetHeight <= 0) {
            view.scrollTo(0, 0)
        }
    }

    fun onDispatchTouchEvent(event: MotionEvent) {
        if (view.lineCount > view.maxLines) {
            gestureDetector.onTouchEvent(event)
        }
        velocityTracker.addMovement(event)
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                setScrollState(SCROLL_STATE_IDLE)
                lastTouchY = (event.y + 0.5f).toInt()
            }
            MotionEvent.ACTION_MOVE -> {
                val y = (event.y + 0.5f).toInt()
                val dy = lastTouchY - y
                if (scrollState != SCROLL_STATE_DRAGGING && abs(dy) > touchSlop) {
                    setScrollState(SCROLL_STATE_DRAGGING)
                }
                if (scrollState == SCROLL_STATE_DRAGGING) {
                    lastTouchY = y
                }
            }
            MotionEvent.ACTION_UP -> {
                velocityTracker.computeCurrentVelocity(1000, maxFlingVelocity.toFloat())
                val yVelocity = velocityTracker.yVelocity
                if (abs(yVelocity) > minFlingVelocity) {
                    viewFling.fling(-yVelocity.toInt())
                } else {
                    setScrollState(SCROLL_STATE_IDLE)
                }
                velocityTracker.clear()
            }
            MotionEvent.ACTION_CANCEL -> {
                velocityTracker.clear()
            }
        }
    }

    fun onAfterTouchEvent() {
        if (disallowIntercept && view.lineCount > view.maxLines) {
            view.parent?.requestDisallowInterceptTouchEvent(true)
        }
    }

    private fun setScrollState(state: Int) {
        if (state == scrollState) return
        scrollState = state
        if (state != SCROLL_STATE_SETTLING) {
            viewFling.stop()
        }
    }

    private inner class ViewFling : Runnable {

        private var lastFlingY = 0
        private val scroller = OverScroller(view.context, QUINTIC_INTERPOLATOR)
        private var eatRunOnAnimationRequest = false
        private var reSchedulePostAnimationCallback = false

        override fun run() {
            reSchedulePostAnimationCallback = false
            eatRunOnAnimationRequest = true
            if (scroller.computeScrollOffset()) {
                val y = scroller.currY
                val dy = y - lastFlingY
                lastFlingY = y
                if (dy < 0 && view.scrollY > 0) {
                    view.scrollBy(0, max(dy, -view.scrollY))
                } else if (dy > 0 && view.scrollY < offsetHeight) {
                    view.scrollBy(0, min(dy, offsetHeight - view.scrollY))
                }
                postOnAnimation()
            }
            eatRunOnAnimationRequest = false
            if (reSchedulePostAnimationCallback) {
                postOnAnimation()
            }
        }

        fun fling(velocityY: Int) {
            lastFlingY = 0
            setScrollState(SCROLL_STATE_SETTLING)
            scroller.fling(
                0,
                0,
                0,
                velocityY,
                Integer.MIN_VALUE,
                Integer.MAX_VALUE,
                Integer.MIN_VALUE,
                Integer.MAX_VALUE
            )
            postOnAnimation()
        }

        fun stop() {
            view.removeCallbacks(this)
            scroller.abortAnimation()
        }

        fun postOnAnimation() {
            if (eatRunOnAnimationRequest) {
                reSchedulePostAnimationCallback = true
            } else {
                view.removeCallbacks(this)
                view.postOnAnimation(this)
            }
        }
    }

    companion object {
        private const val SCROLL_STATE_IDLE = 0
        private const val SCROLL_STATE_DRAGGING = 1
        private const val SCROLL_STATE_SETTLING = 2

        private val QUINTIC_INTERPOLATOR = Interpolator {
            val t = it - 1.0f
            t * t * t * t * t + 1.0f
        }
    }
}
