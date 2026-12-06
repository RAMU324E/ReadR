package io.legado.app.ui.widget

import android.content.Context
import android.graphics.PorterDuff
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.Menu
import android.widget.FrameLayout
import androidx.annotation.MenuRes
import androidx.annotation.StringRes
import androidx.appcompat.widget.PopupMenu
import io.legado.app.R
import io.legado.app.databinding.ViewSelectActionBarBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.TintHelper
import io.legado.app.lib.theme.UiStyleHelper
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.lib.theme.getPrimaryTextColor
import io.legado.app.lib.theme.getSecondaryDisabledTextColor
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.applyNavigationBarPadding
import io.legado.app.utils.visible


@Suppress("unused")
class SelectActionBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private val surfaceColor = UiStyleHelper.cardSurfaceColor(context.backgroundColor)
    private val bgIsLight = ColorUtils.isColorLight(surfaceColor)
    private val primaryTextColor = context.getPrimaryTextColor(bgIsLight)
    private val disabledColor = context.getSecondaryDisabledTextColor(bgIsLight)

    private var callBack: CallBack? = null
    private var selMenu: PopupMenu? = null
    private val binding = ViewSelectActionBarBinding
        .inflate(LayoutInflater.from(context), this, true)

    init {
        if (!isInEditMode) {
            setBackgroundColor(surfaceColor)
            elevation = 0f
            binding.vwTopDivider.setBackgroundColor(UiStyleHelper.hairlineColor(surfaceColor))
            val accent = context.accentColor
            binding.cbSelectedAll.setTextColor(primaryTextColor)
            TintHelper.setTint(binding.cbSelectedAll, accent, !bgIsLight)
            val secondaryBg = UiStyleHelper.tonalSurfaceColor(surfaceColor)
            binding.btnRevertSelection.background = UiStyleHelper.createRoundedCardDrawable(
                secondaryBg,
                17f,
                withStroke = AppConfig.isEInkMode
            )
            binding.btnRevertSelection.setTextColor(primaryTextColor)
            val primaryPillBg = if (AppConfig.isEInkMode) {
                surfaceColor
            } else {
                ColorUtils.withAlpha(accent, if (bgIsLight) 0.14f else 0.22f)
            }
            binding.btnSelectActionMain.background = UiStyleHelper.createRoundedCardDrawable(
                primaryPillBg,
                17f,
                withStroke = AppConfig.isEInkMode
            )
            binding.btnSelectActionMain.setTextColor(accent)
            binding.ivMenuMore.setColorFilter(disabledColor, PorterDuff.Mode.SRC_IN)
            binding.cbSelectedAll.setOnUserCheckedChangeListener { isChecked ->
                callBack?.selectAll(isChecked)
            }
            binding.btnRevertSelection.setOnClickListener {
                UiStyleHelper.performLightHaptic(it)
                callBack?.revertSelection()
            }
            binding.btnSelectActionMain.setOnClickListener {
                UiStyleHelper.performLightHaptic(it)
                callBack?.onClickSelectBarMainAction()
            }
            binding.ivMenuMore.setOnClickListener { selMenu?.show() }
            applyNavigationBarPadding(withInitialPadding = true)
            setMenuClickable(false)
        }
    }

    fun setMainActionText(text: String) = binding.run {
        btnSelectActionMain.text = text
        btnSelectActionMain.visible()
    }

    fun setMainActionText(@StringRes id: Int) = binding.run {
        btnSelectActionMain.setText(id)
        btnSelectActionMain.visible()
    }

    fun inflateMenu(@MenuRes resId: Int): Menu? {
        selMenu = PopupMenu(context, binding.ivMenuMore)
        selMenu?.inflate(resId)
        binding.ivMenuMore.visible()
        return selMenu?.menu
    }

    fun setCallBack(callBack: CallBack) {
        this.callBack = callBack
    }

    fun setOnMenuItemClickListener(listener: PopupMenu.OnMenuItemClickListener) {
        selMenu?.setOnMenuItemClickListener(listener)
    }

    fun upCountView(selectCount: Int, allCount: Int) = binding.run {
        if (selectCount == 0) {
            cbSelectedAll.isChecked = false
        } else {
            cbSelectedAll.isChecked = selectCount >= allCount
        }

        if (cbSelectedAll.isChecked) {
            cbSelectedAll.text = context.getString(
                R.string.select_cancel_count,
                selectCount,
                allCount
            )
        } else {
            cbSelectedAll.text = context.getString(
                R.string.select_all_count,
                selectCount,
                allCount
            )
        }
        setMenuClickable(selectCount > 0)
    }

    private fun setMenuClickable(isClickable: Boolean) = binding.run {
        val alpha = if (isClickable) 1f else 0.36f
        btnRevertSelection.isEnabled = isClickable
        btnRevertSelection.isClickable = isClickable
        btnRevertSelection.alpha = alpha
        btnSelectActionMain.isEnabled = isClickable
        btnSelectActionMain.isClickable = isClickable
        btnSelectActionMain.alpha = alpha
        if (isClickable) {
            ivMenuMore.setColorFilter(primaryTextColor, PorterDuff.Mode.SRC_IN)
        } else {
            ivMenuMore.setColorFilter(disabledColor, PorterDuff.Mode.SRC_IN)
        }
        ivMenuMore.isEnabled = isClickable
        ivMenuMore.isClickable = isClickable
    }

    interface CallBack {

        fun selectAll(selectAll: Boolean)

        fun revertSelection()

        fun onClickSelectBarMainAction() {}
    }
}
