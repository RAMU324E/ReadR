package io.legado.app.ui.config

import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils as AndroidColorUtils
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import androidx.preference.Preference
import io.legado.app.R
import io.legado.app.constant.EventBus
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.lib.prefs.fragment.PreferenceFragment
import io.legado.app.lib.theme.UiStyleHelper
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.lib.theme.primaryColor
import io.legado.app.ui.book.read.page.provider.ChapterProvider
import io.legado.app.ui.book.read.page.provider.TypographyStyleHelper
import io.legado.app.ui.widget.number.NumberPickerDialog
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.dpToPx
import io.legado.app.utils.postEvent
import io.legado.app.utils.setEdgeEffectColor
import io.legado.app.utils.showDialogFragment
import java.util.Locale

class TypographyConfigFragment : PreferenceFragment(),
    SharedPreferences.OnSharedPreferenceChangeListener {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.pref_config_typography)
        updateSummaries()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        activity?.setTitle(R.string.typography_setting)
        listView.setEdgeEffectColor(primaryColor)
    }

    override fun onResume() {
        super.onResume()
        preferenceManager.sharedPreferences?.registerOnSharedPreferenceChangeListener(this)
        updateSummaries()
    }

    override fun onPause() {
        preferenceManager.sharedPreferences?.unregisterOnSharedPreferenceChangeListener(this)
        super.onPause()
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        when (preference.key) {
            PreferKey.quoteColorPreset -> showDialogFragment(QuoteStyleDialog())
            PreferKey.rubyFontScale -> NumberPickerDialog(requireContext())
                .setTitle(getString(R.string.ruby_font_scale_dialog_title))
                .setMinValue(30)
                .setMaxValue(70)
                .setValue(AppConfig.rubyFontScale)
                .show { AppConfig.rubyFontScale = it }
            else -> return super.onPreferenceTreeClick(preference)
        }
        return true
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        when (key) {
            PreferKey.quoteColorPreset, PreferKey.quoteCustomColorLight, PreferKey.quoteCustomColorDark,
            PreferKey.quoteHighlightEnable, PreferKey.rubyFontScale -> updateSummaries()
            else -> if (key == null || findPreference<Preference>(key) == null) return
        }
        notifyTypographyChanged()
    }

    private fun updateSummaries() {
        val enabled = AppConfig.quoteHighlightEnable
        findPreference<Preference>(PreferKey.quoteBoldEnable)?.isEnabled = enabled
        findPreference<Preference>(PreferKey.quoteInnerDistinct)?.isEnabled = enabled
        findPreference<Preference>(PreferKey.quoteColorPreset)?.apply {
            isEnabled = enabled
            val preset = AppConfig.quoteColorPreset
            val label = getString(quotePresets[preset] ?: R.string.quote_preset_auto)
            summary = if (preset == TypographyStyleHelper.PRESET_CUSTOM) {
                val darkPaper = !TypographyStyleHelper.isLightColor(ChapterProvider.effectiveQuoteBackgroundColor())
                val color = if (darkPaper) AppConfig.quoteCustomColorDark
                    else AppConfig.quoteCustomColorLight
                "$label (${ColorUtils.intToString(color)})"
            } else label
        }
        findPreference<Preference>(PreferKey.rubyFontScale)?.summary =
            getString(R.string.ruby_font_scale_summary, AppConfig.rubyFontScale.toString())
    }
}

internal const val UPDATE_TYPOGRAPHY = 12

// The quick sheet, preferences and API can all batch several changes in one notification.
internal data class TypographyLayout(
    val highlight: Boolean = AppConfig.quoteHighlightEnable,
    val bold: Boolean = AppConfig.quoteBoldEnable,
    val inner: Boolean = AppConfig.quoteInnerDistinct,
    val pangu: Boolean = AppConfig.panguSpacingEnable,
    val titleDecor: String = AppConfig.titleDecorStyle,
    val sceneDivider: String = AppConfig.sceneDividerStyle,
    val rubyScale: Int = AppConfig.rubyFontScale,
    val zhLayout: Boolean = ReadBookConfig.useZhLayout,
    val fullJustify: Boolean = ReadBookConfig.textFullJustify,
    val bottomJustify: Boolean = ReadBookConfig.textBottomJustify,
)

private val typographyHandler = Handler(Looper.getMainLooper())
private val updateReader = Runnable {
    postEvent(EventBus.UP_CONFIG, arrayListOf(UPDATE_TYPOGRAPHY))
}

internal fun notifyTypographyChanged() {
    // Apply a multi-key edit once, after all preference listeners have run.
    typographyHandler.removeCallbacks(updateReader)
    typographyHandler.post(updateReader)
}

internal val quotePresets = mapOf(
    TypographyStyleHelper.PRESET_AUTO to R.string.quote_preset_auto,
    TypographyStyleHelper.PRESET_TERRACOTTA to R.string.quote_preset_terracotta,
    TypographyStyleHelper.PRESET_PINE to R.string.quote_preset_pine,
    TypographyStyleHelper.PRESET_SLATE to R.string.quote_preset_slate,
    TypographyStyleHelper.PRESET_CUSTOM to R.string.quote_preset_custom
)

internal fun contrastInk(surface: Int, preferred: Int, minimum: Double = 4.5): Int {
    val opaque = ColorUtils.withAlpha(surface, 1f)
    if (AndroidColorUtils.calculateContrast(preferred, opaque) >= minimum) return preferred
    return if (AndroidColorUtils.calculateContrast(Color.WHITE, opaque) >= minimum) {
        Color.WHITE
    } else Color.BLACK
}

internal fun colorSwatch(color: Int, selected: Boolean, surface: Int, accent: Int): Drawable {
    val dot = UiStyleHelper.createColorDotDrawable(
        color, false, accent, UiStyleHelper.hairlineColor(surface)
    )
    if (!selected) return dot
    val ring = UiStyleHelper.createColorDotDrawable(surface, true, accent, accent)
    val inset = 4.dpToPx()
    return LayerDrawable(arrayOf(ring, dot)).apply {
        setLayerInset(1, inset, inset, inset, inset)
    }
}

class QuoteStyleDialog : DialogFragment() {

    companion object {
        const val RESULT = "quoteStyleChanged"
        const val ARG_CUSTOM = "custom"
        const val ARG_DARK = "dark"
        private const val HEX = "hex"
        private val hexPattern = Regex("#?[0-9a-fA-F]{6}")
        private val lightPalette = intArrayOf(
            0x8C472E, 0x864442, 0x843D5A, 0x724777, 0x594F88, 0x3A597A,
            0x266177, 0x276568, 0x346255, 0x546237, 0x775721, 0x695345
        )
        private val darkPalette = intArrayOf(
            0xDFA67E, 0xE8A6A0, 0xE59BB9, 0xD4A5D9, 0xB6ABE8, 0x92B6DC,
            0x89C0DA, 0x86C9C5, 0x8CC2B0, 0xB6C58D, 0xDEC084, 0xC9B8A3
        )
    }

    private var preset = TypographyStyleHelper.PRESET_AUTO
    private var light = TypographyStyleHelper.DEFAULT_CUSTOM_LIGHT
    private var dark = TypographyStyleHelper.DEFAULT_CUSTOM_DARK
    private var night = false
    private var hex = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_TITLE, 0)
        preset = savedInstanceState?.getString(PreferKey.quoteColorPreset)
            ?: if (arguments?.getBoolean(ARG_CUSTOM) == true) TypographyStyleHelper.PRESET_CUSTOM
            else AppConfig.quoteColorPreset.takeIf { it in quotePresets } ?: TypographyStyleHelper.PRESET_AUTO
        light = savedInstanceState?.getInt(PreferKey.quoteCustomColorLight) ?: AppConfig.quoteCustomColorLight
        dark = savedInstanceState?.getInt(PreferKey.quoteCustomColorDark) ?: AppConfig.quoteCustomColorDark
        val darkPaper = !TypographyStyleHelper.isLightColor(ChapterProvider.effectiveQuoteBackgroundColor())
        night = savedInstanceState?.getBoolean(ARG_DARK)
            ?: arguments?.getBoolean(ARG_DARK, darkPaper) ?: darkPaper
        hex = savedInstanceState?.getString(HEX) ?: ColorUtils.intToString(if (night) dark else light)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(PreferKey.quoteColorPreset, preset)
        outState.putInt(PreferKey.quoteCustomColorLight, light)
        outState.putInt(PreferKey.quoteCustomColorDark, dark)
        outState.putBoolean(ARG_DARK, night)
        outState.putString(HEX, hex)
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout((resources.displayMetrics.widthPixels - 48.dpToPx()).coerceAtMost(420.dpToPx()), WRAP_CONTENT)
            if (AppConfig.isEInkMode) {
                clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                setWindowAnimations(0)
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        val eink = AppConfig.isEInkMode
        val surface = UiStyleHelper.cardSurfaceColor(ctx.backgroundColor)
        val ink = if (eink) Color.BLACK else contrastInk(surface, 0xFF1C1B1A.toInt())
        val accent = if (eink) Color.BLACK else contrastInk(surface, ctx.accentColor, 3.0)
        val link = if (eink) ink else contrastInk(surface, ctx.accentColor)
        fun label(textRes: Int, size: Float) = TextView(ctx).apply {
            setText(textRes)
            textSize = size
            setTextColor(ink)
        }
        fun row() = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
        fun weighted() = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        fun column() = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        fun panel(fill: Int, radius: Float) = UiStyleHelper.createRoundedCardDrawable(
            fill, if (eink) 2f else radius, withStroke = true
        )

        val mode = label(R.string.day, 13f).apply {
            val tonal = UiStyleHelper.tonalSurfaceColor(surface)
            background = panel(tonal, 10f)
            setTextColor(contrastInk(tonal, ink))
            setPadding(12.dpToPx(), 8.dpToPx(), 12.dpToPx(), 8.dpToPx())
        }
        val header = row().apply {
            addView(label(R.string.quote_color_style_title, 17f).apply {
                typeface = Typeface.DEFAULT_BOLD
            }, weighted())
            addView(mode)
        }
        val prose = label(R.string.quote_preview_prose, 15f)
        val dialogue = label(R.string.quote_preview_dialogue, 15f)
        val inner = label(R.string.quote_preview_inner, 15f)
        val paper = column().apply {
            setPadding(14.dpToPx(), 12.dpToPx(), 14.dpToPx(), 12.dpToPx())
            addView(prose)
            for (line in listOf(dialogue, inner)) {
                line.setPadding(0, 5.dpToPx(), 0, 0)
                line.paint.isFakeBoldText = AppConfig.quoteBoldEnable
                addView(line)
            }
        }
        val swatchRow = row().apply { gravity = Gravity.TOP }
        val presets = quotePresets.mapValues { (key, title) ->
            val shortTitle = if (key == TypographyStyleHelper.PRESET_CUSTOM) {
                R.string.quote_preset_custom_short
            } else title
            label(shortTitle, 11f).apply {
                contentDescription = getString(title)
                gravity = Gravity.CENTER_HORIZONTAL
                maxLines = 1
                compoundDrawablePadding = 5.dpToPx()
                setPadding(1.dpToPx(), 8.dpToPx(), 1.dpToPx(), 8.dpToPx())
                swatchRow.addView(this, weighted())
            }
        }
        val editor = column()
        val palette = List(2) {
            val colors = row()
            editor.addView(colors)
            List(6) {
                TextView(ctx).apply {
                    gravity = Gravity.CENTER
                    textSize = 0f
                    includeFontPadding = false
                    setPadding(0, 7.dpToPx(), 0, 7.dpToPx())
                    colors.addView(this, weighted())
                }
            }
        }.flatten()
        val input = EditText(ctx).apply {
            hint = "#RRGGBB"
            contentDescription = getString(R.string.quote_pick_custom_color)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine()
            setSelectAllOnFocus(true)
            textSize = 15f
            typeface = Typeface.MONOSPACE
            setTextColor(ink)
            setText(hex)
        }
        val contrast = TextView(ctx).apply {
            textSize = 13f
            setTextColor(ink)
            gravity = Gravity.END
        }
        editor.addView(row().apply {
            addView(input, weighted())
            addView(contrast)
        })
        val cancel = label(R.string.cancel, 14f).apply {
            setPadding(12.dpToPx(), 10.dpToPx(), 12.dpToPx(), 10.dpToPx())
            val muted = AndroidColorUtils.compositeColors(ColorUtils.withAlpha(ink, 0.72f), surface)
            setTextColor(if (eink) ink else contrastInk(surface, muted))
            setOnClickListener { dismissAllowingStateLoss() }
        }
        val ok = label(R.string.ok, 14f).apply {
            setPadding(14.dpToPx(), 10.dpToPx(), 12.dpToPx(), 10.dpToPx())
            setTextColor(link)
            typeface = Typeface.DEFAULT_BOLD
            setOnClickListener {
                AppConfig.quoteCustomColorLight = light
                AppConfig.quoteCustomColorDark = dark
                AppConfig.quoteColorPreset = preset
                notifyTypographyChanged()
                parentFragmentManager.setFragmentResult(RESULT, Bundle.EMPTY)
                dismissAllowingStateLoss()
            }
        }

        fun TextView.showSwatch(color: Int, selected: Boolean) {
            isSelected = selected
            val dot = colorSwatch(color, selected, surface, accent)
            dot.setBounds(0, 0, 28.dpToPx(), 28.dpToPx())
            setCompoundDrawables(null, dot, null, null)
        }

        fun render() {
            val currentBg = ChapterProvider.effectiveQuoteBackgroundColor()
            val currentTheme = night == !TypographyStyleHelper.isLightColor(currentBg)
            val bg = if (currentTheme) currentBg else if (night) 0xFF161618.toInt() else 0xFFF7F4ED.toInt()
            val text = if (currentTheme) ReadBookConfig.textColor else if (night) 0xFFF5F2EB.toInt() else 0xFF1C1B1A.toInt()
            fun resolve(key: String, innerQuote: Boolean = false) =
                TypographyStyleHelper.resolveQuoteColor(
                    bg, text, ctx.accentColor, key, light, dark, innerQuote
                )

            mode.setText(if (night) R.string.night else R.string.day)
            paper.background = panel(bg, 14f)
            prose.setTextColor(text)
            val resolved = resolve(preset)
            dialogue.setTextColor(resolved)
            inner.setTextColor(resolve(preset, innerQuote = AppConfig.quoteInnerDistinct))
            presets.forEach { (key, view) ->
                view.showSwatch(resolve(key), key == preset)
                view.typeface = if (key == preset) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }

            val custom = preset == TypographyStyleHelper.PRESET_CUSTOM
            editor.visibility = if (custom) View.VISIBLE else View.GONE
            ok.isEnabled = !custom || hexPattern.matches(hex)
            ok.alpha = if (ok.isEnabled) 1f else 0.4f
            if (!custom) return

            val current = if (night) dark else light
            val colors = if (night) darkPalette else lightPalette
            palette.forEachIndexed { index, view ->
                val color = colors[index] or Color.BLACK
                val value = ColorUtils.intToString(color)
                view.showSwatch(color, current == color)
                view.contentDescription = value
                view.setOnClickListener { input.setText(value) }
            }
            contrast.text = if (ok.isEnabled) {
                val ratio = TypographyStyleHelper.contrastRatio(resolved, bg)
                val adjustment = if (resolved == current) "" else "→ ${ColorUtils.intToString(resolved)}  "
                adjustment + String.format(Locale.getDefault(), "%.2f:1", ratio)
            } else "#RRGGBB"
        }

        input.doAfterTextChanged {
            hex = it.toString()
            if (hexPattern.matches(hex)) {
                val value = hex.removePrefix("#").toInt(16) or Color.BLACK
                if (night) dark = value else light = value
            }
            render()
        }
        mode.setOnClickListener {
            night = !night
            input.setText(ColorUtils.intToString(if (night) dark else light))
        }
        presets.forEach { (key, view) ->
            view.setOnClickListener {
                preset = key
                render()
            }
        }
        render()

        val content = column().apply {
            addView(paper, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = 14.dpToPx()
                bottomMargin = 6.dpToPx()
            })
            addView(swatchRow)
            addView(editor)
        }
        return column().apply {
            if (eink) setBackgroundResource(R.drawable.bg_eink_border_dialog)
            else background = panel(surface, 20f)
            setPadding(16.dpToPx(), 18.dpToPx(), 16.dpToPx(), 10.dpToPx())
            addView(header)
            addView(ScrollView(ctx).apply {
                addView(content)
                isFocusableInTouchMode = true
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
            addView(View(ctx).apply {
                setBackgroundColor(UiStyleHelper.hairlineColor(surface))
            }, MATCH_PARENT, 1.dpToPx().coerceAtLeast(1))
            addView(row().apply {
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                setPadding(0, 6.dpToPx(), 0, 0)
                addView(cancel)
                addView(ok)
            })
        }
    }
}
