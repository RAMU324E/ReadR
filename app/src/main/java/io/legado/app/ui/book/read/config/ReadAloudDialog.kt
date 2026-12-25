package io.legado.app.ui.book.read.config

import android.annotation.SuppressLint
import android.content.DialogInterface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.constant.EventBus
import io.legado.app.data.appDb
import io.legado.app.databinding.DialogReadAloudBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.dialogs.SelectItem
import io.legado.app.lib.dialogs.selector
import io.legado.app.lib.theme.UiStyleHelper
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.lib.theme.getPrimaryTextColor
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.widget.seekbar.SeekBarChangeListener
import io.legado.app.utils.*
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext


class ReadAloudDialog : BaseDialogFragment(R.layout.dialog_read_aloud),
    SpeakEngineDialog.CallBack {
    private val callBack: CallBack? get() = activity as? CallBack
    private val binding by viewBinding(DialogReadAloudBinding::bind)
    private var summaryJob: Job? = null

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
        tvTtsEngine.setOnClickListener {
            UiStyleHelper.performLightHaptic(it)
            showDialogFragment(SpeakEngineDialog())
        }
        tvStopAfterChapter.setOnClickListener {
            UiStyleHelper.performLightHaptic(it)
            toggleStopAfterChapter()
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
        val ctx = context ?: return
        val active = BaseReadAloudService.stopAfterChapter
        val bg = ctx.bottomBackground
        val isLight = ColorUtils.isColorLight(bg)
        val textColor = ctx.getPrimaryTextColor(isLight)
        val accent = ctx.accentColor
        val tonalBg = UiStyleHelper.tonalSurfaceColor(bg)
        binding.tvStopAfterChapter.run {
            text = if (active) "✓ 读完本章停止" else "读完本章停止"
            setTextColor(if (active) accent else textColor)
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