package io.legado.app.ui.config

import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources
import androidx.appcompat.widget.AppCompatSeekBar
import androidx.core.content.edit
import androidx.core.graphics.ColorUtils as AndroidColorUtils
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import io.legado.app.R
import io.legado.app.api.agent.AgentAuth
import io.legado.app.constant.AppLog
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.IntentHelp
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.dialogs.SelectItem
import io.legado.app.lib.dialogs.selector
import io.legado.app.lib.prefs.SwitchPreference
import io.legado.app.lib.prefs.fragment.PreferenceFragment
import io.legado.app.lib.theme.UiStyleHelper
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.lib.theme.primaryColor
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.service.BaseReadAloudService
import io.legado.app.service.TtsEmotionTagger
import io.legado.app.ui.book.read.config.HttpTtsEditDialog
import io.legado.app.ui.book.read.config.SpeakEngineDialog
import io.legado.app.ui.widget.seekbar.SeekBarChangeListener
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.GSON
import io.legado.app.utils.StringUtils
import io.legado.app.utils.applyTint
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.utils.dpToPx
import io.legado.app.utils.fromJsonObject
import io.legado.app.utils.setEdgeEffectColor
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.toastOnUi
import io.readr.app.translate.model.TranslationModes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val EMOTION_CONFIG = "ttsEmotionLlmConfig"

internal val TTS_CONCURRENCY_OPTIONS = listOf(
    1 to R.string.tts_concurrency_opt_1,
    2 to R.string.tts_concurrency_opt_2,
    3 to R.string.tts_concurrency_opt_3,
    4 to R.string.tts_concurrency_opt_4,
    6 to R.string.tts_concurrency_opt_6,
    8 to R.string.tts_concurrency_opt_8
)

internal fun PreferenceFragment.upTtsConcurrencySummary() {
    val pref = findPreference<Preference>(PreferKey.ttsSynthesisConcurrency) ?: return
    val concurrency = AppConfig.ttsSynthesisConcurrency.coerceIn(1, 8)
    pref.summary = getString(R.string.tts_synthesis_concurrency_summary, concurrency)
}

internal fun Context.showTtsConcurrencySelector(onSelected: (Int) -> Unit = {}) {
    val current = AppConfig.ttsSynthesisConcurrency.coerceIn(1, 8)
    val labels = TTS_CONCURRENCY_OPTIONS.map { (count, resId) ->
        val label = getString(resId)
        if (count == current) "✓ $label" else label
    }
    selector(getString(R.string.tts_synthesis_concurrency), labels) { _, index ->
        val selected = TTS_CONCURRENCY_OPTIONS[index].first
        val changed = AppConfig.ttsSynthesisConcurrency != selected
        AppConfig.ttsSynthesisConcurrency = selected
        onSelected(selected)
        if (changed && BaseReadAloudService.isRun) {
            ReadAloud.upReadAloudClass(true)
        }
        toastOnUi(getString(R.string.tts_concurrency_updated_toast, selected))
    }
}

internal fun PreferenceFragment.upEmotionSummary() {
    val pref = findPreference<Preference>(EMOTION_CONFIG) ?: return
    pref.summary = if (TtsEmotionTagger.isConfigured()) {
        val ctxBefore = AppConfig.ttsEmotionContextBefore.coerceIn(10, 200)
        val ctxAfter = AppConfig.ttsEmotionContextAfter.coerceIn(5, 100)
        AppConfig.ttsEmotionLlmModel +
            AgentAuth.maskSecret(AppConfig.ttsEmotionLlmApiKey)?.takeIf { it.isNotBlank() }
                ?.let { " · $it" }.orEmpty() +
            TtsEmotionTagger.normalizeReasoningEffort(AppConfig.ttsEmotionLlmReasoningEffort)
                .takeIf { it.isNotEmpty() }?.let { " · 思考: $it" }.orEmpty() +
            " · 上下文: $ctxBefore/$ctxAfter"
    } else {
        getString(R.string.tts_emotion_unconfigured)
    }
}

/**
 * 全局朗读与 TTS 引擎设置
 */
class TtsConfigFragment : PreferenceFragment(),
    SpeakEngineDialog.CallBack,
    SharedPreferences.OnSharedPreferenceChangeListener {

    private var cachedEngines: List<HttpTTS> = emptyList()

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.pref_config_tts)
        findPreference<SwitchPreference>(PreferKey.pauseReadAloudWhilePhoneCalls)?.isEnabled =
            AppConfig.ignoreAudioFocus
        upSpeechRateSummary()
        upSpeakEngineSummary()
        upTtsConcurrencySummary()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        activity?.setTitle(R.string.aloud_config)
        listView.setEdgeEffectColor(primaryColor)
        childFragmentManager.setFragmentResultListener(EMOTION_CONFIG, viewLifecycleOwner) { _, _ ->
            upEmotionSummary()
        }
        viewLifecycleOwner.lifecycleScope.launch {
            appDb.httpTTSDao.flowAll()
                .catch { AppLog.put("朗读设置加载引擎列表失败\n${it.localizedMessage}", it) }
                .flowOn(IO)
                .conflate()
                .collect { engines ->
                    cachedEngines = engines
                    upSpeakEngineSummary()
                }
        }
    }

    override fun onResume() {
        super.onResume()
        preferenceManager.sharedPreferences?.registerOnSharedPreferenceChangeListener(this)
        upSpeakEngineSummary()
        upSpeechRateSummary()
        upEmotionSummary()
        upTtsConcurrencySummary()
    }

    override fun onPause() {
        preferenceManager.sharedPreferences?.unregisterOnSharedPreferenceChangeListener(this)
        super.onPause()
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        when (preference.key) {
            PreferKey.ttsEngine -> {
                showDialogFragment(SpeakEngineDialog(true))
                return true
            }

            "httpTtsQuickAdd" -> {
                showDialogFragment(HttpTtsEditDialog())
                return true
            }

            EMOTION_CONFIG -> {
                showDialogFragment(TtsEmotionLlmDialog())
                return true
            }

            PreferKey.ttsSynthesisConcurrency -> {
                context?.showTtsConcurrencySelector {
                    if (isAdded) upTtsConcurrencySummary()
                }
                return true
            }

            "sysTtsConfig" -> {
                IntentHelp.openTTSSetting()
                return true
            }

            PreferKey.ttsSpeechRate -> {
                showDialogFragment(TtsSpeechRateDialog())
                return true
            }
        }
        return super.onPreferenceTreeClick(preference)
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        when (key) {
            PreferKey.ttsEngine -> upSpeakEngineSummary()

            PreferKey.ttsEmotionEnabled -> {
                upEmotionSummary()
                if (BaseReadAloudService.isRun) ReadAloud.upReadAloudClass(true)
            }

            PreferKey.ttsEmotionContextBefore,
            PreferKey.ttsEmotionContextAfter,
            PreferKey.ttsEmotionBatchSize -> upEmotionSummary()

            PreferKey.ttsSynthesisConcurrency -> upTtsConcurrencySummary()

            PreferKey.ttsFollowSys, PreferKey.ttsSpeechRate -> {
                upSpeechRateSummary()
                notifyActiveTtsSpeedChanged()
            }

            PreferKey.readAloudUseRuby -> {
                val isBookActive = ReadBook.callBack != null || BaseReadAloudService.isRun
                if (isBookActive &&
                    ReadBook.book != null &&
                    ReadBook.book?.getReadAloudUseRubyOverride() == null
                ) {
                    ReadBook.loadContent(false)
                }
            }

            PreferKey.ignoreAudioFocus -> {
                findPreference<SwitchPreference>(PreferKey.pauseReadAloudWhilePhoneCalls)?.isEnabled =
                    AppConfig.ignoreAudioFocus
            }
        }
    }

    /**
     * Strictly side-effect-free summary rendering. Never clears preferences from a cached emission.
     */
    override fun upSpeakEngineSummary() {
        if (!isAdded || view == null) return
        val pref = findPreference<Preference>(PreferKey.ttsEngine) ?: return
        val defaultName = getString(R.string.system_tts)
        val raw = AppConfig.ttsEngine
        val engineName = when {
            raw.isNullOrBlank() -> defaultName
            StringUtils.isNumeric(raw) -> {
                val id = raw.toLongOrNull()
                cachedEngines.firstOrNull { it.id == id }?.name ?: defaultName
            }

            else -> {
                val item = GSON.fromJsonObject<SelectItem<String>>(raw).getOrNull()
                if (item == null || item.value.isNullOrEmpty()) {
                    defaultName
                } else {
                    item.title.takeIf { it.isNotBlank() } ?: defaultName
                }
            }
        }
        pref.summary = if (cachedEngines.isNotEmpty()) {
            getString(R.string.tts_engine_count_summary, engineName, cachedEngines.size)
        } else {
            engineName
        }
    }

    private fun upSpeechRateSummary() {
        val pref = findPreference<Preference>(PreferKey.ttsSpeechRate) ?: return
        val followSys = AppConfig.ttsFlowSys
        pref.isEnabled = !followSys
        pref.summary = if (followSys) {
            getString(R.string.tts_follow_sys_summary)
        } else {
            "${formatSpeechRate(AppConfig.ttsSpeechRate)}x"
        }
    }

    private fun notifyActiveTtsSpeedChanged() {
        val ctx = context ?: return
        if (!BaseReadAloudService.isRun) return
        ReadAloud.upTtsSpeechRate(ctx)
    }

    class TtsSpeechRateDialog : DialogFragment() {

        companion object {
            private const val STATE_PROGRESS = "progress"
        }

        private var pendingProgress: Int = AppConfig.defaultSpeechRate

        override fun onStart() {
            super.onStart()
            styleTtsDialogWindow()
        }

        override fun onSaveInstanceState(outState: Bundle) {
            super.onSaveInstanceState(outState)
            outState.putInt(STATE_PROGRESS, pendingProgress.coerceIn(0, 45))
        }

        private fun pickHighContrastColor(surface: Int, preferred: Int, minContrast: Double): Int {
            if (AndroidColorUtils.calculateContrast(preferred, surface) >= minContrast) {
                return preferred
            }
            val darkInk = Color.parseColor("#1C1B1A")
            val candidates = intArrayOf(darkInk, Color.WHITE, Color.BLACK)
            for (candidate in candidates) {
                if (AndroidColorUtils.calculateContrast(candidate, surface) >= minContrast) {
                    return candidate
                }
            }
            val cBlack = AndroidColorUtils.calculateContrast(Color.BLACK, surface)
            val cWhite = AndroidColorUtils.calculateContrast(Color.WHITE, surface)
            return if (cBlack >= cWhite) Color.BLACK else Color.WHITE
        }

        override fun onCreateView(
            inflater: LayoutInflater,
            container: ViewGroup?,
            savedInstanceState: Bundle?
        ): View {
            val ctx = requireContext()
            pendingProgress = (savedInstanceState?.getInt(STATE_PROGRESS) ?: AppConfig.ttsSpeechRate)
                .coerceIn(0, 45)
            val isEInk = AppConfig.isEInkMode
            val cardSurface = if (isEInk) {
                Color.WHITE
            } else {
                UiStyleHelper.cardSurfaceColor(ctx.backgroundColor)
            }
            val textColor = if (isEInk) {
                Color.BLACK
            } else {
                pickHighContrastColor(cardSurface, Color.parseColor("#1C1B1A"), 4.5)
            }
            val barAccent = if (isEInk) {
                Color.BLACK
            } else {
                pickHighContrastColor(cardSurface, ctx.accentColor, 3.0)
            }
            val okTextColor = if (isEInk) {
                Color.BLACK
            } else {
                pickHighContrastColor(cardSurface, ctx.accentColor, 4.5)
            }
            val hairline = UiStyleHelper.hairlineColor(cardSurface)

            val titleView = TextView(ctx).apply {
                text = getString(R.string.read_aloud_speed)
                textSize = 17f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(textColor)
            }
            val valueText = TextView(ctx).apply {
                textSize = 20f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(textColor)
                text = "${formatSpeechRate(pendingProgress)}x"
            }
            val seekBar = AppCompatSeekBar(ctx).apply {
                if (isEInk) {
                    applyTint(Color.BLACK)
                } else {
                    progressDrawable =
                        AppCompatResources.getDrawable(ctx, R.drawable.bg_seekbar_track_modern)
                    thumb = AppCompatResources.getDrawable(ctx, R.drawable.bg_seekbar_thumb_modern)
                    progressTintList = ColorStateList.valueOf(barAccent)
                    thumbTintList = ColorStateList.valueOf(barAccent)
                    splitTrack = false
                }
                max = 45
                progress = pendingProgress
                setOnSeekBarChangeListener(object : SeekBarChangeListener {
                    override fun onProgressChanged(
                        seekBar: SeekBar,
                        progress: Int,
                        fromUser: Boolean
                    ) {
                        pendingProgress = progress.coerceIn(0, 45)
                        valueText.text = "${formatSpeechRate(pendingProgress)}x"
                    }
                })
            }
            val btnSize = 36.dpToPx()
            val btnPad = 6.dpToPx()
            val reduceBtn = ImageView(ctx).apply {
                setImageResource(R.drawable.ic_reduce)
                setColorFilter(textColor)
                setPadding(btnPad, btnPad, btnPad, btnPad)
                contentDescription = getString(R.string.tts_speech_reduce)
                setOnClickListener {
                    seekBar.progress = (seekBar.progress - 1).coerceIn(0, 45)
                }
            }
            val addBtn = ImageView(ctx).apply {
                setImageResource(R.drawable.ic_add)
                setColorFilter(textColor)
                setPadding(btnPad, btnPad, btnPad, btnPad)
                contentDescription = getString(R.string.tts_speech_add)
                setOnClickListener {
                    seekBar.progress = (seekBar.progress + 1).coerceIn(0, 45)
                }
            }
            val sliderRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(reduceBtn, LinearLayout.LayoutParams(btnSize, btnSize))
                addView(
                    seekBar,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = 6.dpToPx()
                        marginEnd = 6.dpToPx()
                    }
                )
                addView(addBtn, LinearLayout.LayoutParams(btnSize, btnSize))
            }
            val divider = View(ctx).apply {
                setBackgroundColor(hairline)
            }
            val resetBtn = TextView(ctx).apply {
                text = getString(R.string.tts_reset_default_speed)
                textSize = 14f
                setTextColor(textColor)
                setPadding(12.dpToPx(), 10.dpToPx(), 12.dpToPx(), 10.dpToPx())
                setOnClickListener {
                    AppConfig.ttsSpeechRate = AppConfig.defaultSpeechRate
                    dismissAllowingStateLoss()
                }
            }
            val cancelBtn = TextView(ctx).apply {
                text = getString(R.string.cancel)
                textSize = 14f
                val cancelColor = if (isEInk) {
                    Color.BLACK
                } else {
                    val blended = AndroidColorUtils.compositeColors(
                        ColorUtils.withAlpha(textColor, 0.72f),
                        cardSurface
                    )
                    pickHighContrastColor(cardSurface, blended, 4.5)
                }
                setTextColor(cancelColor)
                setPadding(12.dpToPx(), 10.dpToPx(), 12.dpToPx(), 10.dpToPx())
                setOnClickListener { dismissAllowingStateLoss() }
            }
            val okBtn = TextView(ctx).apply {
                text = getString(R.string.ok)
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(okTextColor)
                setPadding(14.dpToPx(), 10.dpToPx(), 12.dpToPx(), 10.dpToPx())
                setOnClickListener {
                    AppConfig.ttsSpeechRate = pendingProgress.coerceIn(0, 45)
                    dismissAllowingStateLoss()
                }
            }
            val buttonRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(resetBtn)
                addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
                addView(cancelBtn)
                addView(okBtn)
            }
            return LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = UiStyleHelper.createRoundedCardDrawable(
                    cardSurface,
                    if (isEInk) 6f else 20f,
                    withStroke = true
                )
                setPadding(20.dpToPx(), 18.dpToPx(), 20.dpToPx(), 10.dpToPx())
                addView(
                    titleView,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = 14.dpToPx() }
                )
                addView(
                    valueText,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = 10.dpToPx() }
                )
                addView(
                    sliderRow,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = 16.dpToPx() }
                )
                addView(
                    divider,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        1.dpToPx().coerceAtLeast(1)
                    ).apply { bottomMargin = 6.dpToPx() }
                )
                addView(
                    buttonRow,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
            }
        }
    }

    companion object {
        private fun formatSpeechRate(value: Int): String {
            val clamped = value.coerceIn(0, 45)
            return ((clamped + 5) / 10f).toString()
        }
    }

}

private fun DialogFragment.styleTtsDialogWindow() {
    dialog?.window?.let { window ->
        window.setBackgroundDrawableResource(android.R.color.transparent)
        val maxWidth = (resources.displayMetrics.widthPixels - 48.dpToPx())
            .coerceAtMost(420.dpToPx())
        window.setLayout(maxWidth, WRAP_CONTENT)
        if (AppConfig.isEInkMode) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.setDimAmount(0f)
            window.setWindowAnimations(0)
        }
    }
}

class TtsEmotionLlmDialog : DialogFragment() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_TITLE, 0)
    }

    override fun onStart() {
        super.onStart()
        styleTtsDialogWindow()
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        val eink = AppConfig.isEInkMode
        val surface = UiStyleHelper.cardSurfaceColor(ctx.backgroundColor)
        val tonal = UiStyleHelper.tonalSurfaceColor(surface)
        val ink = if (eink) Color.BLACK else contrastInk(surface, 0xFF1C1B1A.toInt())
        val muted = if (eink) ink else contrastInk(tonal, AndroidColorUtils.blendARGB(surface, ink, 0.72f))
        val link = if (eink) ink else contrastInk(surface, ctx.accentColor)
        fun label(res: Int, size: Float) = TextView(ctx).apply {
            setText(res)
            textSize = size
            setTextColor(ink)
        }
        fun action(res: Int) = label(res, 14f).apply {
            isFocusable = true
            gravity = Gravity.CENTER
            minHeight = 44.dpToPx()
            setPadding(10.dpToPx(), 8.dpToPx(), 10.dpToPx(), 8.dpToPx())
            UiStyleHelper.applyPressFeedback(this)
        }
        fun panel() = UiStyleHelper.createRoundedCardDrawable(tonal, if (eink) 3f else 12f)

        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(R.string.tts_emotion_title, 17f).apply { typeface = Typeface.DEFAULT_BOLD })
            addView(label(R.string.tts_emotion_description, 13f).apply {
                setTextColor(muted)
                setPadding(0, 6.dpToPx(), 0, 0)
            })
        }
        val status = TextView(ctx).apply {
            isVisible = false
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            background = panel()
            textSize = 13f
            setPadding(12.dpToPx(), 10.dpToPx(), 12.dpToPx(), 10.dpToPx())
        }
        fun field(title: Int, example: Int, initial: String, inputTypeValue: Int): EditText {
            val input = EditText(ctx).apply {
                id = View.generateViewId()
                setSingleLine()
                inputType = inputTypeValue
                textSize = 15f
                setTextColor(ink)
                setHintTextColor(muted)
                background = panel()
                setPadding(12.dpToPx(), 10.dpToPx(), 12.dpToPx(), 10.dpToPx())
                setHint(example)
                setText(initial)
                doAfterTextChanged { status.isVisible = false }
            }
            content.addView(label(title, 13f).apply {
                labelFor = input.id
                setPadding(0, 12.dpToPx(), 0, 4.dpToPx())
            })
            content.addView(input)
            return input
        }
        val initial = TtsEmotionTagger.currentLlmParams()
        val url = field(
            R.string.tts_emotion_base_url, R.string.tts_emotion_base_url_hint,
            initial.url, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        )
        val key = field(
            R.string.tts_emotion_api_key, R.string.tts_emotion_api_key_hint,
            initial.apiKey, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        ).apply {
            isSaveEnabled = false
            setSelectAllOnFocus(true)
        }
        var keyEditOrigin = initial.url
        key.doAfterTextChanged { keyEditOrigin = url.text.toString().trim() }
        val model = field(
            R.string.tts_emotion_model, R.string.tts_emotion_model_hint,
            initial.model, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        )

        content.addView(label(R.string.tts_emotion_reasoning_section, 13f).apply {
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 14.dpToPx(), 0, 6.dpToPx())
        })
        content.addView(label(R.string.tts_emotion_reasoning_effort, 12f).apply {
            setPadding(0, 0, 0, 4.dpToPx())
        })
        val reasoningValues = listOf("" to R.string.tts_emotion_reasoning_default,
            "none" to R.string.tts_emotion_reasoning_none,
            "minimal" to R.string.tts_emotion_reasoning_minimal,
            "low" to R.string.tts_emotion_reasoning_low,
            "medium" to R.string.tts_emotion_reasoning_medium,
            "high" to R.string.tts_emotion_reasoning_high)
        var selectedReasoning = initial.params.reasoningEffort
        val chips = mutableListOf<TextView>()
        val chipRows = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        fun styleChip(chip: TextView, active: Boolean) {
            chip.background = UiStyleHelper.createRoundedCardDrawable(
                if (active) (if (eink) Color.BLACK else AndroidColorUtils.setAlphaComponent(ctx.accentColor, 0x29)) else tonal,
                if (eink) 3f else 10f
            )
            chip.setTextColor(if (active) (if (eink) Color.WHITE else ctx.accentColor) else ink)
        }
        fun refreshReasoningChips() {
            chips.forEachIndexed { index, chip ->
                styleChip(chip, reasoningValues[index].first == selectedReasoning)
            }
        }
        reasoningValues.chunked(3).forEach { rowValues ->
            chipRows.addView(LinearLayout(ctx).apply {
                rowValues.forEach { (value, title) ->
                    val chip = TextView(ctx).apply {
                        text = getString(title)
                        gravity = Gravity.CENTER
                        minHeight = 38.dpToPx()
                        isFocusable = true
                        setPadding(6.dpToPx(), 4.dpToPx(), 6.dpToPx(), 4.dpToPx())
                        UiStyleHelper.applyPressFeedback(this)
                        setOnClickListener {
                            selectedReasoning = value
                            status.isVisible = false
                            refreshReasoningChips()
                        }
                    }
                    chips += chip
                    addView(chip, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                        if (value != rowValues.last().first) marginEnd = 6.dpToPx()
                    })
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = 6.dpToPx() })
        }
        content.addView(chipRows)
        refreshReasoningChips()

        content.addView(label(R.string.tts_emotion_context_window, 12f).apply {
            setPadding(0, 6.dpToPx(), 0, 4.dpToPx())
        })
        val contextPresets = listOf(
            (25 to 10) to R.string.tts_emotion_ctx_compact,
            (60 to 25) to R.string.tts_emotion_ctx_standard,
            (120 to 45) to R.string.tts_emotion_ctx_wide,
            (200 to 80) to R.string.tts_emotion_ctx_full
        )
        var selectedContextBefore = initial.params.contextBefore
        var selectedContextAfter = initial.params.contextAfter
        val contextChips = mutableListOf<TextView>()
        val contextRows = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        fun refreshContextChips() {
            contextChips.forEachIndexed { index, chip ->
                val (before, after) = contextPresets[index].first
                styleChip(chip, before == selectedContextBefore && after == selectedContextAfter)
            }
        }
        contextPresets.chunked(2).forEach { rowValues ->
            contextRows.addView(LinearLayout(ctx).apply {
                rowValues.forEachIndexed { colIndex, (pair, title) ->
                    val chip = TextView(ctx).apply {
                        text = getString(title)
                        textSize = 13f
                        setSingleLine()
                        gravity = Gravity.CENTER
                        minHeight = 38.dpToPx()
                        isFocusable = true
                        setPadding(6.dpToPx(), 4.dpToPx(), 6.dpToPx(), 4.dpToPx())
                        UiStyleHelper.applyPressFeedback(this)
                        setOnClickListener {
                            selectedContextBefore = pair.first
                            selectedContextAfter = pair.second
                            status.isVisible = false
                            refreshContextChips()
                        }
                    }
                    contextChips += chip
                    addView(chip, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                        if (colIndex != rowValues.lastIndex) marginEnd = 6.dpToPx()
                    })
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = 6.dpToPx() })
        }
        content.addView(contextRows)
        refreshContextChips()

        content.addView(label(R.string.tts_emotion_batch_size, 12f).apply {
            setPadding(0, 6.dpToPx(), 0, 4.dpToPx())
        })
        val batchPresets = listOf(
            15 to R.string.tts_emotion_batch_15,
            30 to R.string.tts_emotion_batch_30,
            45 to R.string.tts_emotion_batch_45,
            60 to R.string.tts_emotion_batch_60
        )
        var selectedBatchSize = initial.params.batchSize
        val batchChips = mutableListOf<TextView>()
        fun refreshBatchChips() {
            batchChips.forEachIndexed { index, chip ->
                styleChip(chip, batchPresets[index].first == selectedBatchSize)
            }
        }
        val batchRow = LinearLayout(ctx).apply {
            batchPresets.forEachIndexed { colIndex, (value, title) ->
                val chip = TextView(ctx).apply {
                    text = getString(title)
                    textSize = 13f
                    setSingleLine()
                    gravity = Gravity.CENTER
                    minHeight = 38.dpToPx()
                    isFocusable = true
                    setPadding(6.dpToPx(), 4.dpToPx(), 6.dpToPx(), 4.dpToPx())
                    UiStyleHelper.applyPressFeedback(this)
                    setOnClickListener {
                        selectedBatchSize = value
                        status.isVisible = false
                        refreshBatchChips()
                    }
                }
                batchChips += chip
                addView(chip, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    if (colIndex != batchPresets.lastIndex) marginEnd = 6.dpToPx()
                })
            }
        }
        content.addView(batchRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = 6.dpToPx() })
        refreshBatchChips()

        fun compactNumeric(title: Int, hint: Int, initial: String, decimal: Boolean): EditText {
            val input = EditText(ctx).apply {
                id = View.generateViewId()
                setSingleLine()
                inputType = InputType.TYPE_CLASS_NUMBER or if (decimal) InputType.TYPE_NUMBER_FLAG_DECIMAL else 0
                textSize = 15f
                setTextColor(ink)
                setHintTextColor(muted)
                background = panel()
                setPadding(10.dpToPx(), 8.dpToPx(), 10.dpToPx(), 8.dpToPx())
                setHint(hint)
                setText(initial)
                doAfterTextChanged { status.isVisible = false }
            }
            return LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(label(title, 12f).apply { labelFor = input.id; setPadding(0, 0, 0, 4.dpToPx()) })
                addView(input)
            }.let { container ->
                container.tag = input
                input
            }
        }
        val maxTokens = compactNumeric(R.string.tts_emotion_max_tokens, R.string.tts_emotion_max_tokens_hint,
            initial.params.maxTokens.takeIf { it > 0 }?.toString().orEmpty(), false)
        val temperature = compactNumeric(R.string.tts_emotion_temperature, R.string.tts_emotion_temperature_hint,
            AppConfig.ttsEmotionLlmTemperature, true)
        val parameterRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 4.dpToPx(), 0, 0)
            addView((maxTokens.parent as View), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = 8.dpToPx() })
            addView((temperature.parent as View), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        content.addView(parameterRow)
        val timeout = field(R.string.tts_emotion_timeout, R.string.tts_emotion_timeout_hint,
            initial.params.timeoutSec.toString(), InputType.TYPE_CLASS_NUMBER)
        fun EditText.value() = text.toString().trim()

        val test = action(R.string.tts_emotion_test).apply {
            background = panel()
            setTextColor(if (eink) ink else contrastInk(tonal, ctx.accentColor))
        }
        val clear = action(R.string.tts_emotion_clear_cache).apply {
            background = panel()
            setOnClickListener {
                TtsEmotionTagger.clearCache()
                toastOnUi(R.string.clear_cache_success)
            }
        }
        fun readParams(forTest: Boolean): TtsEmotionTagger.LlmParams? {
            val baseUrl = url.value()
            if ((forTest || baseUrl.isNotEmpty()) && TtsEmotionTagger.parseLlmUrl(baseUrl) == null) {
                url.error = url.hint
                url.requestFocus()
                return null
            }
            if (forTest && model.value().isEmpty()) {
                model.error = model.hint
                model.requestFocus()
                return null
            }
            if (!TtsEmotionTagger.sameLlmOrigin(keyEditOrigin, baseUrl)) {
                key.text.clear()
            }
            val max = TtsEmotionTagger.parseMaxTokens(maxTokens.value())
            if (max == null) {
                status.setText(R.string.tts_emotion_invalid_max_tokens)
                status.setTextColor(ink); status.isVisible = true
                return null
            }
            val (validTemperature, temperatureValue) = TtsEmotionTagger.parseTemperatureInput(temperature.value())
            if (!validTemperature) {
                status.setText(R.string.tts_emotion_invalid_temperature)
                status.setTextColor(ink); status.isVisible = true
                return null
            }
            val timeoutValue = TtsEmotionTagger.parseTimeoutSec(timeout.value())
            if (timeoutValue == null) {
                status.setText(R.string.tts_emotion_invalid_timeout)
                status.setTextColor(ink); status.isVisible = true
                return null
            }
            return TtsEmotionTagger.LlmParams(
                reasoningEffort = selectedReasoning,
                maxTokens = max,
                temperature = temperatureValue,
                timeoutSec = timeoutValue,
                contextBefore = selectedContextBefore,
                contextAfter = selectedContextAfter,
                batchSize = selectedBatchSize
            )
        }
        test.setOnClickListener {
            val params = readParams(forTest = true) ?: return@setOnClickListener
            val baseUrl = url.value()
            val apiKey = key.value()
            val modelName = model.value()
            val maxRaw = maxTokens.value()
            val temperatureRaw = temperature.value()
            val timeoutRaw = timeout.value()
            test.isEnabled = false
            test.setText(R.string.tts_emotion_testing)
            status.isVisible = false
            viewLifecycleOwner.lifecycleScope.launch {
                val result = try {
                    withContext(IO) {
                        TtsEmotionTagger.testTagging(
                            baseUrl, apiKey, modelName, TtsEmotionTagger.MODE_ELEVENLABS, "", params
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                } finally {
                    test.isEnabled = true
                    test.setText(R.string.tts_emotion_test)
                }
                if (url.value() != baseUrl || key.value() != apiKey || model.value() != modelName ||
                    maxTokens.value() != maxRaw || temperature.value() != temperatureRaw ||
                    timeout.value() != timeoutRaw || selectedReasoning != params.reasoningEffort ||
                    selectedContextBefore != params.contextBefore ||
                    selectedContextAfter != params.contextAfter ||
                    selectedBatchSize != params.batchSize) {
                    return@launch
                }
                val message = if (result?.ok == true) {
                    when {
                        result.reasoningTokens > 0 -> getString(
                            R.string.tts_emotion_test_success_reasoning,
                            result.latencyMs, result.reasoningTokens, result.preview
                        )
                        result.reasoningTokens < 0 -> getString(
                            R.string.tts_emotion_test_success_thinking, result.latencyMs, result.preview
                        )
                        else -> getString(R.string.tts_emotion_test_success, result.latencyMs, result.preview)
                    }
                } else {
                    val error = result?.errorMsg?.takeIf { it.isNotBlank() }
                        ?: getString(R.string.tts_emotion_test_error)
                    getString(R.string.tts_emotion_test_failure, error)
                }
                val color = if (result?.ok == true) 0xFF207748.toInt() else 0xFFB33532.toInt()
                status.setTextColor(if (eink) ink else contrastInk(tonal, color))
                status.text = AgentAuth.redactSecrets(message, apiKey).take(400)
                status.isVisible = true
                status.doOnLayout {
                    it.requestRectangleOnScreen(Rect(0, 0, it.width, it.height), eink)
                }
            }
        }
        content.addView(LinearLayout(ctx).apply {
            setPadding(0, 14.dpToPx(), 0, 10.dpToPx())
            addView(test, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                marginEnd = 8.dpToPx()
            })
            addView(clear, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        })
        content.addView(status, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            bottomMargin = 10.dpToPx()
        })

        val cancel = action(R.string.cancel).apply {
            setTextColor(muted)
            setOnClickListener { dismissAllowingStateLoss() }
        }
        val save = action(R.string.action_save).apply {
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(link)
            setOnClickListener {
                val params = readParams(forTest = false) ?: return@setOnClickListener
                val baseUrl = url.value()
                val apiKey = key.value()
                val modelName = model.value()
                val old = TtsEmotionTagger.currentLlmParams()
                val changed = baseUrl != old.url || modelName != old.model || params != old.params
                val reload = (changed || apiKey != old.apiKey) &&
                    BaseReadAloudService.isRun && (old.enabled || AppConfig.ttsEmotionEnabled) &&
                    (TtsEmotionTagger.normalizeMode(ReadAloud.httpTTS?.emotionTagMode) != TtsEmotionTagger.MODE_OFF ||
                        ReadBook.book?.getEffectiveTranslateMode() == TranslationModes.MODE_BILINGUAL)
                ctx.defaultSharedPreferences.edit {
                    putString(PreferKey.ttsEmotionLlmUrl, baseUrl)
                    putString(PreferKey.ttsEmotionLlmApiKey, apiKey)
                    putString(PreferKey.ttsEmotionLlmModel, modelName)
                    putString(PreferKey.ttsEmotionLlmReasoningEffort, params.reasoningEffort)
                    putInt(PreferKey.ttsEmotionLlmMaxTokens, params.maxTokens)
                    putString(PreferKey.ttsEmotionLlmTemperature, temperature.value())
                    putInt(PreferKey.ttsEmotionLlmTimeoutSec, params.timeoutSec)
                    putInt(PreferKey.ttsEmotionContextBefore, params.contextBefore)
                    putInt(PreferKey.ttsEmotionContextAfter, params.contextAfter)
                    putInt(PreferKey.ttsEmotionBatchSize, params.batchSize)
                }
                if (changed) TtsEmotionTagger.clearCache()
                if (reload) ReadAloud.upReadAloudClass(true)
                parentFragmentManager.setFragmentResult(EMOTION_CONFIG, Bundle.EMPTY)
                dismissAllowingStateLoss()
            }
        }
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = UiStyleHelper.createRoundedCardDrawable(surface, if (eink) 6f else 20f)
            setPadding(20.dpToPx(), 18.dpToPx(), 20.dpToPx(), 8.dpToPx())
            addView(ScrollView(ctx).apply {
                isFocusableInTouchMode = true
                addView(content)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
            addView(View(ctx).apply {
                setBackgroundColor(UiStyleHelper.hairlineColor(surface))
            }, MATCH_PARENT, 1.dpToPx().coerceAtLeast(1))
            addView(LinearLayout(ctx).apply {
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                addView(cancel)
                addView(save)
            })
        }
    }
}
