package io.legado.app.ui.book.read

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
import android.widget.FrameLayout
import android.widget.SeekBar
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.isGone
import androidx.core.view.isVisible
import io.legado.app.R
import io.legado.app.constant.EventBus
import io.legado.app.constant.PreferKey
import io.legado.app.databinding.ViewReadMenuBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.help.config.ThemeConfig
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.help.source.getSourceType
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.theme.Selector
import io.legado.app.lib.theme.UiStyleHelper
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.lib.theme.getPrimaryTextColor
import io.legado.app.lib.theme.primaryColor
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.model.ReadBook
import io.legado.app.ui.browser.WebViewActivity
import io.legado.app.ui.widget.seekbar.SeekBarChangeListener
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.ConstraintModify
import io.legado.app.utils.activity
import io.legado.app.utils.applyNavigationBarPadding
import io.legado.app.utils.dpToPx
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.gone
import io.legado.app.utils.invisible
import io.legado.app.utils.modifyBegin
import io.legado.app.utils.openUrl
import io.legado.app.utils.postEvent
import io.legado.app.utils.putPrefBoolean
import io.legado.app.utils.startActivity
import io.legado.app.utils.visible
import splitties.views.onClick
import splitties.views.onLongClick

/**
 * 阅读界面菜单
 */
class ReadMenu @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {
    var canShowMenu: Boolean = false
    private val callBack: CallBack get() = activity as CallBack
    private val binding = ViewReadMenuBinding.inflate(LayoutInflater.from(context), this, true)
    private var confirmSkipToChapter: Boolean = false
    private var isMenuOutAnimating = false
    private val immersiveMenu: Boolean
        get() = AppConfig.readBarStyleFollowPage && ReadBookConfig.durConfig.curBgType() == 0
    private var bgColor: Int = if (immersiveMenu) {
        kotlin.runCatching {
            Color.parseColor(ReadBookConfig.durConfig.curBgStr())
        }.getOrDefault(context.bottomBackground)
    } else {
        context.bottomBackground
    }
    private var textColor: Int = if (immersiveMenu) {
        ReadBookConfig.durConfig.curTextColor()
    } else {
        context.getPrimaryTextColor(ColorUtils.isColorLight(bgColor))
    }

    private var bottomBackgroundList: ColorStateList = Selector.colorBuild()
        .setDefaultColor(bgColor)
        .setPressedColor(ColorUtils.darkenColor(bgColor))
        .create()
    private var onMenuOutEnd: (() -> Unit)? = null
    private val showBrightnessView
        get() = context.getPrefBoolean(
            PreferKey.showBrightnessView,
            true
        )
    private val sourceMenu by lazy {
        PopupMenu(context, binding.tvSourceAction).apply {
            inflate(R.menu.book_read_source)
            setOnMenuItemClickListener {
                when (it.itemId) {
                    R.id.menu_login -> callBack.showLogin()
                    R.id.menu_chapter_pay -> callBack.payAction()
                    R.id.menu_edit_source -> callBack.openSourceEditActivity()
                    R.id.menu_disable_source -> callBack.disableSource()
                }
                true
            }
        }
    }

    init {
        initView()
        upBrightnessState()
        bindEvent()
    }

    private fun initView(reset: Boolean = false) = binding.run {
        if (AppConfig.isNightTheme) {
            fabNightTheme.setImageResource(R.drawable.ic_daytime)
        } else {
            fabNightTheme.setImageResource(R.drawable.ic_brightness)
        }
        if (immersiveMenu) {
            val lightTextColor = ColorUtils.withAlpha(ColorUtils.lightenColor(textColor), 0.75f)
            titleBar.setTextColor(textColor)
            titleBar.background = if (AppConfig.isEInkMode) {
                titleBar.background
            } else {
                UiStyleHelper.createHairlineBottomBarDrawable(bgColor)
            }
            titleBar.setColorFilter(textColor)
            tvChapterName.setTextColor(lightTextColor)
            tvChapterUrl.setTextColor(lightTextColor)
        } else if (reset) {
            val topBg = context.primaryColor
            val topText = context.primaryTextColor
            titleBar.setTextColor(topText)
            titleBar.background = if (AppConfig.isEInkMode) {
                titleBar.background
            } else {
                UiStyleHelper.createHairlineBottomBarDrawable(topBg)
            }
            titleBar.setColorFilter(topText)
            tvChapterName.setTextColor(topText)
            tvChapterUrl.setTextColor(topText)
        } else if (!AppConfig.isEInkMode) {
            titleBar.background = UiStyleHelper.createHairlineBottomBarDrawable(context.primaryColor)
        }
        llBrightness.background = null
        llBrightness.elevation = 0f
        if (AppConfig.isEInkMode) {
            titleBar.setBackgroundResource(R.drawable.bg_eink_border_bottom)
            llBottomBg.setBackgroundResource(R.drawable.bg_eink_border_top)
            llBottomBg.elevation = 0f
        } else {
            llBottomBg.background = UiStyleHelper.createRoundedCardDrawable(bgColor, 22f)
            llBottomBg.elevation = 2f.dpToPx()
        }
        val pillFill = UiStyleHelper.tonalSurfaceColor(bgColor)
        val nightPillFill = if (AppConfig.isEInkMode) {
            Color.WHITE
        } else {
            ColorUtils.withAlpha(context.accentColor, 0.14f)
        }
        fabSearch.background = UiStyleHelper.createRoundedCardDrawable(pillFill, 12f, withStroke = false)
        fabSearch.setColorFilter(textColor)
        fabAutoPage.background = UiStyleHelper.createRoundedCardDrawable(pillFill, 12f, withStroke = false)
        fabAutoPage.setColorFilter(textColor)
        fabReplaceRule.background = UiStyleHelper.createRoundedCardDrawable(pillFill, 12f, withStroke = false)
        fabReplaceRule.setColorFilter(textColor)
        fabNightTheme.background = UiStyleHelper.createRoundedCardDrawable(nightPillFill, 12f, withStroke = false)
        fabNightTheme.setColorFilter(if (AppConfig.isEInkMode) textColor else context.accentColor)
        UiStyleHelper.applyPressFeedback(fabSearch, 0.94f)
        UiStyleHelper.applyPressFeedback(fabAutoPage, 0.94f)
        UiStyleHelper.applyPressFeedback(fabReplaceRule, 0.94f)
        UiStyleHelper.applyPressFeedback(fabNightTheme, 0.94f)
        UiStyleHelper.applyPressFeedback(llCatalog, 0.94f)
        UiStyleHelper.applyPressFeedback(llReadAloud, 0.94f)
        UiStyleHelper.applyPressFeedback(llFont, 0.94f)
        UiStyleHelper.applyPressFeedback(llSetting, 0.94f)
        tvPre.setTextColor(textColor)
        tvNext.setTextColor(textColor)
        ivCatalog.setColorFilter(textColor, PorterDuff.Mode.SRC_IN)
        tvCatalog.setTextColor(textColor)
        ivReadAloud.setColorFilter(textColor, PorterDuff.Mode.SRC_IN)
        tvReadAloud.setTextColor(textColor)
        ivFont.setColorFilter(textColor, PorterDuff.Mode.SRC_IN)
        tvFont.setTextColor(textColor)
        ivSetting.setColorFilter(textColor, PorterDuff.Mode.SRC_IN)
        tvSetting.setTextColor(textColor)
        vwBrightnessPosAdjust.setColorFilter(ColorUtils.withAlpha(textColor, 0.72f), PorterDuff.Mode.SRC_IN)
        tvPaperLabel.setTextColor(ColorUtils.withAlpha(textColor, 0.68f))
        llPaperSwatches.isGone = AppConfig.isEInkMode
        upPaperSwatches()
        llBrightness.setOnClickListener(null)
        seekBrightness.post {
            seekBrightness.progress = AppConfig.readBrightness
        }
        if (AppConfig.showReadTitleBarAddition) {
            titleBarAddition.visible()
        } else {
            titleBarAddition.gone()
        }
        upBrightnessVwPos()
        /**
         * 确保视图不被导航栏遮挡
         */
        applyNavigationBarPadding()
    }

    fun reset() {
        upColorConfig()
        initView(true)
    }

    fun refreshMenuColorFilter() {
        if (immersiveMenu) {
            binding.titleBar.setColorFilter(textColor)
        }
    }

    private fun upColorConfig() {
        bgColor = if (immersiveMenu) {
            kotlin.runCatching {
                Color.parseColor(ReadBookConfig.durConfig.curBgStr())
            }.getOrDefault(context.bottomBackground)
        } else {
            context.bottomBackground
        }
        textColor = if (immersiveMenu) {
            ReadBookConfig.durConfig.curTextColor()
        } else {
            context.getPrimaryTextColor(ColorUtils.isColorLight(bgColor))
        }
        bottomBackgroundList = Selector.colorBuild()
            .setDefaultColor(bgColor)
            .setPressedColor(ColorUtils.darkenColor(bgColor))
            .create()
    }

    fun upBrightnessState() {
        val isAuto = brightnessAuto()
        if (isAuto) {
            binding.ivBrightnessAuto.setColorFilter(context.accentColor)
        } else {
            binding.ivBrightnessAuto.setColorFilter(ColorUtils.withAlpha(textColor, 0.45f))
        }
        binding.seekBrightness.isEnabled = true
        binding.seekBrightness.alpha = if (isAuto) 0.55f else 1.0f
        setScreenBrightness(AppConfig.readBrightness.toFloat())
    }

    /**
     * 设置屏幕亮度
     */
    fun setScreenBrightness(value: Float) {
        activity?.run {
            var brightness = BRIGHTNESS_OVERRIDE_NONE
            if (!brightnessAuto() && value != BRIGHTNESS_OVERRIDE_NONE) {
                brightness = value
                if (brightness < 1f) brightness = 1f
                brightness /= 255f
            }
            val params = window.attributes
            params.screenBrightness = brightness
            window.attributes = params
        }
    }

    fun runMenuIn(anim: Boolean = !AppConfig.isEInkMode) {
        callBack.onMenuShow()
        isMenuOutAnimating = false
        binding.titleBar.animate().cancel()
        binding.bottomMenu.animate().cancel()
        this.visible()
        binding.titleBar.visible()
        binding.bottomMenu.visible()
        upPaperSwatches()
        UiStyleHelper.performLightHaptic(this)
        onMenuInStart()
        if (anim) {
            val topSlide = -(binding.titleBar.height.takeIf { it > 0 }?.toFloat() ?: 140f)
            val bottomSlide = (binding.bottomMenu.height.takeIf { it > 0 }?.toFloat() ?: 260f) * 0.28f
            binding.titleBar.translationY = topSlide
            binding.titleBar.alpha = 0f
            binding.bottomMenu.translationY = bottomSlide
            binding.bottomMenu.alpha = 0f
            binding.titleBar.animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(175L)
                .setInterpolator(UiStyleHelper.easeOutInterpolator)
                .withEndAction { onMenuInEnd() }
                .start()
            binding.bottomMenu.animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(185L)
                .setInterpolator(UiStyleHelper.easeOutInterpolator)
                .start()
        } else {
            binding.titleBar.translationY = 0f
            binding.titleBar.alpha = 1f
            binding.bottomMenu.translationY = 0f
            binding.bottomMenu.alpha = 1f
            onMenuInEnd()
        }
    }

    fun runMenuOut(anim: Boolean = !AppConfig.isEInkMode, onMenuOutEnd: (() -> Unit)? = null) {
        if (isMenuOutAnimating) {
            return
        }
        callBack.onMenuHide()
        this.onMenuOutEnd = onMenuOutEnd
        if (this.isVisible) {
            isMenuOutAnimating = true
            binding.vwMenuBg.setOnClickListener(null)
            binding.titleBar.animate().cancel()
            binding.bottomMenu.animate().cancel()
            if (anim) {
                val topSlide = -(binding.titleBar.height.takeIf { it > 0 }?.toFloat() ?: 140f)
                val bottomSlide = (binding.bottomMenu.height.takeIf { it > 0 }?.toFloat() ?: 260f) * 0.26f
                binding.titleBar.animate()
                    .translationY(topSlide)
                    .alpha(0f)
                    .setDuration(135L)
                    .setInterpolator(UiStyleHelper.easeInInterpolator)
                    .start()
                binding.bottomMenu.animate()
                    .translationY(bottomSlide)
                    .alpha(0f)
                    .setDuration(140L)
                    .setInterpolator(UiStyleHelper.easeInInterpolator)
                    .withEndAction { finishMenuOut() }
                    .start()
            } else {
                finishMenuOut()
            }
        }
    }

    private fun onMenuInStart() {
        binding.tvSourceAction.text =
            ReadBook.bookSource?.bookSourceName ?: context.getString(R.string.book_source)
        binding.tvSourceAction.isGone = ReadBook.isLocalBook
        callBack.upSystemUiVisibility()
        binding.llBrightness.visible(showBrightnessView)
    }

    private fun onMenuInEnd() {
        binding.vwMenuBg.setOnClickListener { runMenuOut() }
        callBack.upSystemUiVisibility()
        if (!LocalConfig.readMenuHelpVersionIsLast) {
            callBack.showHelp()
        }
    }

    private fun finishMenuOut() {
        this@ReadMenu.invisible()
        binding.titleBar.invisible()
        binding.bottomMenu.invisible()
        binding.titleBar.translationY = 0f
        binding.titleBar.alpha = 1f
        binding.bottomMenu.translationY = 0f
        binding.bottomMenu.alpha = 1f
        canShowMenu = false
        isMenuOutAnimating = false
        onMenuOutEnd?.invoke()
        callBack.upSystemUiVisibility()
    }

    private fun upPaperSwatches() = binding.run {
        if (AppConfig.isEInkMode) return@run
        val isNight = AppConfig.isNightTheme
        val curBg = ReadBookConfig.durConfig.curBgStr().uppercase()
        val accent = context.accentColor
        val ringBorder = UiStyleHelper.hairlineColor(bgColor)
        dotPaperWarm.background = UiStyleHelper.createColorDotDrawable(
            Color.parseColor("#F6F3EC"),
            !isNight && curBg == "#F6F3EC",
            accent,
            ringBorder
        )
        dotPaperWhite.background = UiStyleHelper.createColorDotDrawable(
            Color.parseColor("#FFFFFF"),
            !isNight && curBg == "#FFFFFF",
            accent,
            ringBorder
        )
        dotPaperParchment.background = UiStyleHelper.createColorDotDrawable(
            Color.parseColor("#EFE5CF"),
            !isNight && curBg == "#EFE5CF",
            accent,
            ringBorder
        )
        dotPaperNight.background = UiStyleHelper.createColorDotDrawable(
            Color.parseColor("#0F0F11"),
            isNight,
            accent,
            ringBorder
        )
    }

    private fun applyQuickPaperPreset(bgHex: String, textHex: String, night: Boolean) {
        UiStyleHelper.performLightHaptic(this)
        val needToggleNight = AppConfig.isNightTheme != night
        if (needToggleNight) {
            AppConfig.isNightTheme = night
        }
        ReadBookConfig.durConfig.setCurBg(0, bgHex)
        ReadBookConfig.durConfig.setCurTextColor(Color.parseColor(textHex))
        ReadBookConfig.durConfig.setCurStatusIconDark(!night)
        ReadBookConfig.save()
        if (needToggleNight) {
            ThemeConfig.applyDayNight(context)
        } else {
            postEvent(EventBus.UP_CONFIG, arrayListOf(0, 1, 2, 5))
            if (AppConfig.readBarStyleFollowPage) {
                postEvent(EventBus.UPDATE_READ_ACTION_BAR, true)
            }
            upPaperSwatches()
        }
    }

    private fun brightnessAuto(): Boolean {
        return context.getPrefBoolean("brightnessAuto", true) || !showBrightnessView
    }

    private fun bindEvent() = binding.run {
        vwMenuBg.setOnClickListener { runMenuOut() }
        titleBar.toolbar.setOnClickListener {
            callBack.openBookInfoActivity()
        }
        val chapterViewClickListener = OnClickListener {
            if (ReadBook.isLocalBook) {
                return@OnClickListener
            }
            if (AppConfig.readUrlInBrowser) {
                context.openUrl(tvChapterUrl.text.toString().substringBefore(",{"))
            } else {
                Coroutine.async {
                    context.startActivity<WebViewActivity> {
                        val url = tvChapterUrl.text.toString()
                        val bookSource = ReadBook.bookSource
                        putExtra("title", tvChapterName.text)
                        putExtra("url", url)
                        putExtra("sourceOrigin", bookSource?.bookSourceUrl)
                        putExtra("sourceName", bookSource?.bookSourceName)
                        putExtra("sourceType", bookSource?.getSourceType())
                    }
                }
            }
        }
        val chapterViewLongClickListener = OnLongClickListener {
            if (ReadBook.isLocalBook) {
                return@OnLongClickListener true
            }
            context.alert(R.string.open_fun) {
                setMessage(R.string.use_browser_open)
                okButton {
                    AppConfig.readUrlInBrowser = true
                }
                noButton {
                    AppConfig.readUrlInBrowser = false
                }
            }
            true
        }
        tvChapterName.setOnClickListener(chapterViewClickListener)
        tvChapterName.setOnLongClickListener(chapterViewLongClickListener)
        tvChapterUrl.setOnClickListener(chapterViewClickListener)
        tvChapterUrl.setOnLongClickListener(chapterViewLongClickListener)
        //书源操作
        tvSourceAction.onClick {
            sourceMenu.menu.findItem(R.id.menu_login).isVisible =
                !ReadBook.bookSource?.loginUrl.isNullOrEmpty()
            sourceMenu.menu.findItem(R.id.menu_chapter_pay).isVisible =
                !ReadBook.bookSource?.loginUrl.isNullOrEmpty()
                        && ReadBook.curTextChapter?.isVip == true
                        && ReadBook.curTextChapter?.isPay != true
            sourceMenu.show()
        }
        //亮度跟随
        ivBrightnessAuto.setOnClickListener {
            context.putPrefBoolean("brightnessAuto", !brightnessAuto())
            upBrightnessState()
        }
        //亮度调节：拖动滑块自动切为手动亮度，无需先点关闭 A 图标
        seekBrightness.setOnSeekBarChangeListener(object : SeekBarChangeListener {

            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    if (brightnessAuto()) {
                        context.putPrefBoolean("brightnessAuto", false)
                        binding.ivBrightnessAuto.setColorFilter(ColorUtils.withAlpha(textColor, 0.45f))
                        binding.seekBrightness.alpha = 1.0f
                    }
                    setScreenBrightness(progress.toFloat())
                }
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                AppConfig.readBrightness = seekBar.progress
            }

        })
        vwBrightnessPosAdjust.setOnClickListener(null)
        //阅读进度
        seekReadPage.setOnSeekBarChangeListener(object : SeekBarChangeListener {

            override fun onStartTrackingTouch(seekBar: SeekBar) {
                binding.vwMenuBg.setOnClickListener(null)
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                binding.vwMenuBg.setOnClickListener { runMenuOut() }
                when (AppConfig.progressBarBehavior) {
                    "page" -> ReadBook.skipToPage(seekBar.progress)
                    "chapter" -> {
                        if (confirmSkipToChapter) {
                            callBack.skipToChapter(seekBar.progress)
                        } else {
                            context.alert("章节跳转确认", "确定要跳转章节吗？") {
                                yesButton {
                                    confirmSkipToChapter = true
                                    callBack.skipToChapter(seekBar.progress)
                                }
                                noButton {
                                    upSeekBar()
                                }
                                onCancelled {
                                    upSeekBar()
                                }
                            }
                        }
                    }
                }
            }

        })

        //搜索
        fabSearch.setOnClickListener {
            runMenuOut {
                callBack.openSearchActivity(null)
            }
        }

        //自动翻页
        fabAutoPage.setOnClickListener {
            runMenuOut {
                callBack.autoPage()
            }
        }

        //替换
        fabReplaceRule.setOnClickListener { callBack.openReplaceRule() }

        //快捷纸色预设圆点
        dotPaperWarm.setOnClickListener {
            applyQuickPaperPreset("#F6F3EC", "#1F1D1A", night = false)
        }
        dotPaperWhite.setOnClickListener {
            applyQuickPaperPreset("#FFFFFF", "#1A1A1A", night = false)
        }
        dotPaperParchment.setOnClickListener {
            applyQuickPaperPreset("#EFE5CF", "#352B1E", night = false)
        }
        dotPaperNight.setOnClickListener {
            applyQuickPaperPreset("#0F0F11", "#C8C4BC", night = true)
        }

        //夜间模式
        fabNightTheme.setOnClickListener {
            UiStyleHelper.performLightHaptic(it)
            AppConfig.isNightTheme = !AppConfig.isNightTheme
            ThemeConfig.applyDayNight(context)
        }

        //上一章
        tvPre.setOnClickListener { ReadBook.moveToPrevChapter(upContent = true, toLast = false) }

        //下一章
        tvNext.setOnClickListener { ReadBook.moveToNextChapter(true) }

        //目录
        llCatalog.setOnClickListener {
            runMenuOut {
                callBack.openChapterList()
            }
        }

        //朗读：单击先打开朗读控制面板（不直接开播，便于先切换 TTS/调语速）；长按直接开始/暂停朗读
        llReadAloud.setOnClickListener {
            runMenuOut {
                callBack.showReadAloudDialog()
            }
        }
        llReadAloud.onLongClick {
            runMenuOut {
                callBack.onClickReadAloud()
            }
        }
        //界面
        llFont.setOnClickListener {
            runMenuOut {
                callBack.showReadStyle()
            }
        }

        //设置
        llSetting.setOnClickListener {
            runMenuOut {
                callBack.showMoreSetting()
            }
        }
    }

    fun upBookView() {
        binding.titleBar.title = ReadBook.book?.name
        ReadBook.curTextChapter?.let {
            binding.tvChapterName.text = it.title
            binding.tvChapterName.visible()
            if (!ReadBook.isLocalBook) {
                binding.tvChapterUrl.text = it.chapter.getAbsoluteURL()
                binding.tvChapterUrl.visible()
            } else {
                binding.tvChapterUrl.gone()
            }
            upSeekBar()
            binding.tvPre.isEnabled = ReadBook.durChapterIndex != 0
            binding.tvNext.isEnabled = ReadBook.durChapterIndex != ReadBook.simulatedChapterSize - 1
        } ?: let {
            binding.tvChapterName.gone()
            binding.tvChapterUrl.gone()
        }
    }

    fun upSeekBar() {
        binding.seekReadPage.apply {
            when (AppConfig.progressBarBehavior) {
                "page" -> {
                    ReadBook.curTextChapter?.let {
                        max = it.pageSize.minus(1)
                        progress = ReadBook.durPageIndex
                    }
                }

                "chapter" -> {
                    max = ReadBook.simulatedChapterSize - 1
                    progress = ReadBook.durChapterIndex
                }
            }
        }
    }

    fun setSeekPage(seek: Int) {
        binding.seekReadPage.progress = seek
    }

    fun setAutoPage(autoPage: Boolean) = binding.run {
        if (autoPage) {
            fabAutoPage.setImageResource(R.drawable.ic_auto_page_stop)
            fabAutoPage.contentDescription = context.getString(R.string.auto_next_page_stop)
        } else {
            fabAutoPage.setImageResource(R.drawable.ic_auto_page)
            fabAutoPage.contentDescription = context.getString(R.string.auto_next_page)
        }
        fabAutoPage.setColorFilter(textColor)
    }

    private fun upBrightnessVwPos() {
        // Brightness control is integrated cleanly inside the bottom card.
    }

    interface CallBack {
        fun autoPage()
        fun openReplaceRule()
        fun openChapterList()
        fun openSearchActivity(searchWord: String?)
        fun openSourceEditActivity()
        fun openBookInfoActivity()
        fun showReadStyle()
        fun showMoreSetting()
        fun showReadAloudDialog()
        fun upSystemUiVisibility()
        fun onClickReadAloud()
        fun showHelp()
        fun showLogin()
        fun payAction()
        fun disableSource()
        fun skipToChapter(index: Int)
        fun onMenuShow()
        fun onMenuHide()
    }

}
