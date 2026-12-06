package io.legado.app.ui.widget.text

import android.content.Context
import android.graphics.Color
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatTextView
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.*
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.dpToPx
import io.legado.app.utils.getCompatColor

@Suppress("unused")
open class StrokeTextView(context: Context, attrs: AttributeSet?) :
    AppCompatTextView(context, attrs) {

    private var radius = 10.dpToPx()
    private val isBottomBackground: Boolean

    init {
        val typedArray = context.obtainStyledAttributes(attrs, R.styleable.StrokeTextView)
        val xmlRadius = typedArray.getDimensionPixelOffset(R.styleable.StrokeTextView_radius, radius)
        radius = if (AppConfig.isEInkMode) xmlRadius else maxOf(xmlRadius, 10.dpToPx())
        isBottomBackground =
            typedArray.getBoolean(R.styleable.StrokeTextView_isBottomBackground, false)
        typedArray.recycle()
        upBackground()
    }

    fun setRadius(radius: Int) {
        this.radius = if (AppConfig.isEInkMode) radius.dpToPx() else maxOf(radius.dpToPx(), 10.dpToPx())
        upBackground()
    }

    private fun upBackground() {
        when {
            isInEditMode -> {
                background = Selector.shapeBuild()
                    .setCornerRadius(radius)
                    .setStrokeWidth(1.dpToPx())
                    .setDisabledStrokeColor(context.getCompatColor(R.color.md_grey_500))
                    .setDefaultStrokeColor(context.getCompatColor(R.color.secondaryText))
                    .setSelectedStrokeColor(context.getCompatColor(R.color.accent))
                    .setPressedBgColor(context.getCompatColor(R.color.transparent30))
                    .create()
                setTextColor(
                    Selector.colorBuild()
                        .setDefaultColor(context.getCompatColor(R.color.secondaryText))
                        .setSelectedColor(context.getCompatColor(R.color.accent))
                        .setDisabledColor(context.getCompatColor(R.color.md_grey_500))
                        .create()
                )
            }

            AppConfig.isEInkMode -> {
                val isLight = ColorUtils.isColorLight(context.bottomBackground)
                val primaryText = context.getPrimaryTextColor(isLight)
                background = Selector.shapeBuild()
                    .setCornerRadius(radius)
                    .setStrokeWidth(1.dpToPx())
                    .setDisabledStrokeColor(context.getCompatColor(R.color.md_grey_500))
                    .setDefaultStrokeColor(primaryText)
                    .setSelectedStrokeColor(context.accentColor)
                    .setPressedBgColor(context.getCompatColor(R.color.transparent30))
                    .create()
                setTextColor(
                    Selector.colorBuild()
                        .setDefaultColor(primaryText)
                        .setSelectedColor(context.accentColor)
                        .setDisabledColor(context.getCompatColor(R.color.md_grey_500))
                        .create()
                )
            }

            isBottomBackground -> {
                val surface = context.bottomBackground
                val isLight = ColorUtils.isColorLight(surface)
                val accent = context.accentColor
                val tonalFill = UiStyleHelper.tonalSurfaceColor(surface)
                val selectedFill = ColorUtils.withAlpha(accent, if (isLight) 0.14f else 0.20f)
                background = Selector.shapeBuild()
                    .setCornerRadius(radius)
                    .setStrokeWidth(1.dpToPx())
                    .setDefaultStrokeColor(Color.TRANSPARENT)
                    .setDisabledStrokeColor(Color.TRANSPARENT)
                    .setSelectedStrokeColor(ColorUtils.withAlpha(accent, 0.55f))
                    .setDefaultBgColor(tonalFill)
                    .setSelectedBgColor(selectedFill)
                    .setPressedBgColor(ColorUtils.withAlpha(accent, 0.18f))
                    .create()
                setTextColor(
                    Selector.colorBuild()
                        .setDefaultColor(context.getPrimaryTextColor(isLight))
                        .setSelectedColor(accent)
                        .setDisabledColor(context.getCompatColor(R.color.md_grey_500))
                        .create()
                )
            }

            else -> {
                val surface = context.backgroundColor
                val accent = ThemeStore.accentColor(context)
                val tonalFill = UiStyleHelper.tonalSurfaceColor(surface)
                val selectedFill = ColorUtils.withAlpha(accent, 0.15f)
                background = Selector.shapeBuild()
                    .setCornerRadius(radius)
                    .setStrokeWidth(1.dpToPx())
                    .setDefaultStrokeColor(Color.TRANSPARENT)
                    .setDisabledStrokeColor(Color.TRANSPARENT)
                    .setSelectedStrokeColor(ColorUtils.withAlpha(accent, 0.55f))
                    .setDefaultBgColor(tonalFill)
                    .setSelectedBgColor(selectedFill)
                    .setPressedBgColor(ColorUtils.withAlpha(accent, 0.18f))
                    .create()
                setTextColor(
                    Selector.colorBuild()
                        .setDefaultColor(ThemeStore.textColorPrimary(context))
                        .setSelectedColor(accent)
                        .setDisabledColor(context.getCompatColor(R.color.md_grey_500))
                        .create()
                )
            }
        }
    }
}
