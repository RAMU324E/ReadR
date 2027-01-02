package io.legado.app.ui.book.read.config

import android.annotation.SuppressLint
import android.content.Context
import android.content.DialogInterface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.constant.EventBus
import io.legado.app.data.appDb
import io.legado.app.data.entities.HttpTTS
import io.legado.app.databinding.DialogReadAloudBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.dialogs.selector
import io.legado.app.lib.theme.UiStyleHelper
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.lib.theme.getPrimaryTextColor
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.service.BaseReadAloudService
import io.legado.app.service.TtsEmotionTagger
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.config.EMOTION_CONFIG
import io.legado.app.ui.config.TtsEmotionLlmDialog
import io.legado.app.ui.config.showTtsConcurrencySelector
import io.readr.app.translate.model.TranslationModes
import io.legado.app.ui.widget.seekbar.SeekBarChangeListener
import io.legado.app.utils.*
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal fun Context.emotionModeLabel(mode: String): String =
    if (TtsEmotionTagger.normalizeMode(mode) == TtsEmotionTagger.MODE_STYLE_VAR) {
        getString(R.string.tts_emotion_style_short)
    } else {
        TtsEmotionTagger.modeShortLabel(mode)
    }

class ReadAloudDialog : BaseDialogFragment(R.layout.dialog_read_aloud),
    SpeakEngineDialog.CallBack {
    private val callBack: CallBack? get() = activity as? CallBack
    private val binding by viewBinding(DialogReadAloudBinding::bind)
    private var summaryJob: Job? = null
    private var currentHttpTts: HttpTTS? = null

    override fun onStart() {
        super.onStart()
        dialog?.window?.run {
            val bg = requireContext().bottomBackground
            UiStyleHelper.applyZeroBorderSheetWindow(this, bg, dimAmount = 0.16f)
            val attr = attributes
            attr.gravity = Gravity.BOTTOM
            attributes = attr
            if (!AppConfig.isEInkMode) {
                setWindowAnimations(R.style.AppleSheetWindowAnimation)
            }
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        (activity as ReadBookActivity).bottomDialog--
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        val bottomDialog = (activity as ReadBookActivity).bottomDialog++
        if (bottomDialog > 0) {
            dismiss()
            return
        }
        val bg = requireContext().bottomBackground
        val isLight = ColorUtils.isColorLight(bg)
        val textColor = requireContext().getPrimaryTextColor(isLight)
        val tonalBg = UiStyleHelper.tonalSurfaceColor(bg)
        binding.run {
            rootView.applyNavigationBarPadding(withInitialPadding = true)
            rootView.background = if (AppConfig.isEInkMode) {
                android.graphics.drawable.ColorDrawable(bg)
            } else {
                UiStyleHelper.createTopRoundedSheetDrawable(bg, 24f)
            }
            val handleBar = UiStyleHelper.createDraggableHandleBar(
                requireContext(),
                bg,
                rootView,
                windowProvider = { dialog?.window },
                onDismiss = { dismissAllowingStateLoss() }
            )
            rootView.addView(
                handleBar,
                0,
                android.widget.LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    28.dpToPx()
                )
            )
            tvTtsEngine.setTextColor(textColor)
            tvTtsEngine.background = if (AppConfig.isEInkMode) {
                null
            } else {
                UiStyleHelper.createRoundedCardDrawable(tonalBg, 15f, withStroke = true)
            }
            tvTtsConcurrency.setTextColor(textColor)
            tvTtsConcurrency.background = if (AppConfig.isEInkMode) {
                null
            } else {
                UiStyleHelper.createRoundedCardDrawable(tonalBg, 14f, withStroke = true)
            }
            tvPre.setTextColor(textColor)
            tvNext.setTextColor(textColor)
            ivPlayPrev.setColorFilter(textColor)
            ivPlayPause.setColorFilter(textColor)
            ivPlayNext.setColorFilter(textColor)
            ivStop.setColorFilter(textColor)
            ivTimer.setColorFilter(textColor)
            tvTimer.setTextColor(textColor)
            ivTtsSpeechReduce.setColorFilter(textColor)
            tvTtsSpeed.setTextColor(textColor)
            tvTtsSpeedValue.setTextColor(textColor)
            ivTtsSpeechAdd.setColorFilter(textColor)
            ivCatalog.setColorFilter(textColor)
            tvCatalog.setTextColor(textColor)
            ivMainMenu.setColorFilter(textColor)
            tvMainMenu.setTextColor(textColor)
            ivToBackstage.setColorFilter(textColor)
            tvToBackstage.setTextColor(textColor)
            ivSetting.setColorFilter(textColor)
            tvSetting.setTextColor(textColor)
            cbTtsFollowSys.setTextColor(textColor)
        }
        initData()
        initEvent()
    }

    private fun initData() = binding.run {
        upPlayState()
        upSpeakEngineSummary()
        upStopAfterChapterState()
        upTimerText(BaseReadAloudService.timeMinute)
        cbTtsFollowSys.isChecked = requireContext().getPrefBoolean("ttsFollowSys", true)
        upTtsSpeechRateEnabled(!cbTtsFollowSys.isChecked)
        upSeekTimer()
    }

    private fun initEvent() = binding.run {
        childFragmentManager.setFragmentResultListener(EMOTION_CONFIG, viewLifecycleOwner) { _, _ ->
            upAiEmotionPillState()
        }
        tvTtsEngine.setOnClickListener {
            UiStyleHelper.performLightHaptic(it)
            showDialogFragment(SpeakEngineDialog().apply {
                setOnDismissListener { upSpeakEngineSummary() }
            })
        }
        tvTtsConcurrency.setOnClickListener {
            if (currentHttpTts == null) return@setOnClickListener
            UiStyleHelper.performLightHaptic(it)
            context?.showTtsConcurrencySelector {
                if (view != null) upTtsConcurrencyPillState()
            }
        }
        tvAiEmotion.setOnClickListener {
            val engine = currentHttpTts ?: return@setOnClickListener
            UiStyleHelper.performLightHaptic(it)
            when {
                !TtsEmotionTagger.isConfigured() -> showDialogFragment(TtsEmotionLlmDialog())
                TtsEmotionTagger.normalizeMode(engine.emotionTagMode) == TtsEmotionTagger.MODE_OFF ->
                    showEmotionModes(engine, fullMenu = false)
                else -> {
                    AppConfig.ttsEmotionEnabled = !AppConfig.ttsEmotionEnabled
                    upAiEmotionPillState()
                    if (BaseReadAloudService.isRun) ReadAloud.upReadAloudClass(true)
                    showEmotionConfirmation(engine)
                }
            }
        }
        tvAiEmotion.setOnLongClickListener {
            val engine = currentHttpTts ?: return@setOnLongClickListener false
            showEmotionModes(engine, fullMenu = true)
            true
        }
        tvStopAfterChapter.setOnClickListener {
            UiStyleHelper.performLightHaptic(it)
            toggleStopAfterChapter()
        }
        tvStopAfterChapter.setOnLongClickListener {
            val book = ReadBook.book
            if (book?.getEffectiveTranslateMode() != TranslationModes.MODE_BILINGUAL) return@setOnLongClickListener false
            val next = (book.getTranslateTtsMode() + 1) % 3
            book.setTranslateTtsMode(next)
            book.save()
            ReadBook.loadContent(resetPageOffset = false, preserveReadAloud = true) {
                if (BaseReadAloudService.isRun) ReadAloud.upReadAloudClass(true)
            }
            val label = when (next) {
                TranslationModes.TTS_ORIGINAL_ONLY -> "双语朗读：仅读原文"
                TranslationModes.TTS_BILINGUAL -> "双语朗读：双语连读"
                else -> "双语朗读：仅读译文"
            }
            toastOnUi(label)
            true
        }
        llMainMenu.setOnClickListener {
            callBack?.showMenuBar()
            dismissAllowingStateLoss()
        }
        llSetting.setOnClickListener {
            ReadAloudConfigDialog().show(childFragmentManager, "readAloudConfigDialog")
        }
        tvPre.setOnClickListener { ReadBook.moveToPrevChapter(upContent = true, toLast = false) }
        tvNext.setOnClickListener { ReadBook.moveToNextChapter(true) }
        ivStop.setOnClickListener {
            ReadAloud.stop(requireContext())
            dismissAllowingStateLoss()
        }
        ivPlayPause.setOnClickListener { callBack?.onClickReadAloud() }
        ivPlayPrev.setOnClickListener { ReadAloud.prevParagraph(requireContext()) }
        ivPlayNext.setOnClickListener { ReadAloud.nextParagraph(requireContext()) }
        llCatalog.setOnClickListener { callBack?.openChapterList() }
        llToBackstage.setOnClickListener { callBack?.finish() }
        cbTtsFollowSys.setOnCheckedChangeListener { _, isChecked ->
            AppConfig.ttsFlowSys = isChecked
            upTtsSpeechRateEnabled(!isChecked)
            upTtsSpeechRate()
        }
        ivTtsSpeechReduce.setOnClickListener {
            val next = (AppConfig.ttsSpeechRate - 1).coerceIn(0, 45)
            seekTtsSpeechRate.progress = next
            AppConfig.ttsSpeechRate = next
            upTtsSpeechRate()
        }
        ivTtsSpeechAdd.setOnClickListener {
            val next = (AppConfig.ttsSpeechRate + 1).coerceIn(0, 45)
            seekTtsSpeechRate.progress = next
            AppConfig.ttsSpeechRate = next
            upTtsSpeechRate()
        }
        ivTimer.setOnClickListener {
            AppConfig.ttsTimer = seekTimer.progress
            toastOnUi("保存设定时间成功！")
        }
        tvTimer.setOnClickListener {
            val times = intArrayOf(0, 5, 10, 15, 30, 60, 90, 180)
            val stopAfterLabel = if (BaseReadAloudService.stopAfterChapter) {
                "✓ 读完本章停止（点击取消）"
            } else {
                "读完本章停止"
            }
            val timeKeys = listOf(stopAfterLabel) + times.map { "$it 分钟" }
            context?.selector("设定时间", timeKeys) { _, index ->
                if (index == 0) {
                    toggleStopAfterChapter()
                    return@selector
                }
                val minute = times[index - 1]
                if (BaseReadAloudService.isRun) {
                    ReadAloud.setTimer(requireContext(), minute)
                } else {
                    AppConfig.ttsTimer = minute
                    seekTimer.progress = minute
                    upTimerText(minute)
                }
            }
        }
        //设置保存的默认值
        seekTtsSpeechRate.progress = AppConfig.ttsSpeechRate
        seekTtsSpeechRate.setOnSeekBarChangeListener(object : SeekBarChangeListener {

            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                super.onProgressChanged(seekBar, progress, fromUser)
                upTtsSpeechRateText(progress)
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                AppConfig.ttsSpeechRate = seekBar.progress.coerceIn(0, 45)
                upTtsSpeechRate()
            }
        })
        seekTimer.setOnSeekBarChangeListener(object : SeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                upTimerText(progress)
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                if (BaseReadAloudService.isRun) {
                    ReadAloud.setTimer(requireContext(), seekBar.progress)
                } else {
                    AppConfig.ttsTimer = seekBar.progress
                }
            }
        })
    }

    private fun upTtsSpeechRateEnabled(enabled: Boolean) {
        binding.run {
            upTtsSpeechRateText(AppConfig.ttsSpeechRate)
            tvTtsSpeedValue.visible(enabled)
            seekTtsSpeechRate.isEnabled = enabled
            ivTtsSpeechReduce.isEnabled = enabled
            ivTtsSpeechAdd.isEnabled = enabled
        }
    }

    private fun upPlayState() {
        if (BaseReadAloudService.isPlay()) {
            binding.ivPlayPause.setImageResource(R.drawable.ic_pause_24dp)
            binding.ivPlayPause.contentDescription = getString(R.string.pause)
        } else {
            binding.ivPlayPause.setImageResource(R.drawable.ic_play_24dp)
            binding.ivPlayPause.contentDescription = getString(R.string.audio_play)
        }
        val bg = requireContext().bottomBackground
        val isLight = ColorUtils.isColorLight(bg)
        val textColor = requireContext().getPrimaryTextColor(isLight)
        binding.ivPlayPause.setColorFilter(textColor)
    }

    private fun upSeekTimer() {
        binding.seekTimer.post {
            if (BaseReadAloudService.timeMinute > 0) {
                binding.seekTimer.progress = BaseReadAloudService.timeMinute
            } else {
                binding.seekTimer.progress = AppConfig.ttsTimer
            }
        }
    }

    private fun toggleStopAfterChapter() {
        val next = !BaseReadAloudService.stopAfterChapter
        ReadAloud.setStopAfterChapter(requireContext(), next)
        upStopAfterChapterState()
        upTimerText(BaseReadAloudService.timeMinute)
        toastOnUi(if (next) "已开启：读完本章后停止" else "已取消读完本章停止")
    }

    @SuppressLint("SetTextI18n")
    private fun upStopAfterChapterState() {
        val active = BaseReadAloudService.stopAfterChapter
        binding.tvStopAfterChapter.text = if (active) "✓ 读完本章停止" else "读完本章停止"
        binding.tvStopAfterChapter.stylePill(active)
    }

    private fun upAiEmotionPillState() {
        val pill = binding.tvAiEmotion
        val engine = currentHttpTts
        if (engine == null) {
            pill.isGone = true
            return
        }
        val active = TtsEmotionTagger.shouldTag(engine)
        pill.isVisible = true
        pill.setText(if (active) R.string.tts_emotion_pill_active else R.string.tts_emotion_pill)
        pill.stylePill(active)
    }

    private fun upTtsConcurrencyPillState() {
        val pill = binding.tvTtsConcurrency
        if (currentHttpTts == null) {
            pill.isGone = true
            return
        }
        val concurrency = AppConfig.ttsSynthesisConcurrency.coerceIn(1, 8)
        pill.isVisible = true
        pill.text = getString(R.string.tts_concurrency_pill, concurrency)
    }

    private fun showEmotionModes(engine: HttpTTS, fullMenu: Boolean) {
        val title = if (fullMenu) {
            R.string.tts_emotion_settings_engine
        } else {
            R.string.tts_emotion_enable_engine
        }
        val choices = buildList<Pair<Int, String?>> {
            if (fullMenu) add(R.string.tts_emotion_disable_engine to TtsEmotionTagger.MODE_OFF)
            add(R.string.tts_emotion_option_elevenlabs to TtsEmotionTagger.MODE_ELEVENLABS)
            add(R.string.tts_emotion_option_mimo to TtsEmotionTagger.MODE_MIMO)
            add(R.string.tts_emotion_option_style to TtsEmotionTagger.MODE_STYLE_VAR)
            if (fullMenu) add(R.string.tts_emotion_configure_model to null)
        }
        context?.selector(getString(title, engine.name), choices.map { getString(it.first) }) { _, index ->
            if (view == null || currentHttpTts?.id != engine.id) return@selector
            val mode = choices[index].second
            if (mode == null) {
                showDialogFragment(TtsEmotionLlmDialog())
            } else {
                saveEmotionMode(engine, mode)
            }
        }
    }

    private fun saveEmotionMode(engine: HttpTTS, mode: String) {
        io.legado.app.help.coroutine.Coroutine.async(context = IO) {
            val updated = appDb.runInTransaction<HttpTTS?> {
                val latest = appDb.httpTTSDao.get(engine.id) ?: return@runInTransaction null
                latest.copy(emotionTagMode = mode).also { appDb.httpTTSDao.insert(it) }
            }
            if (updated != null) {
                if (mode != TtsEmotionTagger.MODE_OFF) AppConfig.ttsEmotionEnabled = true
                ReadAloud.upReadAloudClass(true)
            }
            updated
        }.onSuccess { updated ->
            if (!isAdded || view == null) return@onSuccess
            if (updated == null) {
                toastOnUi(R.string.tts_engine_unavailable)
                upSpeakEngineSummary()
                return@onSuccess
            }
            if (currentHttpTts?.id == updated.id) currentHttpTts = updated
            upAiEmotionPillState()
            showEmotionConfirmation(updated)
        }.onError {
            if (isAdded) {
                toastOnUi(R.string.tts_save_engine_failed)
            }
        }
    }

    private fun showEmotionConfirmation(engine: HttpTTS) {
        when {
            engine.emotionTagMode == TtsEmotionTagger.MODE_OFF -> toastOnUi(R.string.tts_emotion_engine_disabled)
            !AppConfig.ttsEmotionEnabled -> toastOnUi(R.string.tts_emotion_disabled_toast)
            !TtsEmotionTagger.isConfigured() -> showDialogFragment(TtsEmotionLlmDialog())
            else -> {
                val label = requireContext().emotionModeLabel(engine.emotionTagMode)
                toastOnUi(getString(R.string.tts_emotion_enabled_toast, label))
            }
        }
    }

    private fun TextView.stylePill(active: Boolean) {
        val ctx = context
        val bg = ctx.bottomBackground
        val isLight = ColorUtils.isColorLight(bg)
        val textColor = ctx.getPrimaryTextColor(isLight)
        val accent = ctx.accentColor
        val tonalBg = UiStyleHelper.tonalSurfaceColor(bg)
        setTextColor(if (active && !AppConfig.isEInkMode) accent else textColor)
        background = if (AppConfig.isEInkMode) {
            null
        } else {
            UiStyleHelper.createRoundedCardDrawable(
                if (active) ColorUtils.withAlpha(accent, 0.16f) else tonalBg,
                15f,
                withStroke = !active
            )
        }
    }

    @SuppressLint("SetTextI18n")
    override fun upSpeakEngineSummary() {
        val owner = viewLifecycleOwnerLiveData.value ?: return
        summaryJob?.cancel()
        val snapshotBook = ReadBook.book
        val snapshotUrl = snapshotBook?.bookUrl
        summaryJob = owner.lifecycleScope.launch {
            val resolved = ReadAloud.resolveEffectiveEngine(snapshotBook)
            if (view == null || ReadBook.book?.bookUrl != snapshotUrl) return@launch
            currentHttpTts = resolved.httpTts
            upAiEmotionPillState()
            upTtsConcurrencyPillState()
            binding.tvTtsEngine.text = if (resolved.isBookOverride) {
                getString(R.string.tts_pill_book_bound, resolved.displayName)
            } else {
                "${resolved.displayName} ▾"
            }
        }
    }

    private fun upTimerText(timeMinute: Int) {
        if (timeMinute <= 0 && BaseReadAloudService.stopAfterChapter) {
            binding.tvTimer.text = "本章后停"
        } else if (timeMinute < 0) {
            binding.tvTimer.text = requireContext().getString(R.string.timer_m, 0)
        } else {
            binding.tvTimer.text = requireContext().getString(R.string.timer_m, timeMinute)
        }
    }

    @SuppressLint("SetTextI18n")
    private fun upTtsSpeechRateText(value: Int) {
        binding.tvTtsSpeedValue.text = ((value + 5) / 10f).toString()
    }

    private fun upTtsSpeechRate() {
        ReadAloud.upTtsSpeechRate(requireContext())
    }

    override fun onResume() {
        super.onResume()
        upSpeakEngineSummary()
    }

    override fun observeLiveBus() {
        observeEvent<Int>(EventBus.ALOUD_STATE) {
            upPlayState()
            upSpeakEngineSummary()
        }
        observeEvent<Int>(EventBus.READ_ALOUD_DS) {
            binding.seekTimer.progress = it.coerceAtLeast(0)
            upTimerText(it)
            upStopAfterChapterState()
        }
    }

    interface CallBack {
        fun showMenuBar()
        fun openChapterList()
        fun onClickReadAloud()
        fun finish()
    }
}
