package io.legado.app.lib.theme.view

import android.content.Context
import android.content.res.ColorStateList
import android.util.AttributeSet
import androidx.appcompat.content.res.AppCompatResources
import androidx.appcompat.widget.AppCompatSeekBar
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.accentColor
import io.legado.app.utils.applyTint

/**
 * @author Aidan Follestad (afollestad)
 */
class ThemeSeekBar(context: Context, attrs: AttributeSet) : AppCompatSeekBar(context, attrs) {

    init {
        if (!isInEditMode) {
            if (AppConfig.isEInkMode) {
                applyTint(context.accentColor)
            } else {
                progressDrawable = AppCompatResources.getDrawable(context, R.drawable.bg_seekbar_track_modern)
                thumb = AppCompatResources.getDrawable(context, R.drawable.bg_seekbar_thumb_modern)
                progressTintList = ColorStateList.valueOf(context.accentColor)
                thumbTintList = ColorStateList.valueOf(context.accentColor)
                splitTrack = false
            }
        }
    }
}
