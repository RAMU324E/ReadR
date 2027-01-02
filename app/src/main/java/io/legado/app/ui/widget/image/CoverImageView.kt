package io.legado.app.ui.widget.image

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import androidx.appcompat.widget.AppCompatImageView
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.DecodeFormat
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.RequestOptions
import com.bumptech.glide.request.target.Target
import io.legado.app.constant.AppPattern
import io.legado.app.help.config.AppConfig
import io.legado.app.help.glide.ImageLoader
import io.legado.app.help.glide.OkHttpModelLoader
import io.legado.app.model.BookCover
import io.legado.app.utils.dpToPx
import io.legado.app.utils.isAbsUrl
import io.legado.app.utils.isContentScheme
import io.legado.app.utils.isDataUrl
import java.io.File
import kotlin.math.abs

/**
 * 封面
 */
@Suppress("unused")
class CoverImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : AppCompatImageView(context, attrs) {
    private val cornerRadiusPx: Float = 8.dpToPx().toFloat()
    private var viewWidth: Float = 0f
    private var viewHeight: Float = 0f
    private var defaultCover = true
    var bitmapPath: String? = null
        private set
    private var lastLoadedPath: String? = null
    private var lastLoadedStamp: Long = -1L
    private var name: String? = null
    private var author: String? = null
    private var formatTag: String = "BOOK"

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val spinePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.75f.dpToPx().coerceAtLeast(1f)
    }
    private val rulePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderRect = RectF()

    private val tagPaint by lazy {
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            letterSpacing = 0.14f
        }
    }
    private val namePaint by lazy {
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("serif", Typeface.BOLD)
        }
    }
    private val authorPaint by lazy {
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }
    }

    private var cachedLayoutDirty = true
    private var cachedWidth = 0f
    private var cachedHeight = 0f
    private var cachedEInk = false
    private var cachedPalette: CoverPalette? = null
    private var cachedTitleLayout: StaticLayout? = null
    private var cachedAuthorText: String? = null
    private var cachedPadStart = 0f
    private var cachedTagTop = 0f
    private var cachedTitleTop = 0f
    private var cachedRuleY = 0f
    private var cachedRuleW = 0f
    private var cachedRuleH = 1.5f.dpToPx()
    private var cachedAuthorY = 0f

    init {
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, cornerRadiusPx)
            }
        }
        clipToOutline = true
        // Avoid per-item dynamic elevation shadows inside scrolling RecyclerViews;
        // crisp hairline border + subtle spine highlight provide depth at zero GPU shadow cost.
        elevation = 0f
    }

    override fun setLayoutParams(params: ViewGroup.LayoutParams?) {
        if (params != null) {
            val width = params.width
            if (width >= 0) {
                params.height = width * 7 / 5
            } else {
                params.height = ViewGroup.LayoutParams.WRAP_CONTENT
            }
        }
        super.setLayoutParams(params)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val measuredWidth = MeasureSpec.getSize(widthMeasureSpec)
        val measuredHeight = measuredWidth * 7 / 5
        super.onMeasure(
            widthMeasureSpec,
            MeasureSpec.makeMeasureSpec(measuredHeight, MeasureSpec.EXACTLY)
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val newW = width.toFloat()
        val newH = height.toFloat()
        if (newW == viewWidth && newH == viewHeight && spinePaint.shader != null) {
            return
        }
        viewWidth = newW
        viewHeight = newH
        cachedLayoutDirty = true
        val halfStroke = borderPaint.strokeWidth / 2f
        borderRect.set(halfStroke, halfStroke, viewWidth - halfStroke, viewHeight - halfStroke)
        val spineWidth = (viewWidth * 0.085f).coerceIn(5.dpToPx().toFloat(), 10.dpToPx().toFloat())
        spinePaint.shader = LinearGradient(
            0f, 0f, spineWidth, 0f,
            intArrayOf(
                Color.argb(44, 0, 0, 0),
                Color.argb(48, 255, 255, 255),
                Color.argb(14, 0, 0, 0),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.36f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        if (defaultCover && !isInEditMode && !name.isNullOrBlank() && BookCover.drawBookName) {
            drawEditorialHardcover(canvas)
        } else {
            super.onDraw(canvas)
        }
        if (!AppConfig.isEInkMode && viewWidth > 0f && viewHeight > 0f) {
            // Subtle Apple Books spine crease and 0.75dp inner hairline border
            canvas.drawRect(0f, 0f, viewWidth * 0.1f, viewHeight, spinePaint)
            borderPaint.color = Color.argb(26, 28, 25, 22)
            canvas.drawRoundRect(borderRect, cornerRadiusPx, cornerRadiusPx, borderPaint)
        }
    }

    private fun ensureHardcoverCache(title: String) {
        val isEInk = AppConfig.isEInkMode
        if (!cachedLayoutDirty && cachedWidth == viewWidth && cachedHeight == viewHeight && cachedEInk == isEInk) {
            return
        }
        cachedLayoutDirty = false
        cachedWidth = viewWidth
        cachedHeight = viewHeight
        cachedEInk = isEInk

        val palette = PALETTES[abs(title.hashCode()) % PALETTES.size]
        cachedPalette = palette
        bgPaint.shader = if (isEInk) {
            null
        } else {
            LinearGradient(
                0f, 0f, viewWidth * 0.85f, viewHeight,
                palette.topBg, palette.bottomBg,
                Shader.TileMode.CLAMP
            )
        }
        bgPaint.color = if (isEInk) Color.WHITE else palette.topBg

        val padStart = (viewWidth * 0.135f).coerceAtLeast(8.dpToPx().toFloat())
        val padEnd = (viewWidth * 0.11f).coerceAtLeast(7.dpToPx().toFloat())
        val contentWidth = (viewWidth - padStart - padEnd).toInt().coerceAtLeast(1)
        cachedPadStart = padStart
        cachedTagTop = viewHeight * 0.135f

        tagPaint.textSize = (viewWidth * 0.088f).coerceIn(7.5f.dpToPx(), 11f.dpToPx())
        tagPaint.color = if (isEInk) Color.DKGRAY else palette.tagColor

        namePaint.textSize = (viewWidth * 0.145f).coerceIn(10f.dpToPx(), 18f.dpToPx())
        namePaint.color = if (isEInk) Color.BLACK else palette.inkColor
        val titleLayout = buildStaticLayout(title, namePaint, contentWidth, 3)
        cachedTitleLayout = titleLayout
        cachedTitleTop = viewHeight * 0.25f

        cachedRuleY = (cachedTitleTop + titleLayout.height + viewHeight * 0.055f)
            .coerceAtMost(viewHeight * 0.74f)
        rulePaint.color = if (isEInk) Color.BLACK else palette.accentRule
        cachedRuleW = (viewWidth * 0.22f).coerceAtLeast(14.dpToPx().toFloat())

        val auth = author
        if (BookCover.drawBookAuthor && !auth.isNullOrBlank()) {
            authorPaint.textSize = (viewWidth * 0.095f).coerceIn(8f.dpToPx(), 12f.dpToPx())
            authorPaint.color = if (isEInk) Color.DKGRAY else palette.tagColor
            cachedAuthorText = TextUtils.ellipsize(
                auth, authorPaint, contentWidth.toFloat(), TextUtils.TruncateAt.END
            ).toString()
            cachedAuthorY = viewHeight * 0.89f
        } else {
            cachedAuthorText = null
        }
    }

    private fun drawEditorialHardcover(canvas: Canvas) {
        val title = name ?: return
        if (viewWidth <= 0f || viewHeight <= 0f) return
        ensureHardcoverCache(title)

        canvas.drawRect(0f, 0f, viewWidth, viewHeight, bgPaint)
        canvas.drawText(formatTag, cachedPadStart, cachedTagTop, tagPaint)

        cachedTitleLayout?.let { titleLayout ->
            canvas.save()
            canvas.translate(cachedPadStart, cachedTitleTop)
            titleLayout.draw(canvas)
            canvas.restore()
        }

        canvas.drawRoundRect(
            cachedPadStart,
            cachedRuleY,
            cachedPadStart + cachedRuleW,
            cachedRuleY + cachedRuleH,
            cachedRuleH,
            cachedRuleH,
            rulePaint
        )

        cachedAuthorText?.let { authText ->
            canvas.drawText(authText, cachedPadStart, cachedAuthorY, authorPaint)
        }
    }

    @Suppress("DEPRECATION")
    private fun buildStaticLayout(
        text: CharSequence,
        paint: TextPaint,
        width: Int,
        maxLines: Int
    ): StaticLayout {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(2f.dpToPx(), 1.12f)
                .setMaxLines(maxLines)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build()
        } else {
            StaticLayout(text, paint, width, Layout.Alignment.ALIGN_NORMAL, 1.12f, 2f.dpToPx(), false)
        }
    }

    private data class CoverPalette(
        val topBg: Int,
        val bottomBg: Int,
        val inkColor: Int,
        val tagColor: Int,
        val accentRule: Int
    )

    companion object {
        private val PALETTES = arrayOf(
            CoverPalette(0xFFF0EAE0.toInt(), 0xFFE2D7C5.toInt(), 0xFF2B251F.toInt(), 0x802B251F.toInt(), 0xFFA84432.toInt()),
            CoverPalette(0xFFE4EBEF.toInt(), 0xFFD0DCE3.toInt(), 0xFF222B33.toInt(), 0x80222B33.toInt(), 0xFF4A6B82.toInt()),
            CoverPalette(0xFFE4ECE5.toInt(), 0xFFD0DDD1.toInt(), 0xFF243026.toInt(), 0x80243026.toInt(), 0xFF4F7258.toInt()),
            CoverPalette(0xFFF0E5E3.toInt(), 0xFFE2D1CE.toInt(), 0xFF332423.toInt(), 0x80332423.toInt(), 0xFF945550.toInt()),
            CoverPalette(0xFFF2EDE2.toInt(), 0xFFE5DCC9.toInt(), 0xFF2D2922.toInt(), 0x802D2922.toInt(), 0xFF8C724A.toInt()),
            CoverPalette(0xFFEBE8E4.toInt(), 0xFFDCD7D0.toInt(), 0xFF262523.toInt(), 0x80262523.toInt(), 0xFF6E675F.toInt())
        )
    }

    private val glideListener by lazy {
        object : RequestListener<Drawable> {

            override fun onLoadFailed(
                e: GlideException?,
                model: Any?,
                target: Target<Drawable>,
                isFirstResource: Boolean
            ): Boolean {
                defaultCover = true
                lastLoadedPath = null
                lastLoadedStamp = -1L
                return false
            }

            override fun onResourceReady(
                resource: Drawable,
                model: Any,
                target: Target<Drawable>?,
                dataSource: DataSource,
                isFirstResource: Boolean
            ): Boolean {
                defaultCover = false
                return false
            }

        }
    }

    private fun newDefaultDrawable(): Drawable {
        return BookCover.defaultDrawable.constantState?.newDrawable(resources)
            ?: BookCover.defaultDrawable
    }

    fun load(
        path: String? = null,
        name: String? = null,
        author: String? = null,
        loadOnlyWifi: Boolean = false,
        sourceOrigin: String? = null,
        fragment: Fragment? = null,
        lifecycle: Lifecycle? = null,
        onLoadFinish: (() -> Unit)? = null
    ) {
        this.bitmapPath = path
        val cleanName = name?.replace(AppPattern.bdRegex, "")?.trim()
        val cleanAuthor = author?.replace(AppPattern.bdRegex, "")?.trim()
        val nextTag = when {
            path?.contains(".epub", ignoreCase = true) == true -> "EPUB"
            sourceOrigin?.startsWith("loc_book") == true -> "LOCAL"
            else -> "READ"
        }
        if (this.name != cleanName || this.author != cleanAuthor || this.formatTag != nextTag) {
            this.name = cleanName
            this.author = cleanAuthor
            this.formatTag = nextTag
            cachedLayoutDirty = true
        }
        if (AppConfig.useDefaultCover || (path.isNullOrBlank() && BookCover.drawBookName && !cleanName.isNullOrBlank())) {
            lastLoadedPath = null
            lastLoadedStamp = -1L
            defaultCover = true
            com.bumptech.glide.Glide.with(context).clear(this)
            setImageDrawable(if (BookCover.drawBookName && !cleanName.isNullOrBlank()) null else newDefaultDrawable())
            invalidate()
            onLoadFinish?.invoke()
            return
        }
        val fileStamp = if (!path.isNullOrBlank() && !path.isAbsUrl() && !path.isDataUrl() && !path.isContentScheme()) {
            runCatching { File(path).let { it.lastModified() xor it.length() } }.getOrDefault(0L)
        } else 0L
        if (!path.isNullOrBlank() && path == lastLoadedPath && fileStamp == lastLoadedStamp && !defaultCover && drawable != null && onLoadFinish == null) {
            return
        }
        defaultCover = true
        lastLoadedPath = path
        lastLoadedStamp = fileStamp
        invalidate()
        var options = RequestOptions()
            .format(DecodeFormat.PREFER_RGB_565)
            .set(OkHttpModelLoader.loadOnlyWifiOption, loadOnlyWifi)
        if (sourceOrigin != null) {
            options = options.set(OkHttpModelLoader.sourceOriginOption, sourceOrigin)
        }
        var builder = if (fragment != null && lifecycle != null) {
            ImageLoader.load(fragment, lifecycle, path)
        } else {
            ImageLoader.load(context, path)//Glide自动识别http://,content://和file://
        }
        val defaultDrawable = newDefaultDrawable()
        builder = builder.apply(options)
            .placeholder(defaultDrawable)
            .error(defaultDrawable)
            .dontAnimate()
            .listener(glideListener)
        if (onLoadFinish != null) {
            builder = builder.addListener(object : RequestListener<Drawable> {
                override fun onLoadFailed(
                    e: GlideException?,
                    model: Any?,
                    target: Target<Drawable?>,
                    isFirstResource: Boolean
                ): Boolean {
                    onLoadFinish.invoke()
                    return false
                }

                override fun onResourceReady(
                    resource: Drawable,
                    model: Any,
                    target: Target<Drawable?>?,
                    dataSource: DataSource,
                    isFirstResource: Boolean
                ): Boolean {
                    onLoadFinish.invoke()
                    return false
                }
            })
        }
        builder
            .centerCrop()
            .into(this)
    }

}
