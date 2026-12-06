package io.legado.app.lib.theme.view

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import androidx.core.view.ViewCompat
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.shape.CornerFamily
import com.google.android.material.shape.ShapeAppearanceModel
import io.legado.app.databinding.ViewNavigationBadgeBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.Selector
import io.legado.app.lib.theme.ThemeStore
import io.legado.app.lib.theme.UiStyleHelper
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.lib.theme.getSecondaryTextColor
import io.legado.app.ui.widget.text.BadgeView
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.dpToPx

class ThemeBottomNavigationVIew(context: Context, attrs: AttributeSet) :
    BottomNavigationView(context, attrs) {

    init {
        val bgColor = context.bottomBackground
        val accent = ThemeStore.accentColor(context)
        val textIsDark = ColorUtils.isColorLight(bgColor)
        val inactiveColor = context.getSecondaryTextColor(textIsDark)
        val colorStateList = Selector.colorBuild()
            .setDefaultColor(inactiveColor)
            .setSelectedColor(accent).create()
        itemIconTintList = colorStateList
        itemTextColor = colorStateList

        if (AppConfig.isEInkMode) {
            background = ColorDrawable(bgColor)
            elevation = 0f
            isItemHorizontalTranslationEnabled = false
            isItemActiveIndicatorEnabled = false
            itemBackground = ColorDrawable(Color.TRANSPARENT)
        } else {
            val pillRadius = 33f.dpToPx()
            background = UiStyleHelper.createRoundedCardDrawable(bgColor, 33f, withStroke = true)
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, pillRadius)
                }
            }
            clipToOutline = true
            elevation = 8f.dpToPx()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val shadowColor = if (textIsDark) {
                    Color.argb(48, 28, 22, 16)
                } else {
                    Color.argb(150, 0, 0, 0)
                }
                outlineAmbientShadowColor = shadowColor
                outlineSpotShadowColor = shadowColor
            }
            isItemActiveIndicatorEnabled = true
            itemActiveIndicatorColor = ColorStateList.valueOf(
                ColorUtils.withAlpha(accent, if (textIsDark) 0.13f else 0.18f)
            )
            itemActiveIndicatorWidth = 54.dpToPx()
            itemActiveIndicatorHeight = 28.dpToPx()
            itemActiveIndicatorShapeAppearance = ShapeAppearanceModel.builder()
                .setAllCorners(CornerFamily.ROUNDED, 14f.dpToPx())
                .build()
            itemRippleColor = ColorStateList.valueOf(ColorUtils.withAlpha(accent, 0.10f))
        }

        ViewCompat.setOnApplyWindowInsetsListener(this, null)
    }

    fun addBadgeView(index: Int): BadgeView {
        val menuView = getChildAt(0) as ViewGroup
        val itemView = menuView.getChildAt(index) as ViewGroup
        val badgeBinding = ViewNavigationBadgeBinding.inflate(LayoutInflater.from(context))
        itemView.addView(badgeBinding.root)
        return badgeBinding.viewBadge
    }

}
