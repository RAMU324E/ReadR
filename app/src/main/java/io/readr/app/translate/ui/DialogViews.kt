package io.readr.app.translate.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatTextView
import androidx.appcompat.widget.SwitchCompat
import androidx.core.graphics.ColorUtils as AndroidColorUtils
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.ThemeStore
import io.legado.app.lib.theme.UiStyleHelper
import io.legado.app.lib.theme.view.ThemeEditText
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.applyTint
import io.legado.app.utils.dpToPx
import io.legado.app.utils.toastOnUi
import io.readr.app.llm.StylePreset
import io.readr.app.llm.TranslateLlmConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class DialogPalette(
    val accent: Int,
    val primaryText: Int,
    val secondaryText: Int,
    val tonalFill: Int,
    val fieldFill: Int,
    val hairline: Int,
    val activeFill: Int,
    val activeStroke: Int,
    val activeText: Int,
    val ripple: Int,
    val isEInk: Boolean,
)

internal class StylePresetEditor(
    val editText: EditText,
    val activePresetName: () -> String,
)

internal sealed interface StylePresetEditResult {
    data class Saved(val previousName: String?, val preset: StylePreset) : StylePresetEditResult
    data class Deleted(val deletedName: String) : StylePresetEditResult
}

internal fun Context.dialogPalette(): DialogPalette {
    val isEInk = AppConfig.isEInkMode
    val bg = if (isEInk) Color.WHITE else ThemeStore.backgroundColor(this)
    val accent = if (isEInk) Color.BLACK else ThemeStore.accentColor(this)
    val isLight = isEInk || ColorUtils.isColorLight(bg)
    val primary = when {
        isEInk -> Color.BLACK
        isLight -> Color.parseColor("#1C1916")
        else -> Color.parseColor("#EBE8E0")
    }
    val secondary = when {
        isEInk -> Color.parseColor("#444444")
        isLight -> Color.parseColor("#7A756D")
        else -> Color.parseColor("#9A968E")
    }
    val tonal = UiStyleHelper.tonalSurfaceColor(bg)
    val field = if (isEInk) Color.WHITE else UiStyleHelper.cardSurfaceColor(bg)
    val hairline = UiStyleHelper.hairlineColor(bg)
    val activeFill = if (isEInk) Color.BLACK else ColorUtils.withAlpha(accent, if (isLight) 0.16f else 0.24f)
    val activeStroke = if (isEInk) Color.BLACK else ColorUtils.withAlpha(accent, 0.55f)
    val activeText = if (isEInk) {
        Color.WHITE
    } else {
        val composited = AndroidColorUtils.compositeColors(activeFill, ColorUtils.stripAlpha(bg))
        if (AndroidColorUtils.calculateContrast(ColorUtils.stripAlpha(accent), composited) >= 3.2) accent else primary
    }
    val ripple = if (isEInk) Color.TRANSPARENT else ColorUtils.withAlpha(accent, 0.16f)
    return DialogPalette(accent, primary, secondary, tonal, field, hairline, activeFill, activeStroke, activeText, ripple, isEInk)
}

internal fun AlertDialog.bindLifecycle(owner: LifecycleOwner? = null): AlertDialog {
    val resolved = owner ?: (context as? LifecycleOwner) ?: return this
    if (resolved.lifecycle.currentState == Lifecycle.State.DESTROYED) {
        if (isShowing) dismiss()
        return this
    }
    val observer = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_DESTROY && isShowing) {
            dismiss()
        }
    }
    resolved.lifecycle.addObserver(observer)
    setOnDismissListener { resolved.lifecycle.removeObserver(observer) }
    return this
}

internal fun AlertDialog.prepareThemed(): AlertDialog {
    applyTint()
    window?.let { win ->
        val dm = context.resources.displayMetrics
        val targetWidth = (dm.widthPixels * 0.92f).toInt().coerceAtMost(440.dpToPx())
        win.setLayout(targetWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    return this
}

internal fun AlertDialog.Builder.createThemed(owner: LifecycleOwner? = null): AlertDialog = create().apply {
    setOnShowListener { prepareThemed() }
    if (owner != null) bindLifecycle(owner)
}

internal fun AlertDialog.Builder.showThemed(owner: LifecycleOwner? = null): AlertDialog = create().apply {
    setOnShowListener { prepareThemed() }
    bindLifecycle(owner)
    show()
}

internal fun DialogFragment.setupThemedDialog() {
    (dialog as? AlertDialog)?.prepareThemed()
}

internal fun Context.form() = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    clipToPadding = false
}

internal fun LinearLayout.dialog(title: String): AlertDialog.Builder {
    setPadding(18.dpToPx(), 6.dpToPx(), 18.dpToPx(), 10.dpToPx())
    val scroll = ScrollView(context).apply {
        overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        addView(
            this@dialog,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
    }
    return AlertDialog.Builder(context).setTitle(title).setView(scroll)
}

internal fun LinearLayout.sectionLabel(title: String, first: Boolean = false): TextView {
    val palette = context.dialogPalette()
    return AppCompatTextView(context).apply {
        text = title
        textSize = 12.5f
        setTypeface(null, Typeface.BOLD)
        setTextColor(palette.secondaryText)
        includeFontPadding = false
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = if (first) 2.dpToPx() else 12.dpToPx()
            bottomMargin = 4.dpToPx()
        }
        this@sectionLabel.addView(this, lp)
    }
}

internal fun LinearLayout.label(value: String, muted: Boolean = false): TextView {
    val palette = context.dialogPalette()
    return AppCompatTextView(context).apply {
        text = value
        textSize = if (muted) 12.5f else 13.5f
        setTextColor(if (muted) palette.secondaryText else palette.primaryText)
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = 6.dpToPx()
        }
        this@label.addView(this, lp)
    }
}

internal fun LinearLayout.statusBanner(initial: String = ""): TextView {
    val palette = context.dialogPalette()
    return AppCompatTextView(context).apply {
        text = initial
        textSize = 13f
        setTextColor(palette.primaryText)
        setLineSpacing(2.dpToPx().toFloat(), 1f)
        setPadding(12.dpToPx(), 9.dpToPx(), 12.dpToPx(), 9.dpToPx())
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 10f.dpToPx()
            setColor(palette.tonalFill)
            setStroke(if (palette.isEInk) 1.dpToPx() else 1, palette.hairline)
        }
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            bottomMargin = 6.dpToPx()
        }
        this@statusBanner.addView(this, lp)
    }
}

private fun Context.fieldBackground(palette: DialogPalette): Drawable {
    val normalStroke = if (palette.isEInk) 1.dpToPx() else 1
    val focusStroke = 1.5f.dpToPx().toInt().coerceAtLeast(2)
    val normal = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = 10f.dpToPx()
        setColor(palette.fieldFill)
        setStroke(normalStroke, palette.hairline)
    }
    val focused = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = 10f.dpToPx()
        setColor(palette.fieldFill)
        setStroke(focusStroke, if (palette.isEInk) Color.BLACK else ColorUtils.withAlpha(palette.accent, 0.72f))
    }
    return StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), focused)
        addState(intArrayOf(), normal)
    }
}

internal fun LinearLayout.field(
    title: String,
    value: String = "",
    hint: String = "",
    minLines: Int = 1,
    compactTop: Boolean = false,
): EditText {
    val palette = context.dialogPalette()
    AppCompatTextView(context).apply {
        text = title
        textSize = 12.5f
        isSingleLine = true
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setTextColor(palette.secondaryText)
        includeFontPadding = false
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = if (compactTop) 0 else 8.dpToPx()
            bottomMargin = 4.dpToPx()
        }
        this@field.addView(this, lp)
    }
    return ThemeEditText(context).apply {
        setText(value)
        if (hint.isNotEmpty()) this.hint = hint
        textSize = 14f
        setTextColor(palette.primaryText)
        setHintTextColor(palette.secondaryText)
        supportBackgroundTintList = null
        backgroundTintList = null
        background = context.fieldBackground(palette)
        supportBackgroundTintList = null
        backgroundTintList = null
        minHeight = 40.dpToPx()
        setPadding(12.dpToPx(), 9.dpToPx(), 12.dpToPx(), 9.dpToPx())
        if (minLines > 1) {
            isSingleLine = false
            this.minLines = minLines
            gravity = Gravity.TOP or Gravity.START
        } else {
            isSingleLine = true
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
        }
        this@field.addView(
            this,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
    }
}

internal fun LinearLayout.fieldRow(block: LinearLayout.() -> Unit): LinearLayout {
    val line = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.BOTTOM
    }
    val lp = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = 8.dpToPx() }
    addView(line, lp)
    line.block()
    return line
}

internal fun LinearLayout.col(block: LinearLayout.() -> Unit): LinearLayout {
    val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
    }
    val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
        if (this@col.childCount > 0) marginStart = 8.dpToPx()
    }
    addView(column, lp)
    column.block()
    return column
}

internal fun Context.tonalButtonDrawable(
    palette: DialogPalette = dialogPalette(),
    accentStyle: Boolean = false,
): Drawable {
    val fill = if (accentStyle) palette.activeFill else palette.tonalFill
    val stroke = if (accentStyle) palette.activeStroke else palette.hairline
    val strokePx = if (palette.isEInk || accentStyle) 1.dpToPx() else 1
    val shape = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = 10f.dpToPx()
        setColor(fill)
        setStroke(strokePx, stroke)
    }
    return if (palette.isEInk) {
        shape
    } else {
        RippleDrawable(ColorStateList.valueOf(palette.ripple), shape, null)
    }
}

internal fun TextView.applyTonalStyle(accentStyle: Boolean) {
    val palette = context.dialogPalette()
    background = context.tonalButtonDrawable(palette, accentStyle = accentStyle)
    setTextColor(if (accentStyle) palette.activeText else palette.primaryText)
    setTypeface(null, if (accentStyle) Typeface.BOLD else Typeface.NORMAL)
}

internal fun LinearLayout.button(
    title: String,
    accentStyle: Boolean = false,
    alignStart: Boolean = false,
    widthPx: Int? = null,
    action: () -> Unit,
): TextView {
    val inRow = orientation == LinearLayout.HORIZONTAL
    val btn = AppCompatTextView(context).apply {
        text = title
        textSize = 13f
        isSingleLine = true
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        gravity = if (alignStart) Gravity.CENTER_VERTICAL or Gravity.START else Gravity.CENTER
        includeFontPadding = false
        minWidth = 0
        minimumWidth = 0
        minHeight = 40.dpToPx()
        minimumHeight = 40.dpToPx()
        val hPad = when {
            alignStart -> 12.dpToPx()
            inRow -> 6.dpToPx()
            else -> 10.dpToPx()
        }
        setPadding(hPad, 0, hPad, 0)
        isClickable = true
        isFocusable = true
        applyTonalStyle(accentStyle)
        setOnClickListener { action() }
    }
    val lp = if (inRow) {
        if (widthPx != null) {
            LinearLayout.LayoutParams(widthPx, 40.dpToPx())
        } else {
            LinearLayout.LayoutParams(0, 40.dpToPx(), 1f)
        }.apply {
            if (this@button.childCount > 0) marginStart = 6.dpToPx()
        }
    } else {
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 40.dpToPx()).apply {
            topMargin = 6.dpToPx()
        }
    }
    addView(btn, lp)
    return btn
}

internal fun LinearLayout.row(topMarginDp: Int = 6, block: LinearLayout.() -> Unit): LinearLayout {
    val line = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    val lp = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply {
        topMargin = topMarginDp.dpToPx()
    }
    addView(line, lp)
    line.block()
    return line
}

internal fun LinearLayout.valueRow(
    title: String,
    value: String,
    topMarginDp: Int = 6,
    onClick: () -> Unit,
): TextView {
    val palette = context.dialogPalette()
    val container = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = context.tonalButtonDrawable(palette)
        setPadding(12.dpToPx(), 0, 12.dpToPx(), 0)
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }
    val titleView = AppCompatTextView(context).apply {
        text = title
        textSize = 13f
        isSingleLine = true
        setTextColor(palette.primaryText)
        includeFontPadding = false
    }
    val valueView = AppCompatTextView(context).apply {
        text = value
        textSize = 12.5f
        isSingleLine = true
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        setTextColor(palette.secondaryText)
        includeFontPadding = false
        setPadding(10.dpToPx(), 0, 0, 0)
    }
    val arrowView = AppCompatTextView(context).apply {
        text = " ▾"
        textSize = 12f
        setTextColor(palette.secondaryText)
        includeFontPadding = false
    }
    container.addView(titleView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    container.addView(valueView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    container.addView(arrowView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 40.dpToPx()).apply {
        topMargin = topMarginDp.dpToPx()
    }
    addView(container, lp)
    return valueView
}

internal fun LinearLayout.itemRow(
    primary: String,
    meta: String = "",
    action: () -> Unit,
): LinearLayout {
    val palette = context.dialogPalette()
    val container = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = context.tonalButtonDrawable(palette)
        setPadding(12.dpToPx(), 8.dpToPx(), 12.dpToPx(), 8.dpToPx())
        minimumHeight = 40.dpToPx()
        isClickable = true
        isFocusable = true
        setOnClickListener { action() }
    }
    val main = AppCompatTextView(context).apply {
        text = primary
        textSize = 13f
        isSingleLine = true
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setTextColor(palette.primaryText)
        includeFontPadding = false
    }
    container.addView(main, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    if (meta.isNotEmpty()) {
        val tag = AppCompatTextView(context).apply {
            text = meta
            textSize = 11.5f
            isSingleLine = true
            setTextColor(palette.secondaryText)
            includeFontPadding = false
            setPadding(8.dpToPx(), 0, 0, 0)
        }
        container.addView(tag, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }
    val lp = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = 6.dpToPx() }
    addView(container, lp)
    return container
}

internal fun LinearLayout.segmented(
    title: String,
    items: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
): LinearLayout {
    val palette = context.dialogPalette()
    if (title.isNotEmpty()) {
        sectionLabel(title, first = childCount == 0)
    }
    var active = selectedIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0))
    val bar = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val pad = 2.dpToPx()
        setPadding(pad, pad, pad, pad)
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 10f.dpToPx()
            setColor(palette.tonalFill)
            setStroke(if (palette.isEInk) 1.dpToPx() else 1, palette.hairline)
        }
    }
    val tabs = mutableListOf<AppCompatTextView>()
    fun render() {
        tabs.forEachIndexed { idx, tab ->
            val selected = idx == active
            if (selected) {
                tab.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 8f.dpToPx()
                    setColor(palette.activeFill)
                    setStroke(if (palette.isEInk) 1.dpToPx() else 1, palette.activeStroke)
                }
                tab.setTextColor(palette.activeText)
                tab.setTypeface(null, Typeface.BOLD)
            } else {
                tab.background = if (palette.isEInk) null else RippleDrawable(
                    ColorStateList.valueOf(palette.ripple),
                    null,
                    GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 8f.dpToPx()
                        setColor(Color.WHITE)
                    }
                )
                tab.setTextColor(palette.secondaryText)
                tab.setTypeface(null, Typeface.NORMAL)
            }
        }
    }
    items.forEachIndexed { index, text ->
        val tab = AppCompatTextView(context).apply {
            this.text = text
            textSize = if (items.size >= 5) 12f else 12.5f
            isSingleLine = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            includeFontPadding = false
            minWidth = 0
            minimumWidth = 0
            setPadding(4.dpToPx(), 0, 4.dpToPx(), 0)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                if (active != index) {
                    active = index
                    render()
                    onSelect(index)
                }
            }
        }
        tabs += tab
        bar.addView(tab, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
    }
    render()
    val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 38.dpToPx()).apply {
        if (title.isEmpty()) topMargin = 6.dpToPx()
    }
    addView(bar, lp)
    return bar
}

internal fun LinearLayout.switchRow(
    title: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit = {},
): SwitchCompat {
    val palette = context.dialogPalette()
    val container = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = 40.dpToPx()
        setPadding(0, 2.dpToPx(), 0, 2.dpToPx())
    }
    val label = AppCompatTextView(context).apply {
        text = title
        textSize = 13.5f
        setTextColor(palette.primaryText)
        includeFontPadding = false
        setPadding(0, 0, 8.dpToPx(), 0)
    }
    val toggle = SwitchCompat(context).apply {
        isChecked = checked
        applyTint(palette.accent)
        setOnCheckedChangeListener { _, isChecked -> onChange(isChecked) }
    }
    container.addView(label, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    container.addView(toggle, LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.WRAP_CONTENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ))
    container.setOnClickListener { toggle.toggle() }
    val lp = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = 4.dpToPx() }
    addView(container, lp)
    return toggle
}

internal fun LinearLayout.stylePresetSection(
    sectionTitle: String,
    fieldTitle: String,
    initialValue: String,
    initialPresetName: String = "",
    fieldHint: String,
    first: Boolean = true,
    lifecycleOwner: LifecycleOwner? = null,
): StylePresetEditor {
    sectionLabel(sectionTitle, first = first)
    lateinit var editor: EditText
    val builtInButtons = mutableListOf<Pair<StylePreset, TextView>>()
    lateinit var customButton: TextView
    var selectedPresetName = TranslateLlmConfig.resolveActivePresetName(initialValue, initialPresetName)
    var updatingEditor = false

    fun updateHighlights() {
        val current = editor.text.toString().trim()
        val customPresets = TranslateLlmConfig.load().customStylePresets
        val activeName = TranslateLlmConfig.resolveActivePresetName(current, selectedPresetName, customPresets)
        selectedPresetName = activeName
        builtInButtons.forEach { (preset, btn) ->
            btn.applyTonalStyle(activeName == preset.name)
        }
        val matchedCustom = customPresets.firstOrNull { it.name == activeName }
        customButton.text = when {
            matchedCustom != null -> "自定义：${matchedCustom.name}"
            customPresets.isNotEmpty() -> "自定义预设 (${customPresets.size})"
            else -> "自定义预设"
        }
        customButton.applyTonalStyle(matchedCustom != null)
    }

    fun selectPreset(preset: StylePreset) {
        updatingEditor = true
        selectedPresetName = preset.name
        editor.setText(preset.prompt)
        editor.setSelection(editor.text.length)
        updatingEditor = false
        updateHighlights()
    }

    fun handlePresetEdited(result: StylePresetEditResult) {
        when (result) {
            is StylePresetEditResult.Saved -> {
                if (result.previousName == null || selectedPresetName == result.previousName) {
                    selectPreset(result.preset)
                } else {
                    updateHighlights()
                }
            }
            is StylePresetEditResult.Deleted -> {
                if (selectedPresetName == result.deletedName) {
                    selectPreset(TranslateLlmConfig.BUILT_IN_STYLE_PRESETS.first())
                } else {
                    updateHighlights()
                }
            }
        }
    }

    TranslateLlmConfig.BUILT_IN_STYLE_PRESETS.chunked(2).forEachIndexed { rowIdx, pair ->
        row(topMarginDp = if (rowIdx == 0) 0 else 6) {
            for (preset in pair) {
                val btn = button(preset.name) { selectPreset(preset) }
                builtInButtons += preset to btn
            }
        }
    }

    row(topMarginDp = 6) {
        customButton = button("自定义预设") {
            val saved = TranslateLlmConfig.load().customStylePresets
            if (saved.isEmpty()) {
                context.showEditStylePresetDialog(
                    existing = null,
                    initialPrompt = editor.text.toString().trim(),
                    lifecycleOwner = lifecycleOwner,
                    onResult = ::handlePresetEdited
                )
            } else {
                context.showCustomPresetsDialog(
                    currentPrompt = { editor.text.toString().trim() },
                    activePresetName = { selectedPresetName },
                    lifecycleOwner = lifecycleOwner,
                    onApply = ::selectPreset,
                    onResult = ::handlePresetEdited
                )
            }
        }
        button("存为自定义预设") {
            context.showEditStylePresetDialog(
                existing = null,
                initialPrompt = editor.text.toString().trim(),
                lifecycleOwner = lifecycleOwner,
                onResult = ::handlePresetEdited
            )
        }
    }

    editor = field(fieldTitle, initialValue, hint = fieldHint, minLines = 3)
    editor.doAfterTextChanged {
        if (updatingEditor) return@doAfterTextChanged
        val current = editor.text.toString().trim()
        val all = TranslateLlmConfig.BUILT_IN_STYLE_PRESETS + TranslateLlmConfig.load().customStylePresets
        val tracked = all.firstOrNull { it.name == selectedPresetName }
        if (tracked == null || tracked.prompt.trim() != current) {
            selectedPresetName = TranslateLlmConfig.resolveActivePresetName(current, "", emptyList())
        }
        updateHighlights()
    }
    updateHighlights()
    return StylePresetEditor(editor) { selectedPresetName }
}

private fun LinearLayout.addCustomPresetRows(
    activePresetName: String,
    emptyHint: String,
    lifecycleOwner: LifecycleOwner?,
    onSelect: (StylePreset) -> Unit,
    onResult: (StylePresetEditResult) -> Unit,
) {
    val customPresets = TranslateLlmConfig.load().customStylePresets
    if (customPresets.isEmpty()) {
        label(emptyHint, muted = true)
        return
    }
    for (preset in customPresets) {
        row(topMarginDp = 6) {
            button(preset.name, accentStyle = activePresetName == preset.name, alignStart = true) {
                onSelect(preset)
            }
            button("编辑", widthPx = 56.dpToPx()) {
                context.showEditStylePresetDialog(
                    existing = preset,
                    lifecycleOwner = lifecycleOwner,
                    onResult = onResult
                )
            }
        }
    }
}

internal fun Context.showCustomPresetsDialog(
    currentPrompt: () -> String,
    activePresetName: () -> String,
    lifecycleOwner: LifecycleOwner? = null,
    onApply: (StylePreset) -> Unit,
    onResult: (StylePresetEditResult) -> Unit = {},
) {
    val root = form()
    lateinit var dialog: AlertDialog
    fun rebuild() {
        root.removeAllViews()
        val resolvedActive = TranslateLlmConfig.resolveActivePresetName(
            currentPrompt(),
            activePresetName(),
            TranslateLlmConfig.load().customStylePresets
        )
        root.addCustomPresetRows(
            activePresetName = resolvedActive,
            emptyHint = "暂无自定义预设",
            lifecycleOwner = lifecycleOwner,
            onSelect = { preset ->
                onApply(preset)
                dialog.dismiss()
            },
            onResult = { result ->
                onResult(result)
                rebuild()
            }
        )
        root.button("新建自定义预设") {
            showEditStylePresetDialog(null, currentPrompt(), lifecycleOwner) { result ->
                onResult(result)
                rebuild()
                if (result is StylePresetEditResult.Saved) {
                    dialog.dismiss()
                }
            }
        }
    }
    rebuild()
    dialog = root.dialog("自定义预设").setNegativeButton("关闭", null).createThemed(lifecycleOwner)
    dialog.show()
}

internal fun Context.showEditStylePresetDialog(
    existing: StylePreset?,
    initialPrompt: String = existing?.prompt.orEmpty(),
    lifecycleOwner: LifecycleOwner? = null,
    onResult: (StylePresetEditResult) -> Unit,
) {
    val root = form()
    val nameField = root.field("预设名称", existing?.name.orEmpty(), hint = "例如：古风仙侠 / 轻小说吐槽", compactTop = true)
    val promptField = root.field("提示词内容", initialPrompt, hint = "填写翻译文风与要求", minLines = 4)
    val builder = root.dialog(if (existing == null) "新建自定义预设" else "编辑自定义预设")
        .setPositiveButton("保存", null)
        .setNegativeButton("取消", null)
    if (existing != null) {
        builder.setNeutralButton("删除") { _, _ ->
            val currentCfg = TranslateLlmConfig.load()
            val updated = currentCfg.customStylePresets.filterNot { it.name == existing.name }
            TranslateLlmConfig.saveCustomStylePresets(updated)
            if (currentCfg.activePresetName == existing.name) {
                TranslateLlmConfig.saveCustomPrompt("", TranslateLlmConfig.BUILT_IN_STYLE_PRESETS.first().name)
            }
            toastOnUi("已删除预设：${existing.name}")
            onResult(StylePresetEditResult.Deleted(existing.name))
        }
    }
    val dialog = builder.create().bindLifecycle(lifecycleOwner)
    dialog.setOnShowListener {
        dialog.prepareThemed()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = nameField.text.toString().trim()
            val prompt = promptField.text.toString().trim()
            if (name.isEmpty()) {
                toastOnUi("请输入预设名称")
                return@setOnClickListener
            }
            if (prompt.isEmpty()) {
                toastOnUi("请输入提示词内容")
                return@setOnClickListener
            }
            if (TranslateLlmConfig.BUILT_IN_STYLE_PRESETS.any { it.name == name }) {
                toastOnUi("名称不能与内置预设重复")
                return@setOnClickListener
            }
            val currentCfg = TranslateLlmConfig.load()
            val list = currentCfg.customStylePresets.toMutableList()
            val preset = StylePreset(name, prompt)
            val existingIdx = existing?.let { old -> list.indexOfFirst { it.name == old.name } } ?: -1
            val dupIdx = list.indexOfFirst { it.name == name }
            if (dupIdx >= 0 && dupIdx != existingIdx) {
                toastOnUi("预设名称已存在")
                return@setOnClickListener
            }
            if (existingIdx >= 0) list[existingIdx] = preset else list += preset
            TranslateLlmConfig.saveCustomStylePresets(list)
            if (existing != null && currentCfg.activePresetName == existing.name) {
                TranslateLlmConfig.saveCustomPrompt(preset.prompt, preset.name)
            }
            toastOnUi("已保存预设：$name")
            dialog.dismiss()
            onResult(StylePresetEditResult.Saved(existing?.name, preset))
        }
    }
    dialog.show()
}

internal fun <T> DialogFragment.runIo(work: suspend () -> T, done: (T) -> Unit) {
    lifecycleScope.launch {
        withContext(Dispatchers.IO) { runCatching { work() } }
            .onFailure { toastOnUi(it.localizedMessage ?: "操作失败") }
            .onSuccess(done)
    }
}
