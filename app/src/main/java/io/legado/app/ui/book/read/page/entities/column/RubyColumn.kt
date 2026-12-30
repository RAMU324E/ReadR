package io.legado.app.ui.book.read.page.entities.column

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import androidx.annotation.Keep
import androidx.core.graphics.withScale
import io.legado.app.help.PaintPool
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.lib.theme.ThemeStore
import io.legado.app.ui.book.read.page.ContentTextView
import io.legado.app.ui.book.read.page.entities.TextLine
import io.legado.app.ui.book.read.page.entities.TextLine.Companion.emptyTextLine
import io.legado.app.ui.book.read.page.provider.ChapterProvider
import io.legado.app.ui.book.read.page.provider.RubyLayoutHelper
import io.legado.app.ui.book.read.page.provider.TypographyStyleHelper
import io.legado.app.utils.ColorUtils

@Keep
data class RubyColumn @JvmOverloads constructor(
    override var start: Float,
    override var end: Float,
    val ruby: String,
    val quoteKind: Byte = TypographyStyleHelper.QUOTE_NONE,
) : BaseColumn {

    override var textLine: TextLine = emptyTextLine

    @Transient
    private var cachedTextSize: Float = -1f

    @Transient
    private var cachedTypeface: Typeface? = null

    @Transient
    private var cachedLetterSpacing: Float = Float.NaN

    @Transient
    private var cachedRubyWidth: Float = 0f

    @Transient
    private var cachedExactCenterX: Float = 0f

    @Transient
    private var resolvedTextSize: Float = -1f

    @Transient
    private var resolvedTypeface: Typeface? = null

    @Transient
    private var resolvedLetterSpacing: Float = Float.NaN

    @Transient
    private var resolvedLeftBound: Float = Float.NaN

    @Transient
    private var resolvedRightBound: Float = Float.NaN

    @Transient
    private var resolvedLineRubyCount: Int = -1

    @Transient
    private var resolvedStart: Float = Float.NaN

    @Transient
    private var resolvedEnd: Float = Float.NaN

    @Transient
    private var resolvedCenterX: Float = 0f

    @Transient
    private var resolvedScaleX: Float = 1f

    internal fun ensureMetrics(rubyPaint: Paint): Float {
        val currentSize = rubyPaint.textSize
        val currentTypeface = rubyPaint.typeface
        val currentLetterSpacing = rubyPaint.letterSpacing
        if (cachedTextSize != currentSize
            || cachedTypeface != currentTypeface
            || cachedLetterSpacing != currentLetterSpacing
        ) {
            cachedTextSize = currentSize
            cachedTypeface = currentTypeface
            cachedLetterSpacing = currentLetterSpacing
            cachedRubyWidth = rubyPaint.measureText(ruby)
            val rect = TMP_RECT.get()!!
            rubyPaint.getTextBounds(ruby, 0, ruby.length, rect)
            cachedExactCenterX = rect.exactCenterX()
        }
        return cachedRubyWidth
    }

    private fun isLayoutCacheValid(
        textSize: Float,
        typeface: Typeface?,
        letterSpacing: Float,
        leftBound: Float,
        rightBound: Float,
        lineRubyCount: Int,
    ): Boolean {
        return resolvedLineRubyCount == lineRubyCount
            && resolvedTextSize == textSize
            && resolvedTypeface == typeface
            && resolvedLetterSpacing == letterSpacing
            && resolvedLeftBound == leftBound
            && resolvedRightBound == rightBound
            && resolvedStart == start
            && resolvedEnd == end
    }

    private fun applyResolvedLayout(
        textSize: Float,
        typeface: Typeface?,
        letterSpacing: Float,
        leftBound: Float,
        rightBound: Float,
        lineRubyCount: Int,
        centerX: Float,
        scaleX: Float,
    ) {
        resolvedTextSize = textSize
        resolvedTypeface = typeface
        resolvedLetterSpacing = letterSpacing
        resolvedLeftBound = leftBound
        resolvedRightBound = rightBound
        resolvedLineRubyCount = lineRubyCount
        resolvedStart = start
        resolvedEnd = end
        resolvedCenterX = centerX
        resolvedScaleX = scaleX
    }

    private fun computeSingleLayout(
        rubyWidth: Float,
        leftBound: Float,
        rightBound: Float,
        textSize: Float,
        typeface: Typeface?,
        letterSpacing: Float,
        lineRubyCount: Int,
    ) {
        val maxWidth = end - start
        val scale = if (rubyWidth > 0f && maxWidth > 0f && rubyWidth > maxWidth) {
            (maxWidth / rubyWidth).coerceAtLeast(MIN_SCALE_X)
        } else {
            1f
        }
        val renderedWidth = rubyWidth * scale
        val centerX = (start + end) / 2f
        val drawCenter = if (renderedWidth > maxWidth && rightBound > leftBound) {
            val minCenter = leftBound + renderedWidth / 2f
            val maxCenter = (rightBound - renderedWidth / 2f).coerceAtLeast(minCenter)
            centerX.coerceIn(minCenter, maxCenter)
        } else {
            centerX
        }
        applyResolvedLayout(
            textSize = textSize,
            typeface = typeface,
            letterSpacing = letterSpacing,
            leftBound = leftBound,
            rightBound = rightBound,
            lineRubyCount = lineRubyCount,
            centerX = drawCenter,
            scaleX = scale
        )
    }

    override fun draw(view: ContentTextView, canvas: Canvas) {
        if (ruby.isBlank() || textLine.rubyTopPadding <= 0f) {
            return
        }
        val rubyPaint = if (textLine.isTitle) {
            ChapterProvider.titleRubyPaint
        } else {
            ChapterProvider.contentRubyPaint
        }
        val soft = AppConfig.rubySoftColor && !AppConfig.isEInkMode
        val textColor = when {
            textLine.isReadAloud -> ThemeStore.accentColor
            quoteKind != TypographyStyleHelper.QUOTE_NONE && !AppConfig.isEInkMode &&
                AppConfig.quoteHighlightEnable -> ChapterProvider.resolveQuoteColor(quoteKind, softRuby = soft)
            soft -> ColorUtils.withAlpha(ReadBookConfig.textColor, 0.74f)
            else -> ReadBookConfig.textColor
        }
        val baseline = textLine.rubyTopPadding - rubyPaint.fontMetrics.descent
        val rubyWidth = ensureMetrics(rubyPaint)
        val currentSize = rubyPaint.textSize
        val currentTypeface = rubyPaint.typeface
        val currentLetterSpacing = rubyPaint.letterSpacing
        val leftBound = if (ChapterProvider.doublePage && !textLine.isLeftLine) {
            ChapterProvider.viewWidth / 2f + ChapterProvider.paddingLeft
        } else {
            ChapterProvider.paddingLeft.toFloat()
        }
        val rightBound = leftBound + ChapterProvider.visibleWidth

        val lineRubies = textLine.rubyColumns
        val lineRubyCount = lineRubies.size
        if (!isLayoutCacheValid(
                currentSize,
                currentTypeface,
                currentLetterSpacing,
                leftBound,
                rightBound,
                lineRubyCount
            )
        ) {
            if (lineRubyCount > 1) {
                val slots = ArrayList<RubyLayoutHelper.RubyDrawSlot>(lineRubyCount)
                for (i in 0 until lineRubyCount) {
                    val col = lineRubies[i]
                    slots.add(
                        RubyLayoutHelper.RubyDrawSlot(
                            baseStart = col.start,
                            baseEnd = col.end,
                            rubyWidth = col.ensureMetrics(rubyPaint)
                        )
                    )
                }
                val resolvedList = RubyLayoutHelper.resolveLineRubyPositions(
                    slots = slots,
                    leftBound = leftBound,
                    rightBound = rightBound,
                    minScaleX = MIN_SCALE_X
                )
                for (i in 0 until lineRubyCount) {
                    val item = resolvedList[i]
                    lineRubies[i].applyResolvedLayout(
                        textSize = currentSize,
                        typeface = currentTypeface,
                        letterSpacing = currentLetterSpacing,
                        leftBound = leftBound,
                        rightBound = rightBound,
                        lineRubyCount = lineRubyCount,
                        centerX = item.centerX,
                        scaleX = item.scaleX
                    )
                }
                if (!isLayoutCacheValid(
                        currentSize,
                        currentTypeface,
                        currentLetterSpacing,
                        leftBound,
                        rightBound,
                        lineRubyCount
                    )
                ) {
                    computeSingleLayout(
                        rubyWidth,
                        leftBound,
                        rightBound,
                        currentSize,
                        currentTypeface,
                        currentLetterSpacing,
                        lineRubyCount
                    )
                }
            } else {
                computeSingleLayout(
                    rubyWidth,
                    leftBound,
                    rightBound,
                    currentSize,
                    currentTypeface,
                    currentLetterSpacing,
                    lineRubyCount
                )
            }
        }

        val drawCenterX = resolvedCenterX
        val scaleX = resolvedScaleX
        val drawX = drawCenterX - cachedExactCenterX
        val paint = PaintPool.obtain()
        try {
            paint.set(rubyPaint)
            paint.color = textColor
            if (scaleX < 1f) {
                canvas.withScale(scaleX, 1f, drawCenterX, 0f) {
                    drawText(ruby, drawX, baseline, paint)
                }
            } else {
                canvas.drawText(ruby, drawX, baseline, paint)
            }
        } finally {
            PaintPool.recycle(paint)
        }
    }

    companion object {
        private const val MIN_SCALE_X = 0.72f
        private val TMP_RECT = object : ThreadLocal<Rect>() {
            override fun initialValue(): Rect = Rect()
        }
    }
}
