package io.legado.app.ui.book.read.page.entities.column

import android.graphics.Canvas
import android.graphics.Rect
import androidx.annotation.Keep
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.lib.theme.ThemeStore
import io.legado.app.utils.ColorUtils
import io.legado.app.ui.book.read.page.ContentTextView
import io.legado.app.ui.book.read.page.entities.TextLine
import io.legado.app.ui.book.read.page.entities.TextLine.Companion.emptyTextLine
import io.legado.app.ui.book.read.page.provider.ChapterProvider

@Keep
data class RubyColumn(
    override var start: Float,
    override var end: Float,
    val ruby: String,
) : BaseColumn {

    override var textLine: TextLine = emptyTextLine

    @Transient
    private var cachedTextSize: Float = -1f

    @Transient
    private var cachedRubyWidth: Float = 0f

    @Transient
    private var cachedExactCenterX: Float = 0f

    override fun draw(view: ContentTextView, canvas: Canvas) {
        if (ruby.isBlank() || textLine.rubyTopPadding <= 0f) {
            return
        }
        val rubyPaint = if (textLine.isTitle) {
            ChapterProvider.titleRubyPaint
        } else {
            ChapterProvider.contentRubyPaint
        }
        val baseColor = if (textLine.isReadAloud) {
            ThemeStore.accentColor
        } else {
            ReadBookConfig.textColor
        }
        val textColor = if (!textLine.isReadAloud && AppConfig.rubySoftColor && !AppConfig.isEInkMode) {
            ColorUtils.withAlpha(baseColor, 0.74f)
        } else {
            baseColor
        }
        if (rubyPaint.color != textColor) {
            rubyPaint.color = textColor
        }
        val centerX = (start + end) / 2f
        val baseline = textLine.rubyTopPadding - rubyPaint.fontMetrics.descent
        val currentSize = rubyPaint.textSize
        if (cachedTextSize != currentSize) {
            cachedTextSize = currentSize
            cachedRubyWidth = rubyPaint.measureText(ruby)
            rubyPaint.getTextBounds(ruby, 0, ruby.length, TMP_RECT)
            cachedExactCenterX = TMP_RECT.exactCenterX()
        }
        val rubyWidth = cachedRubyWidth
        val maxWidth = end - start

        val scaleX = if (rubyWidth > 0f && maxWidth > 0f && rubyWidth > maxWidth) {
            (maxWidth / rubyWidth).coerceAtLeast(MIN_SCALE_X)
        } else {
            1f
        }
        val renderedWidth = rubyWidth * scaleX
        val leftBound = if (ChapterProvider.doublePage && !textLine.isLeftLine) {
            ChapterProvider.viewWidth / 2f + ChapterProvider.paddingLeft
        } else {
            ChapterProvider.paddingLeft.toFloat()
        }
        val rightBound = leftBound + ChapterProvider.visibleWidth
        val minCenter = leftBound + renderedWidth / 2f
        val maxCenter = (rightBound - renderedWidth / 2f).coerceAtLeast(minCenter)
        val drawCenterX = if (renderedWidth > maxWidth && rightBound > leftBound) {
            centerX.coerceIn(minCenter, maxCenter)
        } else {
            centerX
        }
        val drawX = drawCenterX - cachedExactCenterX
        if (scaleX < 1f) {
            canvas.save()
            canvas.scale(scaleX, 1f, drawCenterX, 0f)
            canvas.drawText(ruby, drawX, baseline, rubyPaint)
            canvas.restore()
        } else {
            canvas.drawText(ruby, drawX, baseline, rubyPaint)
        }
    }

    companion object {
        private const val MIN_SCALE_X = 0.72f
        private val TMP_RECT = Rect()
    }
}
