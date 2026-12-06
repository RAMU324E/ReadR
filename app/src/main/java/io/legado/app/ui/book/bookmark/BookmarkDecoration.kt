package io.legado.app.ui.book.bookmark

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiStyleHelper
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.utils.dpToPx
import io.legado.app.utils.spToPx
import splitties.init.appCtx
import kotlin.math.min

class BookmarkDecoration(val adapter: BookmarkAdapter) : RecyclerView.ItemDecoration() {

    private val isEInk = AppConfig.isEInkMode
    private val horizontalInset = (if (isEInk) 12 else 14).dpToPx()
    private val itemGap = 8.dpToPx()
    private val radius = (if (isEInk) 6f else 14f).dpToPx()
    private val headerLeft = 18f.dpToPx()
    private val headerHeight = 36f.dpToPx()

    private val cardColor = UiStyleHelper.cardSurfaceColor(appCtx.backgroundColor)
    private val strokeColor = UiStyleHelper.hairlineColor(cardColor)

    private val headerPaint = Paint().apply {
        color = appCtx.backgroundColor
    }
    private val cardFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = cardColor
    }
    private val cardStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = (if (isEInk) 1f else 0.75f).dpToPx().coerceAtLeast(1f)
        color = strokeColor
    }
    private val textPaint = TextPaint().apply {
        textSize = 13f.spToPx()
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        color = appCtx.accentColor
        isAntiAlias = true
    }
    private val textRect = Rect()
    private val cardRect = RectF()

    override fun onDraw(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        val count = parent.childCount
        for (i in 0 until count) {
            val view = parent.getChildAt(i)
            val position = parent.getChildLayoutPosition(view)
            val left = view.left.toFloat()
            val top = view.top.toFloat()
            val right = view.right.toFloat()
            val bottom = view.bottom.toFloat()
            if (right > left && bottom > top) {
                cardRect.set(left, top, right, bottom)
                c.drawRoundRect(cardRect, radius, radius, cardFillPaint)
                c.drawRoundRect(cardRect, radius, radius, cardStrokePaint)
            }
            val isHeader = adapter.isItemHeader(position)
            if (isHeader) {
                c.drawRect(
                    0f,
                    view.top - headerHeight,
                    parent.width.toFloat(),
                    view.top.toFloat(),
                    headerPaint
                )
                val headerText = adapter.getHeaderText(position)
                textPaint.getTextBounds(headerText, 0, headerText.length, textRect)
                c.drawText(
                    headerText,
                    headerLeft,
                    (view.top - headerHeight) + headerHeight / 2f + textRect.height() / 2f,
                    textPaint
                )
            }
        }
    }

    override fun onDrawOver(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        val lm = parent.layoutManager as? LinearLayoutManager ?: return
        val position = lm.findFirstVisibleItemPosition()
        if (position == RecyclerView.NO_POSITION) return
        val view = parent.findViewHolderForAdapterPosition(position)?.itemView ?: return
        val isHeader = adapter.isItemHeader(position + 1)
        val headerText = adapter.getHeaderText(position)
        if (isHeader) {
            val bottom = min(headerHeight.toInt(), view.bottom)
            c.drawRect(
                0f,
                view.top - headerHeight,
                parent.width.toFloat(),
                bottom.toFloat(),
                headerPaint
            )
            textPaint.getTextBounds(headerText, 0, headerText.length, textRect)
            c.drawText(
                headerText,
                headerLeft,
                headerHeight / 2f + textRect.height() / 2f - (headerHeight - bottom),
                textPaint
            )
        } else {
            c.drawRect(
                0f,
                0f,
                parent.width.toFloat(),
                headerHeight,
                headerPaint
            )
            textPaint.getTextBounds(headerText, 0, headerText.length, textRect)
            c.drawText(
                headerText,
                headerLeft,
                headerHeight / 2f + textRect.height() / 2f,
                textPaint
            )
        }
    }

    override fun getItemOffsets(
        outRect: Rect,
        view: View,
        parent: RecyclerView,
        state: RecyclerView.State
    ) {
        val position = parent.getChildLayoutPosition(view)
        outRect.left = horizontalInset
        outRect.right = horizontalInset
        outRect.top = if (adapter.isItemHeader(position)) headerHeight.toInt() else 0
        outRect.bottom = itemGap
    }
}
