package io.legado.app.lib.theme

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils as AndroidColorUtils
import io.legado.app.help.config.AppConfig
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.dpToPx

/**
 * Shared Apple Books warm-minimalist surface, border, sheet, and motion helpers.
 * Dynamically adapts to light/dark/custom themes and degrades cleanly for E-Ink mode.
 */
object UiStyleHelper {

    val easeOutInterpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    val easeInInterpolator = PathInterpolator(0.4f, 0f, 1f, 1f)

    /**
     * Elevated card surface relative to the page canvas color.
     * Light canvas (#F4F2EC) -> pure white card (#FFFFFF);
     * Dark canvas (#121214) -> slightly lifted charcoal (#1C1C1E).
     */
    @ColorInt
    fun cardSurfaceColor(@ColorInt canvasColor: Int): Int {
        if (AppConfig.isEInkMode) return Color.WHITE
        val opaque = ColorUtils.withAlpha(canvasColor, 1f)
        return if (ColorUtils.isColorLight(opaque)) {
            AndroidColorUtils.blendARGB(opaque, Color.WHITE, 0.88f)
        } else {
            AndroidColorUtils.blendARGB(opaque, Color.WHITE, 0.06f)
        }
    }

    /**
     * Subtle tonal chip / pill / section header surface inside a container.
     */
    @ColorInt
    fun tonalSurfaceColor(@ColorInt containerColor: Int): Int {
        if (AppConfig.isEInkMode) return Color.WHITE
        val opaque = ColorUtils.withAlpha(containerColor, 1f)
        return if (ColorUtils.isColorLight(opaque)) {
            AndroidColorUtils.blendARGB(opaque, Color.BLACK, 0.055f)
        } else {
            AndroidColorUtils.blendARGB(opaque, Color.WHITE, 0.09f)
        }
    }

    /**
     * Ultra-subtle 0.5dp-1dp hairline divider / stroke color.
     */
    @ColorInt
    fun hairlineColor(@ColorInt surfaceColor: Int): Int {
        if (AppConfig.isEInkMode) return Color.BLACK
        val opaque = ColorUtils.withAlpha(surfaceColor, 1f)
        return if (ColorUtils.isColorLight(opaque)) {
            Color.argb(20, 28, 25, 22)
        } else {
            Color.argb(26, 255, 255, 255)
        }
    }

    /**
     * Creates a bottom-sheet drawable with rounded top corners (24dp) and zero opaque corner bleed.
     */
    fun createTopRoundedSheetDrawable(
        @ColorInt fillColor: Int,
        radiusDp: Float = 24f,
        withTopStroke: Boolean = true
    ): Drawable {
        val r = radiusDp.dpToPx()
        val gd = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(fillColor)
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            if (withTopStroke) {
                setStroke(1, hairlineColor(fillColor))
            }
        }
        return gd
    }

    /**
     * Creates an all-around rounded floating panel / pill / card drawable.
     */
    fun createRoundedCardDrawable(
        @ColorInt fillColor: Int,
        radiusDp: Float = 20f,
        withStroke: Boolean = true
    ): Drawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(fillColor)
            cornerRadius = radiusDp.dpToPx()
            if (withStroke) {
                setStroke(1, hairlineColor(fillColor))
            }
        }
    }

    /**
     * Creates a seamless top bar background with a crisp 1px bottom hairline (no heavy Material 1 shadow).
     */
    fun createHairlineBottomBarDrawable(@ColorInt fillColor: Int): Drawable {
        val border = ColorDrawable(hairlineColor(fillColor))
        val fill = ColorDrawable(fillColor)
        return LayerDrawable(arrayOf(border, fill)).apply {
            setLayerInset(1, 0, 0, 0, 1)
        }
    }

    /**
     * Creates a seamless bottom bar background with a crisp 1px top hairline.
     */
    fun createHairlineTopBarDrawable(@ColorInt fillColor: Int): Drawable {
        val border = ColorDrawable(hairlineColor(fillColor))
        val fill = ColorDrawable(fillColor)
        return LayerDrawable(arrayOf(border, fill)).apply {
            setLayerInset(1, 0, 1, 0, 0)
        }
    }

    /**
     * Ensures a Dialog window has a completely transparent background so rounded sheets
     * NEVER show ugly black triangles or borders outside their corners, and seamlessly
     * aligns the system navigation bar color with the sheet surface.
     */
    fun applyZeroBorderSheetWindow(
        window: Window?,
        @ColorInt sheetColor: Int,
        dimAmount: Float = 0.22f
    ) {
        window ?: return
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.decorView.setPadding(0, 0, 0, 0)
        window.decorView.background = null
        val lp = window.attributes
        if (dimAmount > 0f && !AppConfig.isEInkMode) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            lp.dimAmount = dimAmount
        } else {
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            lp.dimAmount = 0f
        }
        window.attributes = lp
        @Suppress("DEPRECATION")
        runCatching {
            window.navigationBarColor = sheetColor
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                val isLight = ColorUtils.isColorLight(sheetColor)
                val decor = window.decorView
                var flags = decor.systemUiVisibility
                flags = if (isLight) {
                    flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                } else {
                    flags and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
                }
                decor.systemUiVisibility = flags
            }
        }
    }

    /**
     * Lightweight GPU-accelerated subtle spring press feedback (scale 0.97 on press, 1.0 on release).
     * Automatically skipped in E-Ink mode for crisp zero-ghosting refresh.
     */
    @SuppressLint("ClickableViewAccessibility")
    fun applyPressFeedback(view: View, pressedScale: Float = 0.97f) {
        if (AppConfig.isEInkMode) return
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate()
                        .scaleX(pressedScale)
                        .scaleY(pressedScale)
                        .setDuration(110L)
                        .setInterpolator(easeOutInterpolator)
                        .start()
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(170L)
                        .setInterpolator(easeOutInterpolator)
                        .start()
                }
            }
            false
        }
    }

    /**
     * Subtle physical click haptic feedback for tactile confirmations (skipped on E-Ink).
     */
    fun performLightHaptic(view: View?) {
        if (view == null || AppConfig.isEInkMode) return
        val flag = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
            HapticFeedbackConstants.TEXT_HANDLE_MOVE
        } else {
            HapticFeedbackConstants.CLOCK_TICK
        }
        view.performHapticFeedback(flag, HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING)
    }

    /**
     * Creates a circular paper-color swatch dot with a crisp selection ring.
     */
    fun createColorDotDrawable(
        @ColorInt fillColor: Int,
        selected: Boolean,
        @ColorInt accentColor: Int,
        @ColorInt borderColor: Int
    ): Drawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fillColor)
            val strokePx = if (selected) 2.2f.dpToPx().toInt().coerceAtLeast(2) else 1f.dpToPx().toInt().coerceAtLeast(1)
            setStroke(strokePx, if (selected) accentColor else borderColor)
        }
    }

    /**
     * Creates a sleek rounded pill drag-handle view for bottom sheets.
     */
    fun createDragHandleView(context: Context, @ColorInt sheetColor: Int): View {
        val isLight = ColorUtils.isColorLight(sheetColor)
        val handleColor = if (isLight) Color.argb(46, 28, 25, 22) else Color.argb(66, 255, 255, 255)
        return View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 3.dpToPx().toFloat()
                setColor(handleColor)
            }
        }
    }

    /**
     * Creates a full-width touchable top drag bar (28dp hit target) containing the visual pill handle.
     * Dragging downward tracks the finger 1:1 and dismisses smoothly past threshold or downward fling;
     * releasing early springs back smoothly. E-Ink mode skips animation for zero ghosting.
     */
    @SuppressLint("ClickableViewAccessibility")
    fun createDraggableHandleBar(
        context: Context,
        @ColorInt sheetColor: Int,
        sheetView: View,
        windowProvider: () -> Window? = { null },
        onDismiss: () -> Unit
    ): View {
        val bar = FrameLayout(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                28.dpToPx()
            )
            isClickable = true
            val pill = createDragHandleView(context, sheetColor)
            addView(
                pill,
                FrameLayout.LayoutParams(36.dpToPx(), 4.dpToPx(), Gravity.CENTER)
            )
        }
        val minDragDismissPx = 64.dpToPx().toFloat()
        val flingVelocityPx = 650f
        var startRawY = 0f
        var prevRawY = 0f
        var prevTimeMs = 0L
        var velocityY = 0f
        var lastDy = 0f
        var dismissed = false

        bar.setOnTouchListener { v, event ->
            if (dismissed) return@setOnTouchListener true
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    sheetView.animate().cancel()
                    startRawY = event.rawY
                    prevRawY = event.rawY
                    prevTimeMs = event.eventTime
                    velocityY = 0f
                    lastDy = 0f
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val now = event.eventTime
                    val dt = now - prevTimeMs
                    if (dt > 0L) {
                        val instantV = (event.rawY - prevRawY) * 1000f / dt
                        velocityY = velocityY * 0.4f + instantV * 0.6f
                        prevRawY = event.rawY
                        prevTimeMs = now
                    }
                    val dy = (event.rawY - startRawY).coerceAtLeast(0f)
                    lastDy = dy
                    if (!AppConfig.isEInkMode) {
                        sheetView.translationY = dy
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    val sheetHeight = sheetView.height.takeIf { it > 0 }?.toFloat() ?: 320.dpToPx().toFloat()
                    val threshold = minOf(sheetHeight * 0.25f, minDragDismissPx)
                    val shouldDismiss = event.actionMasked == MotionEvent.ACTION_UP &&
                        (lastDy >= threshold || (lastDy > 18.dpToPx() && velocityY >= flingVelocityPx))

                    if (shouldDismiss) {
                        dismissed = true
                        performLightHaptic(v)
                        if (AppConfig.isEInkMode) {
                            onDismiss()
                        } else {
                            sheetView.animate()
                                .translationY(sheetHeight)
                                .alpha(0f)
                                .setDuration(150L)
                                .setInterpolator(easeInInterpolator)
                                .withEndAction {
                                    windowProvider()?.setWindowAnimations(0)
                                    onDismiss()
                                }
                                .start()
                        }
                    } else if (!AppConfig.isEInkMode && sheetView.translationY > 0f) {
                        sheetView.animate()
                            .translationY(0f)
                            .setDuration(175L)
                            .setInterpolator(easeOutInterpolator)
                            .start()
                    }
                    true
                }

                else -> false
            }
        }
        return bar
    }
}
