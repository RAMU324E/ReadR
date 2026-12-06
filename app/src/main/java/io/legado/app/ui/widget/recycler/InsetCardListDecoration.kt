package io.legado.app.ui.widget.recycler

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiStyleHelper
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.utils.dpToPx

/**
 * Zero-allocation rounded card ItemDecoration for secondary management lists.
 * Keeps 120Hz scrolling smooth while unifying list surfaces with ReadR's card language.
 */
class InsetCardListDecoration(
    context: Context,
    horizontalInsetDp: Int = 14,
    itemGapDp: Int = 8,
    radiusDp: Float = 14f
) : RecyclerView.ItemDecoration() {

    private val isEInk = AppConfig.isEInkMode
    private val horizontalInset = (if (isEInk) 12 else horizontalInsetDp).dpToPx()
    private val itemGap = (if (isEInk) 6 else itemGapDp).dpToPx()
    private val topEdge = 8.dpToPx()
    private val bottomEdge = 12.dpToPx()
    private val radius = (if (isEInk) 6f else radiusDp).dpToPx()

    private val cardColor = UiStyleHelper.cardSurfaceColor(context.backgroundColor)
    private val strokeColor = UiStyleHelper.hairlineColor(cardColor)

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = cardColor
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = (if (isEInk) 1f else 0.75f).dpToPx().coerceAtLeast(1f)
        color = strokeColor
    }
    private val rect = RectF()

    override fun getItemOffsets(
        outRect: Rect,
        view: View,
        parent: RecyclerView,
        state: RecyclerView.State
    ) {
        val pos = parent.getChildAdapterPosition(view)
        val count = state.itemCount
        outRect.left = horizontalInset
        outRect.right = horizontalInset
        outRect.top = if (pos == 0) topEdge else 0
        outRect.bottom = if (pos == count - 1) bottomEdge else itemGap
    }

    override fun onDraw(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        val childCount = parent.childCount
        for (i in 0 until childCount) {
            val child = parent.getChildAt(i)
            val left = child.left.toFloat()
            val top = child.top.toFloat() + child.translationY
            val right = child.right.toFloat()
            val bottom = child.bottom.toFloat() + child.translationY
            if (right > left && bottom > top) {
                rect.set(left, top, right, bottom)
                c.drawRoundRect(rect, radius, radius, fillPaint)
                c.drawRoundRect(rect, radius, radius, strokePaint)
            }
        }
    }
}
