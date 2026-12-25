package io.legado.app.ui.config

import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources
import androidx.appcompat.widget.AppCompatSeekBar
import androidx.core.graphics.ColorUtils as AndroidColorUtils
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import io.legado.app.R
import io.legado.app.constant.AppLog
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.IntentHelp
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.dialogs.SelectItem
import io.legado.app.lib.prefs.SwitchPreference
import io.legado.app.lib.prefs.fragment.PreferenceFragment
import io.legado.app.lib.theme.UiStyleHelper
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.lib.theme.primaryColor
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.book.read.config.HttpTtsEditDialog
import io.legado.app.ui.book.read.config.SpeakEngineDialog
import io.legado.app.ui.widget.seekbar.SeekBarChangeListener
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.GSON
import io.legado.app.utils.StringUtils
import io.legado.app.utils.applyTint
import io.legado.app.utils.dpToPx
import io.legado.app.utils.fromJsonObject
import io.legado.app.utils.setEdgeEffectColor
import io.legado.app.utils.showDialogFragment
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch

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
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        activity?.setTitle(R.string.aloud_config)
        listView.setEdgeEffectColor(primaryColor)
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
            dialog?.window?.let { window ->
                window.setBackgroundDrawableResource(android.R.color.transparent)
                val maxWidth = (resources.displayMetrics.widthPixels - 48.dpToPx())
                    .coerceAtMost(420.dpToPx())
                window.setLayout(maxWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
                if (AppConfig.isEInkMode) {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                    window.setDimAmount(0f)
                    window.setWindowAnimations(0)
                }
            }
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
