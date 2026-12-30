package io.legado.app.ui.book.read.config

import android.content.DialogInterface
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources
import androidx.appcompat.widget.SwitchCompat
import androidx.appcompat.widget.TooltipCompat
import androidx.core.os.ConfigurationCompat
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.lib.theme.UiStyleHelper
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.lib.theme.getPrimaryTextColor
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.book.read.page.provider.ChapterProvider
import io.legado.app.ui.book.read.page.provider.TypographyStyleHelper
import io.legado.app.ui.config.ConfigActivity
import io.legado.app.ui.config.ConfigTag
import io.legado.app.ui.config.QuoteStyleDialog
import io.legado.app.ui.config.colorSwatch
import io.legado.app.ui.config.contrastInk
import io.legado.app.ui.config.notifyTypographyChanged
import io.legado.app.ui.config.quotePresets
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.applyNavigationBarPadding
import io.legado.app.utils.applyTint
import io.legado.app.utils.dpToPx
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.startActivity

class TypographyQuickDialog : BaseDialogFragment(0) {

    private val reader get() = activity as? ReadBookActivity

    override fun onStart() {
        super.onStart()
        dialog?.window?.apply {
            UiStyleHelper.applyZeroBorderSheetWindow(this, requireContext().bottomBackground, 0.08f)
            setGravity(Gravity.BOTTOM)
            if (!AppConfig.isEInkMode) setWindowAnimations(R.style.AppleSheetWindowAnimation)
            setLayout(MATCH_PARENT, WRAP_CONTENT)
        }
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        reader?.let { it.bottomDialog-- }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = LinearLayout(requireContext()).apply { orientation = LinearLayout.VERTICAL }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        reader?.let { it.bottomDialog++ }
        val ctx = requireContext()
        val sheet = view as LinearLayout
        val surface = ctx.bottomBackground
        val eink = AppConfig.isEInkMode
        val ink = if (eink) Color.BLACK else contrastInk(
            surface, ctx.getPrimaryTextColor(ColorUtils.isColorLight(surface))
        )
        val accent = if (eink) Color.BLACK else contrastInk(surface, ctx.accentColor, 3.0)
        val zh = ConfigurationCompat.getLocales(resources.configuration)[0]?.language == "zh"
        if (eink) sheet.setBackgroundResource(R.drawable.bg_eink_border_top)
        else sheet.background = UiStyleHelper.createTopRoundedSheetDrawable(surface, 24f)
        sheet.applyNavigationBarPadding(withInitialPadding = true)
        sheet.addView(UiStyleHelper.createDraggableHandleBar(
            ctx, surface, sheet, windowProvider = { dialog?.window }
        ) { dismissAllowingStateLoss() }, MATCH_PARENT, 28.dpToPx())

        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(14.dpToPx(), 0, 14.dpToPx(), 4.dpToPx())
        }
        sheet.addView(ScrollView(ctx).apply { addView(content) })
        fun row() = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
        fun weighted(weight: Float = 1f) = LinearLayout.LayoutParams(0, WRAP_CONTENT, weight)
        fun chip(label: String, description: String) = TextView(ctx).apply {
            text = label
            contentDescription = description
            TooltipCompat.setTooltipText(this, description)
            textSize = 13f
            gravity = Gravity.CENTER
            styleReaderPill(surface, android.R.attr.state_selected)
            setPadding(2.dpToPx(), 8.dpToPx(), 2.dpToPx(), 8.dpToPx())
            layoutParams = weighted().apply { setMargins(2.dpToPx(), 3.dpToPx(), 2.dpToPx(), 3.dpToPx()) }
        }

        val switch = SwitchCompat(ctx).apply {
            setText(R.string.quote_highlight_title)
            setTextColor(ink)
            textSize = 13f
            switchPadding = 6.dpToPx()
            isChecked = AppConfig.quoteHighlightEnable
            if (eink) {
                applyTint(Color.BLACK)
            } else {
                trackDrawable = AppCompatResources.getDrawable(ctx, R.drawable.bg_switch_track_modern)
                thumbDrawable = AppCompatResources.getDrawable(ctx, R.drawable.bg_switch_thumb_modern)
                val off = if (ColorUtils.isColorLight(surface)) Color.argb(46, 28, 25, 22)
                    else Color.argb(56, 255, 250, 240)
                trackTintList = ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(ctx.accentColor, off)
                )
                thumbTintList = ColorStateList.valueOf(0xFFFCFBF8.toInt())
            }
        }
        val firstRow = row()
        firstRow.addView(switch, weighted(4.3f).apply { marginEnd = 10.dpToPx() })
        val dots = quotePresets.mapValues { (key, title) ->
            FrameLayout(ctx).apply {
                val swatch = TextView(ctx).apply {
                    if (key == TypographyStyleHelper.PRESET_CUSTOM) text = "•••"
                    textSize = 9f
                    gravity = Gravity.CENTER
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                addView(swatch, FrameLayout.LayoutParams(24.dpToPx(), 24.dpToPx(), Gravity.CENTER))
                contentDescription = getString(title)
                TooltipCompat.setTooltipText(this, contentDescription)
                firstRow.addView(this, LinearLayout.LayoutParams(0, 44.dpToPx(), 1f))
            }
        }
        content.addView(firstRow)

        val toggles = row()
        fun toggle(title: Int, label: String, checked: Boolean, save: (Boolean) -> Unit): View {
            val button = chip(label, getString(title))
            button.isSelected = checked
            button.setOnClickListener {
                it.isSelected = !it.isSelected
                save(it.isSelected)
                notifyTypographyChanged()
            }
            toggles.addView(button)
            return button
        }
        val bold = toggle(R.string.quote_bold_title, if (zh) getString(R.string.quote_bold_title) else "Bold",
            AppConfig.quoteBoldEnable) { AppConfig.quoteBoldEnable = it }
        val inner = toggle(R.string.quote_inner_distinct_title, if (zh) "区分『』" else "Inner 『』",
            AppConfig.quoteInnerDistinct) { AppConfig.quoteInnerDistinct = it }
        toggle(R.string.pangu_spacing_title, if (zh) "中英留白" else "CJK gap",
            AppConfig.panguSpacingEnable) { AppConfig.panguSpacingEnable = it }
        content.addView(toggles)

        fun refreshQuotes() {
            val paper = ChapterProvider.effectiveQuoteBackgroundColor()
            val enabled = AppConfig.quoteHighlightEnable
            for (control in dots.values + listOf(bold, inner)) {
                control.isEnabled = enabled
                control.alpha = if (enabled) 1f else 0.4f
            }
            dots.forEach { (key, dot) ->
                val color = TypographyStyleHelper.resolveQuoteColor(
                    paper, ReadBookConfig.textColor, ctx.accentColor, key,
                    AppConfig.quoteCustomColorLight, AppConfig.quoteCustomColorDark
                )
                dot.isSelected = key == AppConfig.quoteColorPreset
                val swatch = dot.getChildAt(0) as TextView
                swatch.background = colorSwatch(color, dot.isSelected, surface, accent)
                swatch.setTextColor(contrastInk(color, Color.WHITE))
            }
        }
        switch.setOnCheckedChangeListener { _, checked ->
            AppConfig.quoteHighlightEnable = checked
            refreshQuotes()
            notifyTypographyChanged()
        }
        dots.forEach { (key, dot) ->
            dot.setOnClickListener {
                if (key == TypographyStyleHelper.PRESET_CUSTOM) {
                    showDialogFragment<QuoteStyleDialog> {
                        putBoolean(QuoteStyleDialog.ARG_CUSTOM, true)
                    }
                } else {
                    AppConfig.quoteColorPreset = key
                    refreshQuotes()
                    notifyTypographyChanged()
                }
            }
        }
        childFragmentManager.setFragmentResultListener(QuoteStyleDialog.RESULT, viewLifecycleOwner) { _, _ ->
            refreshQuotes()
        }
        refreshQuotes()

        fun segments(
            title: Int,
            labels: List<String>,
            titlesId: Int,
            valuesId: Int,
            selected: String,
            save: (String) -> Unit
        ) = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(ctx).apply {
                setText(title)
                setTextColor(ink)
                textSize = 12f
                setPadding(3.dpToPx(), 6.dpToPx(), 0, 1.dpToPx())
            })
            val titles = resources.getStringArray(titlesId)
            val values = resources.getStringArray(valuesId)
            val options = row()
            val buttons = labels.mapIndexed { i, label ->
                chip(label, titles[i]).apply {
                    isSelected = values[i] == selected
                    options.addView(this)
                }
            }
            buttons.forEachIndexed { i, button ->
                button.setOnClickListener {
                    if (!it.isSelected) {
                        buttons.forEach { option -> option.isSelected = option == button }
                        save(values[i])
                        notifyTypographyChanged()
                    }
                }
            }
            addView(options)
        }

        val decor = row()
        decor.addView(segments(
            R.string.title_decor_title,
            if (zh) listOf("无", "细线", "竖标") else listOf("None", "Line", "Bar"),
            R.array.title_decor_titles, R.array.title_decor_values, AppConfig.titleDecorStyle
        ) { AppConfig.titleDecorStyle = it }, weighted())
        decor.addView(View(ctx), 8.dpToPx(), 1)
        decor.addView(segments(
            R.string.scene_divider_title,
            if (zh) listOf("原文", "细线", "星标") else listOf("Keep", "Line", "Stars"),
            R.array.scene_divider_titles, R.array.scene_divider_values, AppConfig.sceneDividerStyle
        ) { AppConfig.sceneDividerStyle = it }, weighted())
        content.addView(decor)
        content.addView(TextView(ctx).apply {
            text = getString(R.string.typography_more_settings) + " ›"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(if (eink) ink else contrastInk(surface, ctx.accentColor))
            setPadding(0, 12.dpToPx(), 0, 12.dpToPx())
            setOnClickListener {
                dismissAllowingStateLoss()
                startActivity<ConfigActivity> { putExtra("configTag", ConfigTag.TYPOGRAPHY_CONFIG) }
            }
        })
    }
}
