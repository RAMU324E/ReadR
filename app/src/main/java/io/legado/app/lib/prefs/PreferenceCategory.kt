package io.legado.app.lib.prefs

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceViewHolder
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.utils.ColorUtils


class PreferenceCategory(context: Context, attrs: AttributeSet) :
    PreferenceCategory(context, attrs) {

    init {
        isPersistent = true
        layoutResource = R.layout.view_preference_category
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val view = holder.findViewById(R.id.preference_title)
        if (view is TextView) {  //  && !view.isInEditMode
            view.text = title
            if (view.isInEditMode) return
            if (AppConfig.isEInkMode) {
                view.setTextColor(context.accentColor)
            } else {
                val isLight = ColorUtils.isColorLight(context.backgroundColor)
                val muted = if (isLight) 0xFF78756F.toInt() else 0xFF8E8E93.toInt()
                view.setTextColor(muted)
            }
            view.isVisible = !title.isNullOrEmpty()

            val da = holder.findViewById(R.id.preference_divider_above)
            if (da is View) {
                da.isVisible = false
            }
            val db = holder.findViewById(R.id.preference_divider_below)
            if (db is View) {
                db.isVisible = false
            }
        }
    }

}
