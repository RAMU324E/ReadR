package io.legado.app.ui.book.read.page.entities

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Paint.FontMetrics
import android.os.Build
import androidx.annotation.Keep
import io.legado.app.help.PaintPool
import io.legado.app.help.book.isImage
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.lib.theme.ThemeStore
import io.legado.app.model.ReadBook
import io.legado.app.ui.book.read.page.ContentTextView
import io.legado.app.ui.book.read.page.entities.TextPage.Companion.emptyTextPage
import io.legado.app.ui.book.read.page.entities.column.BaseColumn
import io.legado.app.ui.book.read.page.entities.column.RubyColumn
import io.legado.app.ui.book.read.page.entities.column.TextColumn
import io.legado.app.ui.book.read.page.provider.ChapterProvider
import io.legado.app.ui.book.read.page.provider.TypographyStyleHelper
import io.readr.app.translate.model.TranslationModes
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.canvasrecorder.CanvasRecorderFactory
import io.legado.app.utils.canvasrecorder.recordIfNeededThenDraw
import io.legado.app.utils.dpToPx
import io.legado.app.utils.spToPx

/**
 * 行信息
 */
@Keep
@Suppress("unused", "MemberVisibilityCanBePrivate")
data class TextLine(
    override var text: String = "",
    override var readAloudText: String = "",
    override var readAloudSpeakToDisplayMap: IntArray = intArrayOf(0),
    override var readAloudDisplayToSpeakMap: IntArray = intArrayOf(0),
    private val textColumns: ArrayList<BaseColumn> = arrayListOf(),
    private val rubyColumnsList: ArrayList<RubyColumn> = arrayListOf(),
    var lineTop: Float = 0f,
    var lineBase: Float = 0f,
    var lineBottom: Float = 0f,
    var indentWidth: Float = 0f,
    override var paragraphNum: Int = 0,
    var chapterPosition: Int = 0,
    var pagePosition: Int = 0,
    val isTitle: Boolean = false,
    override var isParagraphEnd: Boolean = false,
    var isImage: Boolean = false,
    var startX: Float = 0f,
    var indentSize: Int = 0,
    var rubyTopPadding: Float = 0f,
    var extraLetterSpacing: Float = 0f,
    var extraLetterSpacingOffsetX: Float = 0f,
    var wordSpacing: Float = 0f,
    var exceed: Boolean = false,
    var onlyTextColumn: Boolean = true,
    var quoteLineKind: Byte = TypographyStyleHelper.QUOTE_NONE,
    var hasPanguSpacing: Boolean = false,
    var isSceneDivider: Boolean = false,
    var isTitleFirstLine: Boolean = false,
    var isTitleLastLine: Boolean = false,
    var isTitleCentered: Boolean = false,
    var translationRole: Byte = TranslationModes.ROLE_NORMAL,
    override var speakRole: Byte = TranslationModes.SPEAK_ORIGINAL,
) : ReadAloudLine {

    val columns: List<BaseColumn> get() = textColumns
    val rubyColumns: List<RubyColumn> get() = rubyColumnsList
    val charSize: Int get() = text.length
    val lineStart: Float get() = textColumns.firstOrNull()?.start ?: 0f
    val lineEnd: Float get() = textColumns.lastOrNull()?.end ?: 0f
    val chapterIndices: IntRange get() = chapterPosition..chapterPosition + charSize
    val height: Float inline get() = lineBottom - lineTop
    internal var titleBarHeight = 0f
    val canvasRecorder = CanvasRecorderFactory.create()
    var searchResultColumnCount = 0
    var isReadAloud: Boolean = false
        set(value) {
            if (field != value) {
                invalidate()
            }
            if (value) {
                textPage.hasReadAloudSpan = true
            }
            field = value
        }
    var textPage: TextPage = emptyTextPage
    var isLeftLine = true

    fun addColumn(column: BaseColumn) {
        if (column !is TextColumn) {
            onlyTextColumn = false
        }
        column.textLine = this
        textColumns.add(column)
    }

    fun addRubyColumn(column: RubyColumn) {
        column.textLine = this
        rubyColumnsList.add(column)
    }

    fun getColumn(index: Int): BaseColumn {
        return textColumns.getOrElse(index) {
            textColumns.last()
        }
    }

    fun getColumnReverseAt(index: Int, offset: Int = 0): BaseColumn {
        return textColumns[textColumns.lastIndex - offset - index]
    }

    fun upTopBottom(durY: Float, textHeight: Float, fontMetrics: FontMetrics) {
        lineTop = ChapterProvider.paddingTop + durY
        lineBottom = lineTop + textHeight
        lineBase = lineBottom - fontMetrics.descent
    }

    fun isTouch(x: Float, y: Float, relativeOffset: Float): Boolean {
        return y > lineTop + relativeOffset
                && y < lineBottom + relativeOffset
                && x >= lineStart
                && x <= lineEnd
    }

    fun isTouchY(y: Float, relativeOffset: Float): Boolean {
        return y > lineTop + relativeOffset
                && y < lineBottom + relativeOffset
    }

    fun isVisible(relativeOffset: Float): Boolean {
        val top = lineTop + relativeOffset
        val bottom = lineBottom + relativeOffset
        val width = bottom - top
        val visibleTop = ChapterProvider.paddingTop
        val visibleBottom = ChapterProvider.visibleBottom
        val visible = when {
            // 完全可视
            top >= visibleTop && bottom <= visibleBottom -> true
            top <= visibleTop && bottom >= visibleBottom -> true
            // 上方第一行部分可视
            top < visibleTop && bottom > visibleTop && bottom < visibleBottom -> {
                if (isImage) {
                    true
                } else {
                    val visibleRate = (bottom - visibleTop) / width
                    visibleRate > 0.6
                }
            }
            // 下方第一行部分可视
            top > visibleTop && top < visibleBottom && bottom > visibleBottom -> {
                if (isImage) {
                    true
                } else {
                    val visibleRate = (visibleBottom - top) / width
                    visibleRate > 0.6
                }
            }
            // 不可视
            else -> false
        }
        return visible
    }

    fun draw(view: ContentTextView, canvas: Canvas) {
        if (AppConfig.optimizeRender) {
            val recordHeight = if (titleBarHeight > 0f) {
                kotlin.math.ceil(maxOf(height, titleBarHeight)).toInt()
            } else height.toInt()
            canvasRecorder.recordIfNeededThenDraw(canvas, view.width, recordHeight) {
                drawTextLine(view, this)
            }
        } else {
            drawTextLine(view, canvas)
        }
    }

    private fun drawTextLine(view: ContentTextView, canvas: Canvas) {
        if (isSceneDivider) {
            val style = AppConfig.sceneDividerStyle
            if (style != TypographyStyleHelper.SCENE_DIVIDER_NONE) {
                drawSceneDivider(canvas, style)
                drawSelection(view, canvas)
                return
            }
        }
        if (checkFastDraw()) {
            fastDrawTextLine(view, canvas)
        } else {
            for (i in columns.indices) {
                columns[i].draw(view, canvas)
            }
            for (i in rubyColumnsList.indices) {
                rubyColumnsList[i].draw(view, canvas)
            }
        }

        // 墨水屏模式下的朗读和搜索下划线
        if (AppConfig.isEInkMode && (isReadAloud || searchResultColumnCount > 0)) {
            withPaint { paint ->
                paint.set(ChapterProvider.contentPaint)
                paint.strokeWidth = 1f.dpToPx()
                val lineY = height - 1.dpToPx()
                canvas.drawLine(lineStart + indentWidth, lineY, lineEnd, lineY, paint)
            }
        }

        if (ReadBookConfig.underline && !isImage && ReadBook.book?.isImage != true) {
            drawUnderline(canvas)
        }
        if (isTitle) {
            drawTitleDecoration(canvas, AppConfig.titleDecorStyle)
        }
    }

    @SuppressLint("NewApi")
    private fun fastDrawTextLine(view: ContentTextView, canvas: Canvas) {
        val textPaint = if (isTitle) {
            ChapterProvider.titlePaint
        } else if (translationRole == TranslationModes.ROLE_SECONDARY) {
            ChapterProvider.subContentPaint
        } else {
            ChapterProvider.contentPaint
        }
        withPaint { paint ->
            paint.set(textPaint)
            val quoted = !isTitle &&
                (quoteLineKind == TypographyStyleHelper.QUOTE_PRIMARY ||
                    quoteLineKind == TypographyStyleHelper.QUOTE_INNER) &&
                ChapterProvider.quoteColors.enabled
            paint.color = when {
                isReadAloud -> ThemeStore.accentColor
                translationRole == TranslationModes.ROLE_SECONDARY -> ChapterProvider.quoteColors.softText
                quoted -> ChapterProvider.resolveQuoteColor(quoteLineKind)
                else -> ReadBookConfig.textColor
            }
            if (quoted && useQuoteBold(paint)) {
                paint.isFakeBoldText = true
            }
            val letterSpacingHalf = paint.letterSpacing * paint.textSize * 0.5f
            if (extraLetterSpacing != 0f) {
                paint.letterSpacing += extraLetterSpacing
            }
            if (wordSpacing != 0f) {
                paint.wordSpacing = wordSpacing
            }
            val offsetX = if (atLeastApi35) letterSpacingHalf else extraLetterSpacingOffsetX
            canvas.drawText(text, indentSize, text.length, startX + offsetX, lineBase - lineTop, paint)
        }
        drawSelection(view, canvas)
    }

    private fun drawSelection(view: ContentTextView, canvas: Canvas) {
        for (i in columns.indices) {
            val column = columns[i] as? TextColumn ?: continue
            if (column.selected) {
                canvas.drawRect(column.start, 0f, column.end, height, view.selectedPaint)
            }
        }
    }

    private fun drawSceneDivider(canvas: Canvas, style: String) {
        val midX = (lineStart + lineEnd) * 0.5f
        val midY = height * 0.5f
        val stars = style == TypographyStyleHelper.SCENE_DIVIDER_STARS
        withPaint { paint ->
            paint.isAntiAlias = true
            paint.color = when {
                isReadAloud -> ThemeStore.accentColor
                AppConfig.isEInkMode -> Color.BLACK
                else -> ColorUtils.withAlpha(ReadBookConfig.textColor, if (stars) 0.55f else 0.32f)
            }
            if (stars) {
                paint.textAlign = Paint.Align.CENTER
                paint.textSize = 13f.spToPx()
                val naturalWidth = paint.measureText(DIVIDER_STARS)
                if (naturalWidth > 0f) paint.textScaleX = (lineEnd - lineStart) / naturalWidth
                val baseline = midY - (paint.ascent() + paint.descent()) * 0.5f
                canvas.drawText(DIVIDER_STARS, midX, baseline, paint)
            } else {
                paint.strokeCap = Paint.Cap.ROUND
                paint.strokeWidth = 1f.dpToPx()
                val inset = paint.strokeWidth * 0.5f
                canvas.drawLine(lineStart + inset, midY, lineEnd - inset, midY, paint)
                canvas.drawCircle(midX, midY, 2f.dpToPx(), paint)
            }
        }
    }

    private fun drawTitleDecoration(canvas: Canvas, style: String) {
        if (style == TypographyStyleHelper.TITLE_DECOR_NONE) return
        val bar = style == TypographyStyleHelper.TITLE_DECOR_BAR
        val centered = isTitleCentered
        if (!isTitleLastLine && (!bar || centered)) return
        withPaint { paint ->
            paint.isAntiAlias = true
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = if (bar) 3f.dpToPx() else 2f.dpToPx()
            val color = if (AppConfig.isEInkMode) ReadBookConfig.textColor else ThemeStore.accentColor
            paint.color = ColorUtils.withAlpha(color, if (bar) 0.82f else 0.78f)
            if (bar && !centered) {
                val pageOffset = if (ChapterProvider.doublePage && !isLeftLine) ChapterProvider.viewWidth / 2 else 0
                val inset = 3f.dpToPx()
                val halfW = paint.strokeWidth * 0.5f
                val x = pageOffset + ChapterProvider.paddingLeft + halfW
                val topY = if (isTitleFirstLine) inset else 0f
                val bottomY = if (isTitleLastLine) height - inset else titleBarHeight.takeIf { it > 0f } ?: height
                if (bottomY <= topY) return@withPaint
                if (isTitleFirstLine && isTitleLastLine) {
                    canvas.drawLine(x, topY, x, bottomY, paint)
                    return@withPaint
                }
                paint.style = Paint.Style.FILL
                canvas.drawRect(x - halfW, topY, x + halfW, bottomY, paint)
                if (isTitleFirstLine) {
                    canvas.drawArc(x - halfW, topY - halfW, x + halfW, topY + halfW, 180f, 180f, true, paint)
                }
                if (isTitleLastLine) {
                    canvas.drawArc(x - halfW, bottomY - halfW, x + halfW, bottomY + halfW, 0f, 180f, true, paint)
                }
            } else {
                val width = if (bar) 18f.dpToPx() else {
                    (lineEnd - lineStart).coerceIn(36f.dpToPx(), 44f.dpToPx())
                }
                val x = if (centered) (lineStart + lineEnd - width) * 0.5f else lineStart
                val y = height - if (bar) 2f.dpToPx() else 1.5f.dpToPx()
                canvas.drawLine(x, y, x + width, y, paint)
            }
        }
    }

    /**
     * 绘制下划线
     */
    private fun drawUnderline(canvas: Canvas) {
        val lineY = height - 1.dpToPx()
        canvas.drawLine(
            lineStart + indentWidth,
            lineY,
            lineEnd,
            lineY,
            ChapterProvider.contentPaint
        )
    }

    fun checkFastDraw(): Boolean {
        if (hasPanguSpacing || isSceneDivider || quoteLineKind == QUOTE_LINE_MIXED) {
            return false
        }
        if (!AppConfig.optimizeRender || exceed || !onlyTextColumn || rubyColumnsList.isNotEmpty() || textPage.isMsgPage) {
            return false
        }
        if (wordSpacing != 0f && (!atLeastApi26 || !wordSpacingWorking)) {
            return false
        }
        return searchResultColumnCount == 0
    }

    fun invalidate() {
        invalidateSelf()
        textPage.invalidate()
    }

    fun invalidateSelf() {
        canvasRecorder.invalidate()
    }

    fun recycleRecorder() {
        canvasRecorder.recycle()
    }

    @SuppressLint("NewApi")
    companion object {
        private const val DIVIDER_STARS = "·   ✦   ·"

        private inline fun <T> withPaint(draw: (Paint) -> T): T {
            val paint = PaintPool.obtain()
            try {
                return draw(paint)
            } finally {
                PaintPool.recycle(paint)
            }
        }

        internal fun sceneDividerWidth(style: String, visibleWidth: Int): Float {
            if (style != TypographyStyleHelper.SCENE_DIVIDER_STARS) {
                return minOf(visibleWidth * 0.34f, 120f.dpToPx())
            }
            return withPaint { paint ->
                paint.isAntiAlias = true
                paint.textSize = 13f.spToPx()
                minOf(visibleWidth.toFloat(), paint.measureText(DIVIDER_STARS))
            }
        }

        internal fun useQuoteBold(paint: Paint): Boolean =
            ChapterProvider.quoteColors.bold && !paint.isFakeBoldText && paint.typeface?.isBold != true

        const val QUOTE_LINE_MIXED: Byte = 3
        val emptyTextLine = TextLine()
        private val atLeastApi26 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
        private val atLeastApi35 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM
        private val wordSpacingWorking by lazy {
            // issue 3785 3846
            val paint = PaintPool.obtain()
            val text = "一二 三"
            try {
                val width1 = paint.measureText(text)
                paint.wordSpacing = 10f
                val width2 = paint.measureText(text)
                width2 - width1 == 10f
            } catch (e: NoSuchMethodError) {
                false
            } finally {
                PaintPool.recycle(paint)
            }
        }
    }

}
