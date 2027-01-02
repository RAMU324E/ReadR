package io.legado.app.ui.book.read.config

import android.content.Context
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.RadioButton
import androidx.appcompat.widget.Toolbar
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.base.adapter.ItemViewHolder
import io.legado.app.base.adapter.RecyclerAdapter
import io.legado.app.constant.AppLog
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.HttpTTS
import io.legado.app.databinding.DialogEditTextBinding
import io.legado.app.databinding.DialogRecyclerViewBinding
import io.legado.app.databinding.ItemHttpTtsBinding
import io.legado.app.help.DirectLinkUpload
import io.legado.app.help.config.AppConfig
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.lib.dialogs.SelectItem
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.primaryColor
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.ui.association.ImportHttpTtsDialog
import io.legado.app.ui.file.HandleFileContract
import io.legado.app.ui.login.SourceLoginActivity
import io.legado.app.utils.ACache
import io.legado.app.utils.GSON
import io.legado.app.utils.StringUtils
import io.legado.app.utils.applyTint
import io.legado.app.utils.fromJsonObject
import io.legado.app.utils.gone
import io.legado.app.utils.isAbsUrl
import io.legado.app.utils.isJsonObject
import io.legado.app.utils.sendToClip
import io.legado.app.utils.setEdgeEffectColor
import io.legado.app.utils.setLayout
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.splitNotBlank
import io.legado.app.utils.startActivity
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import io.legado.app.utils.visible
import io.readr.app.translate.model.TranslationModes
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import splitties.init.appCtx
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * tts引擎管理
 */
class SpeakEngineDialog() : BaseDialogFragment(R.layout.dialog_recycler_view),
    Toolbar.OnMenuItemClickListener {

    companion object {
        private const val ARG_GLOBAL_ONLY = "globalOnly"
        private const val ARG_BOOK_URL = "bookUrl"
        private const val STATE_SELECTED_ENGINE = "selectedTtsEngine"
        private const val STATE_TARGET_BOOK_URL = "targetBookUrl"
        private val saving = AtomicBoolean(false)
        private val deletingIds: MutableSet<Long> = Collections.synchronizedSet(HashSet())
        private val mutationTick = AtomicLong(0L)
        private val mutationState = MutableStateFlow(0L)

        private fun notifyMutationChanged() {
            mutationState.value = mutationTick.incrementAndGet()
        }
    }

    constructor(globalOnly: Boolean, bookUrl: String? = null) : this() {
        arguments = Bundle().apply {
            putBoolean(ARG_GLOBAL_ONLY, globalOnly)
            if (!bookUrl.isNullOrBlank()) {
                putString(ARG_BOOK_URL, bookUrl)
            }
        }
    }

    private val binding by viewBinding(DialogRecyclerViewBinding::bind)
    private val viewModel: SpeakEngineViewModel by viewModels()
    private val ttsUrlKey = "ttsUrlKey"
    private var adapter: Adapter? = null
    private var isGlobalOnly: Boolean = false
    private var targetBookUrl: String? = null
    private var ttsEngine: String? = null
    private var userChangedSelection: Boolean = false
    private var initialResolutionPending: Boolean = false
    private val sysTtsViews = arrayListOf<RadioButton>()
    private val callBack: CallBack? get() = parentFragment as? CallBack
    private val importDocResult = registerForActivityResult(HandleFileContract()) {
        it.uri?.let { uri ->
            showDialogFragment(ImportHttpTtsDialog(uri.toString()))
        }
    }
    private val exportDirResult = registerForActivityResult(HandleFileContract()) {
        it.uri?.let { uri ->
            alert(R.string.export_success) {
                if (uri.toString().isAbsUrl()) {
                    setMessage(DirectLinkUpload.getSummary())
                }
                val alertBinding = DialogEditTextBinding.inflate(layoutInflater).apply {
                    editView.hint = getString(R.string.path)
                    editView.setText(uri.toString())
                }
                customView { alertBinding.root }
                okButton {
                    requireContext().sendToClip(uri.toString())
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT, 0.9f)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_SELECTED_ENGINE, ttsEngine)
        outState.putString(STATE_TARGET_BOOK_URL, targetBookUrl)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        isGlobalOnly = arguments?.getBoolean(ARG_GLOBAL_ONLY, false) == true
        targetBookUrl = if (isGlobalOnly) {
            null
        } else {
            savedInstanceState?.getString(STATE_TARGET_BOOK_URL)
                ?: arguments?.getString(ARG_BOOK_URL)
                ?: ReadBook.book?.bookUrl
        }
        val restoredSelection =
            savedInstanceState != null && savedInstanceState.containsKey(STATE_SELECTED_ENGINE)
        userChangedSelection = restoredSelection
        initialResolutionPending = !restoredSelection
        ttsEngine = if (restoredSelection) {
            savedInstanceState.getString(STATE_SELECTED_ENGINE)
        } else if (isGlobalOnly || targetBookUrl == null) {
            AppConfig.ttsEngine
        } else {
            val activeBook = ReadBook.book?.takeIf { it.bookUrl == targetBookUrl }
            val bookEngine = if (activeBook?.usesTranslatedTtsEngine() == true) {
                activeBook.getTranslatedTtsEngine()
            } else {
                activeBook?.getTtsEngine()
            }
            bookEngine ?: AppConfig.ttsEngine
        }
        initView()
        initMenu()
        initData()
        viewLifecycleOwner.lifecycleScope.launch {
            mutationState.collect {
                updateConfirmButtonsEnabled()
            }
        }
        if (!restoredSelection) {
            resolveInitialEngineSelection()
        }
    }

    override fun onDestroyView() {
        binding.recyclerView.adapter = null
        adapter = null
        sysTtsViews.clear()
        super.onDestroyView()
    }

    private fun Book.usesTranslatedTtsEngine(): Boolean {
        val mode = getEffectiveTranslateMode()
        return mode == TranslationModes.MODE_REPLACE ||
            (mode == TranslationModes.MODE_BILINGUAL &&
                getTranslateTtsMode() != TranslationModes.TTS_ORIGINAL_ONLY)
    }

    private fun updateConfirmButtonsEnabled() {
        if (view == null) return
        val enabled = !initialResolutionPending && !saving.get() && deletingIds.isEmpty()
        binding.tvOk.isEnabled = enabled
        binding.tvOk.alpha = if (enabled) 1f else 0.45f
        binding.tvFooterLeft.isEnabled = enabled
        binding.tvFooterLeft.alpha = if (enabled) 1f else 0.45f
    }

    private fun resolveInitialEngineSelection() {
        val url = targetBookUrl
        updateConfirmButtonsEnabled()
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val resolved = if (isGlobalOnly || url.isNullOrBlank()) {
                    ReadAloud.resolveEffectiveEngine(null)
                } else {
                    val book = ReadBook.book?.takeIf { it.bookUrl == url }
                        ?: withContext(IO) { appDb.bookDao.getBook(url) }
                    ReadAloud.resolveEffectiveEngine(book)
                }
                if (view != null && !userChangedSelection) {
                    upTtsInternal(resolved.rawSpec)
                }
            } finally {
                initialResolutionPending = false
                if (view != null) {
                    updateConfirmButtonsEnabled()
                }
            }
        }
    }

    /**
     * Validates selection authoritatively against Room DAO on IO before saving.
     * Returns null when invalid (caller must reject instead of silently converting).
     */
    private sealed class SelectionCheck {
        data class Valid(val spec: String?) : SelectionCheck()
        object Unavailable : SelectionCheck()
    }

    private fun validateSelectionOnIo(rawInput: String?, forBookOnly: Boolean): SelectionCheck {
        val raw = rawInput?.takeIf { it.isNotBlank() }
        if (raw != null && StringUtils.isNumeric(raw)) {
            val id = raw.toLongOrNull() ?: return SelectionCheck.Unavailable
            if (appDb.httpTTSDao.get(id) == null) {
                return SelectionCheck.Unavailable
            }
            return SelectionCheck.Valid(raw)
        }
        if (raw == null && forBookOnly) {
            val sysJson = GSON.toJson(SelectItem(appCtx.getString(R.string.system_tts), ""))
            return SelectionCheck.Valid(sysJson)
        }
        return SelectionCheck.Valid(raw)
    }

    private fun initView() = binding.run {
        sysTtsViews.clear()
        toolBar.setBackgroundColor(primaryColor)
        toolBar.setTitle(R.string.speak_engine)
        val listAdapter = Adapter(requireContext())
        adapter = listAdapter
        recyclerView.setEdgeEffectColor(primaryColor)
        recyclerView.layoutManager = LinearLayoutManager(requireContext())
        recyclerView.adapter = listAdapter
        listAdapter.addHeaderView {
            ItemHttpTtsBinding.inflate(layoutInflater, recyclerView, false).apply {
                sysTtsViews.add(cbName)
                ivEdit.gone()
                ivMenuDelete.gone()
                labelSys.visible()
                cbName.text = getString(R.string.system_tts)
                cbName.tag = ""
                cbName.isChecked = isSystemDefaultSelected()
                cbName.setOnClickListener {
                    upTts(GSON.toJson(SelectItem(getString(R.string.system_tts), "")))
                }
            }
        }
        viewModel.sysEngines.forEach { engine ->
            listAdapter.addHeaderView {
                ItemHttpTtsBinding.inflate(layoutInflater, recyclerView, false).apply {
                    sysTtsViews.add(cbName)
                    ivEdit.gone()
                    ivMenuDelete.gone()
                    labelSys.visible()
                    cbName.text = engine.label
                    cbName.tag = engine.name
                    cbName.isChecked = GSON.fromJsonObject<SelectItem<String>>(ttsEngine)
                        .getOrNull()?.value == cbName.tag
                    cbName.setOnClickListener {
                        upTts(GSON.toJson(SelectItem(engine.label, engine.name)))
                    }
                }
            }
        }
        val canBindBook = !isGlobalOnly && !targetBookUrl.isNullOrBlank()
        if (!canBindBook) {
            tvFooterLeft.gone()
            tvOk.setText(R.string.tts_apply_global_default)
            tvOk.visible()
            tvOk.setOnClickListener {
                if (initialResolutionPending || deletingIds.isNotEmpty() || !saving.compareAndSet(false, true)) {
                    return@setOnClickListener
                }
                notifyMutationChanged()
                val rawSelection = ttsEngine
                Coroutine.async {
                    var saved = false
                    appDb.runInTransaction {
                        val check = validateSelectionOnIo(rawSelection, forBookOnly = false)
                        if (check is SelectionCheck.Valid) {
                            AppConfig.ttsEngine = check.spec
                            saved = true
                        }
                    }
                    saved
                }.onSuccess { saved ->
                    if (!saved) {
                        appCtx.toastOnUi(R.string.tts_engine_unavailable)
                        return@onSuccess
                    }
                    ReadAloud.upReadAloudClass()
                    if (isAdded && view != null) {
                        callBack?.upSpeakEngineSummary()
                    }
                    if (isAdded && !isStateSaved) {
                        dismissAllowingStateLoss()
                    }
                }.onError {
                    appCtx.toastOnUi(
                        it.localizedMessage ?: appCtx.getString(R.string.tts_save_engine_failed)
                    )
                }.onFinally {
                    saving.set(false)
                    notifyMutationChanged()
                }
            }
        } else {
            val boundUrl = targetBookUrl!!
            tvFooterLeft.setText(R.string.tts_apply_book_only)
            tvFooterLeft.visible()
            tvFooterLeft.setOnClickListener {
                if (initialResolutionPending || deletingIds.isNotEmpty() || !saving.compareAndSet(false, true)) {
                    return@setOnClickListener
                }
                notifyMutationChanged()
                val rawSelection = ttsEngine
                Coroutine.async {
                    var valid = false
                    var updated = false
                    var useTranslated = false
                    var committedSpec: String? = null
                    appDb.runInTransaction {
                        val check = validateSelectionOnIo(rawSelection, forBookOnly = true)
                        if (check !is SelectionCheck.Valid) return@runInTransaction
                        valid = true
                        committedSpec = check.spec
                        val dbBook = appDb.bookDao.getBook(boundUrl) ?: return@runInTransaction
                        useTranslated = dbBook.usesTranslatedTtsEngine()
                        val value = check.spec?.takeIf { it.isNotBlank() }
                        val nextConfig = (dbBook.readConfig?.copy() ?: Book.ReadConfig()).apply {
                            if (useTranslated) {
                                translatedTtsEngine = value
                            } else {
                                ttsEngine = value
                            }
                        }
                        appDb.bookDao.upReadConfig(boundUrl, GSON.toJson(nextConfig))
                        updated = true
                    }
                    Triple(valid, if (updated) committedSpec else null, useTranslated)
                }.onSuccess { (valid, committedSpec, useTranslated) ->
                    if (!valid) {
                        appCtx.toastOnUi(R.string.tts_engine_unavailable)
                        return@onSuccess
                    }
                    if (committedSpec != null) {
                        ReadBook.book?.takeIf { it.bookUrl == boundUrl }?.let { activeBook ->
                            if (useTranslated) {
                                activeBook.setTranslatedTtsEngine(committedSpec)
                            } else {
                                activeBook.setTtsEngine(committedSpec)
                            }
                        }
                        if (ReadBook.book?.bookUrl == boundUrl) {
                            ReadAloud.upReadAloudClass()
                        }
                        if (isAdded && view != null) {
                            callBack?.upSpeakEngineSummary()
                        }
                    }
                    if (isAdded && !isStateSaved) {
                        dismissAllowingStateLoss()
                    }
                }.onError {
                    appCtx.toastOnUi(
                        it.localizedMessage ?: appCtx.getString(R.string.tts_save_engine_failed)
                    )
                }.onFinally {
                    saving.set(false)
                    notifyMutationChanged()
                }
            }
            tvOk.setText(R.string.tts_apply_global_default)
            tvOk.visible()
            tvOk.setOnClickListener {
                if (initialResolutionPending || deletingIds.isNotEmpty() || !saving.compareAndSet(false, true)) {
                    return@setOnClickListener
                }
                notifyMutationChanged()
                val rawSelection = ttsEngine
                Coroutine.async {
                    var valid = false
                    var clearedBook = false
                    var useTranslated = false
                    appDb.runInTransaction {
                        val check = validateSelectionOnIo(rawSelection, forBookOnly = false)
                        if (check !is SelectionCheck.Valid) return@runInTransaction
                        valid = true
                        val dbBook = appDb.bookDao.getBook(boundUrl)
                        useTranslated = dbBook?.usesTranslatedTtsEngine() == true
                        if (dbBook != null) {
                            val needsClear = if (useTranslated) {
                                !dbBook.readConfig?.translatedTtsEngine.isNullOrBlank()
                            } else {
                                !dbBook.readConfig?.ttsEngine.isNullOrBlank()
                            }
                            if (needsClear) {
                                val nextConfig = (dbBook.readConfig?.copy() ?: Book.ReadConfig()).apply {
                                    if (useTranslated) {
                                        translatedTtsEngine = null
                                    } else {
                                        ttsEngine = null
                                    }
                                }
                                appDb.bookDao.upReadConfig(boundUrl, GSON.toJson(nextConfig))
                                clearedBook = true
                            }
                        }
                        AppConfig.ttsEngine = check.spec
                    }
                    Triple(valid, clearedBook, useTranslated)
                }.onSuccess { (valid, clearedBook, useTranslated) ->
                    if (!valid) {
                        appCtx.toastOnUi(R.string.tts_engine_unavailable)
                        return@onSuccess
                    }
                    if (clearedBook) {
                        ReadBook.book?.takeIf { it.bookUrl == boundUrl }?.let { activeBook ->
                            if (useTranslated) {
                                activeBook.setTranslatedTtsEngine(null)
                            } else {
                                activeBook.setTtsEngine(null)
                            }
                        }
                    }
                    ReadAloud.upReadAloudClass()
                    if (isAdded && view != null) {
                        callBack?.upSpeakEngineSummary()
                    }
                    if (isAdded && !isStateSaved) {
                        dismissAllowingStateLoss()
                    }
                }.onError {
                    appCtx.toastOnUi(
                        it.localizedMessage ?: appCtx.getString(R.string.tts_save_engine_failed)
                    )
                }.onFinally {
                    saving.set(false)
                    notifyMutationChanged()
                }
            }
        }
        tvCancel.visible()
        tvCancel.setOnClickListener {
            dismissAllowingStateLoss()
        }
        updateConfirmButtonsEnabled()
    }

    private fun isSystemDefaultSelected(): Boolean {
        val current = ttsEngine
        if (current.isNullOrBlank()) return true
        return current.isJsonObject() &&
            GSON.fromJsonObject<SelectItem<String>>(current).getOrNull()?.value.isNullOrEmpty()
    }

    private fun initMenu() = binding.run {
        toolBar.inflateMenu(R.menu.speak_engine)
        toolBar.menu.applyTint(requireContext())
        toolBar.setOnMenuItemClickListener(this@SpeakEngineDialog)
    }

    private fun initData() {
        viewLifecycleOwner.lifecycleScope.launch {
            appDb.httpTTSDao.flowAll().catch {
                AppLog.put("朗读引擎界面获取数据失败\n${it.localizedMessage}", it)
            }.flowOn(IO).conflate().collect {
                adapter?.setItems(it)
            }
        }
    }

    override fun onMenuItemClick(item: MenuItem?): Boolean {
        when (item?.itemId) {
            R.id.menu_add -> showDialogFragment<HttpTtsEditDialog>()
            R.id.menu_default -> viewModel.importDefault()
            R.id.menu_import_local -> importDocResult.launch {
                mode = HandleFileContract.FILE
                allowExtensions = arrayOf("txt", "json")
            }

            R.id.menu_import_onLine -> importAlert()
            R.id.menu_export -> exportDirResult.launch {
                mode = HandleFileContract.EXPORT
                fileData = HandleFileContract.FileData(
                    "httpTts.json",
                    GSON.toJson(adapter?.getItems().orEmpty()).toByteArray(),
                    "application/json"
                )
            }
        }
        return true
    }

    private fun importAlert() {
        val aCache = ACache.get(cacheDir = false)
        val cacheUrls: MutableList<String> = aCache
            .getAsString(ttsUrlKey)
            ?.splitNotBlank(",")
            ?.toMutableList() ?: mutableListOf()
        alert(R.string.import_on_line) {
            val alertBinding = DialogEditTextBinding.inflate(layoutInflater).apply {
                editView.hint = "url"
                editView.setFilterValues(cacheUrls)
                editView.delCallBack = {
                    cacheUrls.remove(it)
                    aCache.put(ttsUrlKey, cacheUrls.joinToString(","))
                }
            }
            customView { alertBinding.root }
            okButton {
                alertBinding.editView.text?.toString()?.let { url ->
                    if (url.isAbsUrl() && !cacheUrls.contains(url)) {
                        cacheUrls.add(0, url)
                        aCache.put(ttsUrlKey, cacheUrls.joinToString(","))
                    }
                    showDialogFragment(ImportHttpTtsDialog(url))
                }
            }
        }
    }

    private fun upTts(tts: String?) {
        userChangedSelection = true
        upTtsInternal(tts)
    }

    private fun upTtsInternal(tts: String?) {
        ttsEngine = tts
        val selectedSysValue = GSON.fromJsonObject<SelectItem<String>>(tts).getOrNull()?.value
        sysTtsViews.forEach { rb ->
            rb.isChecked = if (rb.tag == "") {
                isSystemDefaultSelected()
            } else {
                selectedSysValue == rb.tag
            }
        }
        adapter?.let {
            val count = it.getActualItemCount()
            if (count > 0) {
                it.notifyItemRangeChanged(it.getHeaderCount(), count)
            }
        }
        updateConfirmButtonsEnabled()
    }

    inner class Adapter(context: Context) :
        RecyclerAdapter<HttpTTS, ItemHttpTtsBinding>(context) {

        override fun getViewBinding(parent: ViewGroup): ItemHttpTtsBinding {
            return ItemHttpTtsBinding.inflate(inflater, parent, false)
        }

        override fun convert(
            holder: ItemViewHolder,
            binding: ItemHttpTtsBinding,
            item: HttpTTS,
            payloads: MutableList<Any>
        ) {
            binding.apply {
                val label = context.emotionModeLabel(item.emotionTagMode)
                cbName.text = if (label.isEmpty()) {
                    item.name
                } else {
                    SpannableStringBuilder(item.name).apply {
                        val start = length
                        append("  ·  ").append(context.getString(R.string.tts_emotion_badge, label))
                        val flags = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        setSpan(RelativeSizeSpan(0.84f), start, length, flags)
                        if (!AppConfig.isEInkMode) {
                            setSpan(ForegroundColorSpan(context.accentColor), start, length, flags)
                        }
                    }
                }
                cbName.isChecked = item.id.toString() == ttsEngine
            }
        }

        override fun registerListener(holder: ItemViewHolder, binding: ItemHttpTtsBinding) {
            binding.run {
                cbName.setOnClickListener {
                    val pos = holder.bindingAdapterPosition
                    if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                    val httpTTS = getItemByLayoutPosition(pos) ?: return@setOnClickListener
                    val id = httpTTS.id.toString()
                    upTts(id)
                    if (!httpTTS.loginUrl.isNullOrBlank()) {
                        viewLifecycleOwner.lifecycleScope.launch {
                            val needLogin = withContext(IO) {
                                httpTTS.getLoginInfo().isNullOrBlank()
                            }
                            if (needLogin && isAdded) {
                                startActivity<SourceLoginActivity> {
                                    putExtra("type", "httpTts")
                                    putExtra("key", id)
                                }
                            }
                        }
                    }
                }
                ivEdit.setOnClickListener {
                    val pos = holder.bindingAdapterPosition
                    if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                    val httpTTS = getItemByLayoutPosition(pos) ?: return@setOnClickListener
                    showDialogFragment(HttpTtsEditDialog(httpTTS.id))
                }
                ivMenuDelete.setOnClickListener {
                    val pos = holder.bindingAdapterPosition
                    if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                    val httpTTS = getItemByLayoutPosition(pos) ?: return@setOnClickListener
                    if (saving.get() || !deletingIds.add(httpTTS.id)) return@setOnClickListener
                    notifyMutationChanged()
                    val deletedId = httpTTS.id.toString()
                    val allowBookTouch = !isGlobalOnly && !targetBookUrl.isNullOrBlank()
                    val targetUrl = targetBookUrl
                    Coroutine.async {
                        var clearedOriginal = false
                        var clearedTranslated = false
                        appDb.runInTransaction {
                            appDb.httpTTSDao.delete(httpTTS)
                            if (allowBookTouch && targetUrl != null) {
                                val dbBook = appDb.bookDao.getBook(targetUrl)
                                if (dbBook != null) {
                                    val clearOriginal = dbBook.readConfig?.ttsEngine == deletedId
                                    val clearTranslated = dbBook.readConfig?.translatedTtsEngine == deletedId
                                    if (clearOriginal || clearTranslated) {
                                        val nextConfig =
                                            (dbBook.readConfig?.copy() ?: Book.ReadConfig()).apply {
                                                if (clearOriginal) ttsEngine = null
                                                if (clearTranslated) translatedTtsEngine = null
                                            }
                                        appDb.bookDao.upReadConfig(targetUrl, GSON.toJson(nextConfig))
                                        clearedOriginal = clearOriginal
                                        clearedTranslated = clearTranslated
                                    }
                                }
                            }
                        }
                        Pair(clearedOriginal, clearedTranslated)
                    }.onSuccess { (clearedOriginal, clearedTranslated) ->
                        if ((clearedOriginal || clearedTranslated) && targetUrl != null) {
                            ReadBook.book?.takeIf { it.bookUrl == targetUrl }?.let { activeBook ->
                                if (clearedOriginal) activeBook.setTtsEngine(null)
                                if (clearedTranslated) activeBook.setTranslatedTtsEngine(null)
                            }
                        }
                        if (AppConfig.ttsEngine == deletedId) {
                            AppConfig.ttsEngine = null
                        }
                        ReadAloud.upReadAloudClass()
                        if (isAdded && view != null) {
                            if (ttsEngine == deletedId) {
                                upTtsInternal(
                                    GSON.toJson(
                                        SelectItem(appCtx.getString(R.string.system_tts), "")
                                    )
                                )
                            }
                            callBack?.upSpeakEngineSummary()
                        }
                    }.onError {
                        appCtx.toastOnUi(
                            it.localizedMessage ?: appCtx.getString(R.string.tts_delete_engine_failed)
                        )
                    }.onFinally {
                        deletingIds.remove(httpTTS.id)
                        notifyMutationChanged()
                    }
                }
            }
        }

    }

    interface CallBack {
        fun upSpeakEngineSummary()
    }

}
