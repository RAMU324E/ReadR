package io.legado.app.ui.book.read.page.entities.column

import android.graphics.Canvas
import android.os.Build
import androidx.annotation.Keep
import io.legado.app.help.PaintPool
import io.legado.app.ui.book.read.page.ContentTextView
import io.legado.app.ui.book.read.page.entities.TextLine
import io.legado.app.ui.book.read.page.entities.TextLine.Companion.emptyTextLine
import io.legado.app.ui.book.read.page.provider.ChapterProvider
import io.legado.app.ui.book.read.page.provider.TypographyStyleHelper
import io.legado.app.utils.dpToPx

/**
 * 文字列
 */
@Keep
data class TextColumn @JvmOverloads constructor(
    override var start: Float,
    override var end: Float,
    val charData: String,
    val footnoteLabel: String? = null,
    val footnoteContent: String? = null,
    val quoteKind: Byte = TypographyStyleHelper.QUOTE_NONE,
) : BaseColumn {

    override var textLine: TextLine = emptyTextLine

    var selected: Boolean = false
        set(value) {
            if (field != value) {
                textLine.invalidate()
            }
            field = value
        }
    var isSearchResult: Boolean = false
        set(value) {
            if (field != value) {
                textLine.invalidate()
                if (value) {
                    textLine.searchResultColumnCount++
                } else {
                    textLine.searchResultColumnCount--
                }
            }
            field = value
        }

    override fun draw(view: ContentTextView, canvas: Canvas) {
        val textPaint = if (textLine.isTitle) {
            ChapterProvider.titlePaint
        } else if (textLine.translationRole == io.readr.app.translate.model.TranslationModes.ROLE_SECONDARY) {
            ChapterProvider.subContentPaint
        } else {
            ChapterProvider.contentPaint
        }
        val colors = ChapterProvider.quoteColors
        val quoted = quoteKind != TypographyStyleHelper.QUOTE_NONE && !textLine.isTitle &&
            textLine.translationRole != io.readr.app.translate.model.TranslationModes.ROLE_SECONDARY &&
            footnoteContent == null && colors.enabled
        val textColor = when {
            textLine.isReadAloud || isSearchResult -> colors.accent
            footnoteContent != null && !colors.isEInkMode -> colors.accent
            textLine.translationRole == io.readr.app.translate.model.TranslationModes.ROLE_SECONDARY -> colors.softText
            quoted -> ChapterProvider.resolveQuoteColor(quoteKind)
            else -> colors.text
        }
        val y = textLine.lineBase - textLine.lineTop
        if (footnoteContent != null) {
            val paint = PaintPool.obtain()
            try {
                paint.set(textPaint)
                paint.color = textColor
                paint.textSize = textPaint.textSize * 0.82f
                val lineTextHeight = if (textLine.isTitle) {
                    ChapterProvider.titlePaintTextHeight
                } else {
                    ChapterProvider.contentPaintTextHeight
                }
                val superY = (y - lineTextHeight * 0.14f).coerceAtLeast(-paint.ascent())
                val glyphWidth = paint.measureText(charData)
                val colWidth = (end - start).coerceAtLeast(0f)
                val baseX = if (colWidth > glyphWidth) start + (colWidth - glyphWidth) * 0.5f else start
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                    val letterSpacingHalf = paint.letterSpacing * paint.textSize * 0.5f
                    canvas.drawText(charData, baseX + letterSpacingHalf, superY, paint)
                } else {
                    canvas.drawText(charData, baseX, superY, paint)
                }
                paint.strokeWidth = 1f.dpToPx().coerceAtLeast(1f)
                if (!colors.isEInkMode) {
                    paint.alpha = (paint.alpha * 0.65f).toInt().coerceIn(80, 255)
                }
                val underlineY = (y + 1f.dpToPx()).coerceAtMost(textLine.height - 0.5f.dpToPx())
                canvas.drawLine(start, underlineY, end, underlineY, paint)
            } finally {
                PaintPool.recycle(paint)
            }
        } else {
            val fakeBold = quoted && TextLine.useQuoteBold(textPaint)
            val x = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                start + textPaint.letterSpacing * textPaint.textSize * 0.5f
            } else {
                start
            }
            if (fakeBold || textPaint.color != textColor) {
                val paint = PaintPool.obtain()
                try {
                    paint.set(textPaint)
                    paint.color = textColor
                    if (fakeBold) paint.isFakeBoldText = true
                    canvas.drawText(charData, x, y, paint)
                } finally {
                    PaintPool.recycle(paint)
                }
            } else {
                canvas.drawText(charData, x, y, textPaint)
            }
        }
        if (selected) {
            canvas.drawRect(start, 0f, end, textLine.height, view.selectedPaint)
        }
    }

}
