package io.legado.app.ui.book.read.config

import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.Toolbar
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.fragment.app.viewModels
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.data.entities.HttpTTS
import io.legado.app.databinding.DialogHttpTtsEditBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.theme.UiStyleHelper
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.lib.theme.primaryColor
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.service.HttpTtsFormCodec
import io.legado.app.service.HttpTtsFormCodec.AuthMode
import io.legado.app.service.HttpTtsFormCodec.HttpMethod
import io.legado.app.service.HttpTtsFormCodec.TtsFormState
import io.legado.app.service.TtsEmotionTagger
import io.legado.app.ui.about.AppLogDialog
import io.legado.app.ui.login.SourceLoginActivity
import io.legado.app.ui.widget.code.addJsPattern
import io.legado.app.ui.widget.code.addJsonPattern
import io.legado.app.ui.widget.code.addLegadoPattern
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.GSON
import io.legado.app.utils.applyNavigationBarPadding
import io.legado.app.utils.applyTint
import io.legado.app.utils.dpToPx
import io.legado.app.utils.getCompatColor
import io.legado.app.utils.sendToClip
import io.legado.app.utils.setLayout
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.showHelp
import io.legado.app.utils.startActivity
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding

class HttpTtsEditDialog() : BaseDialogFragment(R.layout.dialog_http_tts_edit, true),
    Toolbar.OnMenuItemClickListener {

    constructor(id: Long) : this() {
        arguments = Bundle().apply {
            putLong("id", id)
        }
    }

    private val binding by viewBinding(DialogHttpTtsEditBinding::bind)
    private val viewModel by viewModels<HttpTtsEditViewModel>()

    private var rawMode = false
    private var curMethod = HttpMethod.POST
    private var curAuthMode = AuthMode.NONE
    private var emotionTagMode = TtsEmotionTagger.MODE_OFF
    private var preservedExtraOptions = ""
    private var formReady = false

    override fun onStart() {
        super.onStart()
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    override fun onDestroyView() {
        viewModel.stopPreview()
        super.onDestroyView()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!formReady) return
        viewModel.id?.let { outState.putLong("engineId", it) }
        outState.putString("emotionTagMode", emotionTagMode)
        outState.putString("authMode", curAuthMode.name)
        outState.putString("method", curMethod.name)
        outState.putString("extraOptions", preservedExtraOptions)
        outState.putBoolean("rawMode", rawMode)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        initAppearance()
        initCodeEditors()
        initPresetsBar()
        initInteractions()
        initMenu()
        // Android restores the EditTexts (including style options); keep their matching selectors.
        if (savedInstanceState != null && savedInstanceState.containsKey("emotionTagMode")) {
            if (savedInstanceState.containsKey("engineId")) {
                viewModel.id = savedInstanceState.getLong("engineId")
            }
            emotionTagMode = TtsEmotionTagger.normalizeMode(savedInstanceState.getString("emotionTagMode"))
            savedInstanceState.getString("authMode")?.let { curAuthMode = AuthMode.valueOf(it) }
            savedInstanceState.getString("method")?.let { curMethod = HttpMethod.valueOf(it) }
            preservedExtraOptions = savedInstanceState.getString("extraOptions").orEmpty()
            setRawMode(savedInstanceState.getBoolean("rawMode"))
            formReady = true
            return
        }
        viewModel.initData(arguments) { existing ->
            if (existing != null) {
                initView(existing)
            } else {
                // Default new engine to clean modern POST form
                applyFormState(
                    TtsFormState(
                        method = HttpMethod.POST,
                        authMode = AuthMode.BEARER,
                        contentType = "audio/wav"
                    ),
                    enterRawMode = false
                )
            }
            formReady = true
        }
    }

    private fun initAppearance() = binding.run {
        val canvas = requireContext().backgroundColor
        val cardSurface = UiStyleHelper.cardSurfaceColor(canvas)
        val accent = requireContext().accentColor
        val tonal = UiStyleHelper.tonalSurfaceColor(canvas)
        val primaryText = requireContext().primaryTextColor

        vwBg.setBackgroundColor(canvas)
        toolBar.setBackgroundColor(primaryColor)
        toolBar.setNavigationOnClickListener { dismissAllowingStateLoss() }
        llBottomActions.applyNavigationBarPadding()
        llBottomActions.background = if (AppConfig.isEInkMode) {
            null
        } else {
            UiStyleHelper.createHairlineTopBarDrawable(canvas)
        }

        val cardViews = listOf(cardBasic, cardAuthFormat, cardBody, cardEmotion, cardAdvanced)
        cardViews.forEach { card ->
            card.background = if (AppConfig.isEInkMode) {
                null
            } else {
                UiStyleHelper.createRoundedCardDrawable(cardSurface, 15f, withStroke = true)
            }
        }

        btnTestTts.background = UiStyleHelper.createRoundedCardDrawable(tonal, 12f, withStroke = true)
        btnTestTts.setTextColor(primaryText)
        btnCloneTts.background = UiStyleHelper.createRoundedCardDrawable(tonal, 12f, withStroke = true)
        btnCloneTts.setTextColor(primaryText)
        btnSaveTts.background = UiStyleHelper.createRoundedCardDrawable(accent, 12f, withStroke = false)

        listOf(chipInsertText, chipInsertSpeed, chipInsertStyle, chipFormatJson).forEach { chip ->
            chip.background = UiStyleHelper.createRoundedCardDrawable(tonal, 12f, withStroke = false)
            chip.setTextColor(accent)
        }
    }

    private fun initCodeEditors() = binding.run {
        tvUrl.run {
            addLegadoPattern()
            addJsonPattern()
            addJsPattern()
        }
        etBody.run {
            addLegadoPattern()
            addJsonPattern()
        }
        etExtraHeaders.addJsonPattern()
        tvLoginUrl.run {
            addLegadoPattern()
            addJsonPattern()
            addJsPattern()
        }
        tvLoginUi.addJsonPattern()
        tvLoginCheckJs.addJsPattern()
        tvHeaders.run {
            addLegadoPattern()
            addJsonPattern()
            addJsPattern()
        }
    }

    private fun initPresetsBar() = binding.run {
        val ctx = requireContext()
        val cardSurface = UiStyleHelper.cardSurfaceColor(ctx.backgroundColor)
        val primaryText = ctx.primaryTextColor
        llPresets.removeAllViews()
        HttpTtsFormCodec.presets.forEach { preset ->
            val chip = TextView(ctx).apply {
                text = preset.label
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(primaryText)
                background = UiStyleHelper.createRoundedCardDrawable(cardSurface, 14f, withStroke = true)
                setPadding(12.dpToPx(), 0, 12.dpToPx(), 0)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    30.dpToPx()
                ).apply {
                    marginEnd = 8.dpToPx()
                }
                setOnClickListener {
                    UiStyleHelper.performLightHaptic(it)
                    val existingKey = etApiKey.text?.toString()?.trim().orEmpty()
                    val mergedState = if (preset.state.authMode != AuthMode.NONE && existingKey.isNotEmpty()) {
                        preset.state.copy(apiKey = existingKey)
                    } else {
                        preset.state
                    }
                    if (tvName.text.isNullOrBlank()) {
                        tvName.setText(preset.defaultName)
                    }
                    applyFormState(mergedState, enterRawMode = false)
                    toastOnUi("已填充「${preset.label}」模板")
                }
            }
            llPresets.addView(chip)
        }
    }

    private fun initInteractions() = binding.run {
        btnToggleRaw.setOnClickListener {
            UiStyleHelper.performLightHaptic(it)
            if (rawMode) {
                // Raw -> Form
                val parsed = HttpTtsFormCodec.parse(
                    tvUrl.text?.toString(),
                    tvHeaders.text?.toString(),
                    tvContentType.text?.toString()
                )
                if (parsed.isComplexRaw) {
                    toastOnUi("包含 JS 脚本或特殊格式，建议继续在原始模式编辑")
                } else {
                    applyFormState(parsed, enterRawMode = false)
                }
            } else {
                // Form -> Raw
                val extraHeadersErr = HttpTtsFormCodec.validateJsonObject(
                    etExtraHeaders.text?.toString().orEmpty()
                )
                if (extraHeadersErr != null) {
                    toastOnUi("额外请求头 $extraHeadersErr")
                    return@setOnClickListener
                }
                val (compiledUrl, compiledHeader) = compileFormToUrlAndHeader()
                tvUrl.setText(compiledUrl)
                tvHeaders.setText(compiledHeader.orEmpty())
                setRawMode(true)
            }
        }

        chipMethodPost.setOnClickListener {
            UiStyleHelper.performLightHaptic(it)
            curMethod = HttpMethod.POST
            updateSelectionChips()
        }
        chipMethodGet.setOnClickListener {
            UiStyleHelper.performLightHaptic(it)
            curMethod = HttpMethod.GET
            updateSelectionChips()
        }

        fun TextView.selectAuth(mode: AuthMode) = setOnClickListener {
            UiStyleHelper.performLightHaptic(it)
            curAuthMode = mode
            updateSelectionChips()
        }
        chipAuthNone.selectAuth(AuthMode.NONE)
        chipAuthBearer.selectAuth(AuthMode.BEARER)
        chipAuthApikey.selectAuth(AuthMode.API_KEY)
        chipAuthXiApiKey.selectAuth(AuthMode.XI_API_KEY)

        fun TextView.selectEmotion(mode: String) = setOnClickListener {
            UiStyleHelper.performLightHaptic(it)
            emotionTagMode = mode
            updateSelectionChips()
        }
        chipEmotionOff.selectEmotion(TtsEmotionTagger.MODE_OFF)
        chipEmotionElevenlabs.selectEmotion(TtsEmotionTagger.MODE_ELEVENLABS)
        chipEmotionMimo.selectEmotion(TtsEmotionTagger.MODE_MIMO)
        chipEmotionStyleVar.selectEmotion(TtsEmotionTagger.MODE_STYLE_VAR)

        chipCtWav.setOnClickListener { setContentTypeQuick("audio/wav") }
        chipCtMp3.setOnClickListener { setContentTypeQuick("audio/mpeg") }
        chipCtOgg.setOnClickListener { setContentTypeQuick("audio/ogg") }
        chipCtAuto.setOnClickListener { setContentTypeQuick("") }

        chipInsertText.setOnClickListener {
            UiStyleHelper.performLightHaptic(it)
            insertAtCursor(etBody, "{{JSON.stringify(speakText)}}")
        }
        chipInsertSpeed.setOnClickListener {
            UiStyleHelper.performLightHaptic(it)
            insertAtCursor(etBody, "{{speakSpeed}}")
        }
        chipInsertStyle.setOnClickListener {
            UiStyleHelper.performLightHaptic(it)
            insertAtCursor(etBody, "{{JSON.stringify(speakStyle)}}")
        }
        chipFormatJson.setOnClickListener {
            UiStyleHelper.performLightHaptic(it)
            val raw = etBody.text?.toString().orEmpty()
            val formatted = HttpTtsFormCodec.formatJsonPretty(raw)
            if (formatted == raw && raw.isNotBlank()) {
                toastOnUi("不是标准 JSON，未格式化")
            } else {
                etBody.setText(formatted)
            }
        }

        llAdvancedToggle.setOnClickListener {
            val nextVisible = !llAdvancedSection.isVisible
            llAdvancedSection.isVisible = nextVisible
            ivAdvancedArrow.animate()
                .rotation(if (nextVisible) 90f else 0f)
                .setDuration(150L)
                .start()
        }

        btnTestTts.setOnClickListener {
            UiStyleHelper.performLightHaptic(it)
            val data = dataFromView()
            viewModel.testSpeak(
                httpTTS = data,
                onStart = {
                    btnTestTts.isEnabled = false
                    btnTestTts.text = "请求中..."
                },
                onPlaying = { elapsedMs, size ->
                    if (!isAdded) return@testSpeak
                    btnTestTts.isEnabled = true
                    btnTestTts.text = "试听测试"
                    val kb = (size / 1024).coerceAtLeast(1)
                    toastOnUi("试听播放中 (${elapsedMs}ms · ${kb}KB)")
                },
                onError = { err ->
                    if (!isAdded) return@testSpeak
                    btnTestTts.isEnabled = true
                    btnTestTts.text = "试听测试"
                    alert("试听失败") {
                        setMessage(err)
                        okButton()
                    }
                }
            )
        }

        btnCloneTts.setOnClickListener {
            UiStyleHelper.performLightHaptic(it)
            val data = dataFromView()
            viewModel.saveAsClone(data) { cloned ->
                tvName.setText(cloned.name)
                toastOnUi("已另存为「${cloned.name}」，可继续修改音色")
            }
        }

        btnSaveTts.setOnClickListener {
            UiStyleHelper.performLightHaptic(it)
            saveCurrentEngine()
        }
    }

    private fun setContentTypeQuick(ct: String) {
        UiStyleHelper.performLightHaptic(binding.tvContentType)
        binding.tvContentType.setText(ct)
        updateContentTypeChips()
    }

    private fun insertAtCursor(editText: android.widget.EditText, snippet: String) {
        val start = editText.selectionStart.coerceAtLeast(0)
        val end = editText.selectionEnd.coerceAtLeast(0)
        val lo = minOf(start, end)
        val hi = maxOf(start, end)
        editText.text?.replace(lo, hi, snippet)
        editText.requestFocus()
    }

    fun initMenu() {
        binding.toolBar.inflateMenu(R.menu.speak_engine_edit)
        binding.toolBar.menu.applyTint(requireContext())
        binding.toolBar.setOnMenuItemClickListener(this)
    }

    fun initView(httpTTS: HttpTTS) {
        binding.tvName.setText(httpTTS.name)
        binding.tvUrl.setText(httpTTS.url)
        binding.tvContentType.setText(httpTTS.contentType)
        binding.tvConcurrentRate.setText(httpTTS.concurrentRate)
        binding.tvLoginUrl.setText(httpTTS.loginUrl)
        binding.tvLoginUi.setText(httpTTS.loginUi)
        binding.tvLoginCheckJs.setText(httpTTS.loginCheckJs)
        binding.tvHeaders.setText(httpTTS.header)
        emotionTagMode = TtsEmotionTagger.normalizeMode(httpTTS.emotionTagMode)
        binding.etEmotionStyles.setText(httpTTS.emotionStyleOptions)

        val parsed = HttpTtsFormCodec.parse(httpTTS.url, httpTTS.header, httpTTS.contentType)
        applyFormState(parsed, enterRawMode = parsed.isComplexRaw)
    }

    private fun applyFormState(state: TtsFormState, enterRawMode: Boolean) = binding.run {
        curMethod = state.method
        curAuthMode = state.authMode
        preservedExtraOptions = state.extraOptionsJson
        etEndpoint.setText(state.endpoint)
        etBody.setText(state.body)
        etApiKey.setText(state.apiKey)
        tvContentType.setText(state.contentType)
        etExtraHeaders.setText(state.extraHeadersJson)
        setRawMode(enterRawMode)
    }

    private fun setRawMode(enabled: Boolean) = binding.run {
        rawMode = enabled
        llRawContainer.isVisible = enabled
        llFormEndpoint.isGone = enabled
        cardAuthFormat.isGone = enabled
        cardBody.isGone = enabled || curMethod == HttpMethod.GET
        tilExtraHeaders.isGone = enabled
        btnToggleRaw.text = if (enabled) "返回表单" else "原始模式"
        updateSelectionChips()
    }

    private fun updateSelectionChips() = binding.run {
        val ctx = requireContext()
        val accent = ctx.accentColor
        val activeBg = ColorUtils.withAlpha(accent, 0.16f)
        val normalBg = UiStyleHelper.tonalSurfaceColor(ctx.backgroundColor)
        val normalText = ctx.getCompatColor(R.color.secondaryText)

        fun styleChip(view: TextView, selected: Boolean) {
            view.isSelected = selected
            if (AppConfig.isEInkMode) {
                view.background = UiStyleHelper.createRoundedCardDrawable(
                    if (selected) Color.BLACK else Color.WHITE, 4f
                )
                view.setTextColor(if (selected) Color.WHITE else Color.BLACK)
                return
            }
            view.background = UiStyleHelper.createRoundedCardDrawable(
                if (selected) activeBg else normalBg,
                13f,
                withStroke = false
            )
            view.setTextColor(if (selected) accent else normalText)
        }

        styleChip(btnToggleRaw, rawMode)
        styleChip(chipMethodPost, curMethod == HttpMethod.POST)
        styleChip(chipMethodGet, curMethod == HttpMethod.GET)
        cardBody.isGone = rawMode || curMethod == HttpMethod.GET

        styleChip(chipAuthNone, curAuthMode == AuthMode.NONE)
        styleChip(chipAuthBearer, curAuthMode == AuthMode.BEARER)
        styleChip(chipAuthApikey, curAuthMode == AuthMode.API_KEY)
        styleChip(chipAuthXiApiKey, curAuthMode == AuthMode.XI_API_KEY)
        tilApiKey.isGone = curAuthMode == AuthMode.NONE

        styleChip(chipEmotionOff, emotionTagMode == TtsEmotionTagger.MODE_OFF)
        styleChip(chipEmotionElevenlabs, emotionTagMode == TtsEmotionTagger.MODE_ELEVENLABS)
        styleChip(chipEmotionMimo, emotionTagMode == TtsEmotionTagger.MODE_MIMO)
        styleChip(chipEmotionStyleVar, emotionTagMode == TtsEmotionTagger.MODE_STYLE_VAR)
        llEmotionStyles.isVisible = emotionTagMode == TtsEmotionTagger.MODE_STYLE_VAR

        updateContentTypeChips()
    }

    private fun updateContentTypeChips() = binding.run {
        val ctx = requireContext()
        val accent = ctx.accentColor
        val activeBg = ColorUtils.withAlpha(accent, 0.16f)
        val normalBg = UiStyleHelper.tonalSurfaceColor(ctx.backgroundColor)
        val normalText = ctx.getCompatColor(R.color.secondaryText)
        val ct = tvContentType.text?.toString()?.trim()?.lowercase().orEmpty()

        fun style(view: TextView, selected: Boolean) {
            view.background = UiStyleHelper.createRoundedCardDrawable(
                if (selected) activeBg else normalBg,
                13f,
                withStroke = false
            )
            view.setTextColor(if (selected) accent else normalText)
        }

        style(chipCtWav, ct == "audio/wav")
        style(chipCtMp3, ct == "audio/mpeg" || ct == "audio/mp3")
        style(chipCtOgg, ct == "audio/ogg")
        style(chipCtAuto, ct.isEmpty())
    }

    private fun saveCurrentEngine() {
        if (!rawMode) {
            val extraHeadersErr = HttpTtsFormCodec.validateJsonObject(
                binding.etExtraHeaders.text?.toString().orEmpty()
            )
            if (extraHeadersErr != null) {
                toastOnUi("额外请求头 $extraHeadersErr")
                return
            }
            val extraOptionsErr = HttpTtsFormCodec.validateJsonObject(preservedExtraOptions)
            if (extraOptionsErr != null) {
                toastOnUi("扩展选项 $extraOptionsErr")
                return
            }
        }
        val data = dataFromView()
        if (data.name.isBlank()) {
            toastOnUi("请填写引擎名称")
            return
        }
        if (data.url.isBlank()) {
            toastOnUi("请填写接口地址")
            return
        }
        viewModel.save(data) {
            toastOnUi("保存成功")
        }
    }

    override fun onMenuItemClick(item: MenuItem?): Boolean {
        when (item?.itemId) {
            R.id.menu_save -> saveCurrentEngine()
            R.id.menu_login -> dataFromView().let { httpTts ->
                if (httpTts.loginUrl.isNullOrBlank()) {
                    toastOnUi("登录url不能为空")
                } else {
                    viewModel.save(httpTts) {
                        startActivity<SourceLoginActivity> {
                            putExtra("type", "httpTts")
                            putExtra("key", httpTts.id.toString())
                        }
                    }
                }
            }

            R.id.menu_show_login_header -> alert {
                setTitle(R.string.login_header)
                dataFromView().getLoginHeader()?.let { loginHeader ->
                    setMessage(loginHeader)
                }
            }

            R.id.menu_del_login_header -> dataFromView().removeLoginHeader()
            R.id.menu_copy_source -> dataFromView().let {
                context?.sendToClip(GSON.toJson(it))
                toastOnUi("已复制引擎配置")
            }

            R.id.menu_paste_source -> viewModel.importFromClip {
                initView(it)
            }

            R.id.menu_log -> showDialogFragment<AppLogDialog>()
            R.id.menu_help -> showHelp("httpTTSHelp")
        }
        return true
    }

    private fun compileFormToUrlAndHeader(): Pair<String, String?> {
        val state = TtsFormState(
            endpoint = binding.etEndpoint.text?.toString().orEmpty(),
            method = curMethod,
            body = if (curMethod == HttpMethod.GET) "" else binding.etBody.text?.toString().orEmpty(),
            authMode = curAuthMode,
            apiKey = binding.etApiKey.text?.toString().orEmpty(),
            contentType = binding.tvContentType.text?.toString().orEmpty(),
            extraHeadersJson = binding.etExtraHeaders.text?.toString().orEmpty(),
            extraOptionsJson = preservedExtraOptions,
            isComplexRaw = false
        )
        return HttpTtsFormCodec.build(state)
    }

    private fun dataFromView(): HttpTTS {
        val (url, header) = if (rawMode) {
            binding.tvUrl.text?.toString().orEmpty() to binding.tvHeaders.text?.toString()?.takeIf { it.isNotBlank() }
        } else {
            compileFormToUrlAndHeader()
        }
        return HttpTTS(
            id = viewModel.id ?: System.currentTimeMillis(),
            name = binding.tvName.text?.toString()?.trim().orEmpty(),
            url = url,
            contentType = binding.tvContentType.text?.toString()?.trim()?.takeIf { it.isNotEmpty() },
            concurrentRate = binding.tvConcurrentRate.text?.toString(),
            loginUrl = binding.tvLoginUrl.text?.toString(),
            loginUi = binding.tvLoginUi.text?.toString(),
            loginCheckJs = binding.tvLoginCheckJs.text?.toString(),
            header = header,
            emotionTagMode = emotionTagMode,
            emotionStyleOptions = binding.etEmotionStyles.text?.toString()?.trim().orEmpty()
        )
    }
}
