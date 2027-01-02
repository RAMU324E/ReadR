package io.readr.app.translate.ui

import android.app.Dialog
import android.content.DialogInterface
import android.os.Bundle
import android.text.InputType
import android.widget.LinearLayout
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.data.appDb
import io.legado.app.lib.dialogs.SelectItem
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.service.BaseReadAloudService
import io.legado.app.utils.GSON
import io.legado.app.utils.dpToPx
import io.legado.app.utils.fromJsonObject
import io.legado.app.utils.toastOnUi
import io.readr.app.llm.TranslateLlmConfig
import io.readr.app.translate.TranslateExportOptions
import io.readr.app.translate.TranslationHub
import io.readr.app.translate.TranslationHub.translationStore
import io.readr.app.translate.applyTranslateEnabledState
import io.readr.app.translate.engine.TranslationBookExporter
import io.readr.app.translate.reloadTranslatedReader
import kotlinx.coroutines.launch

class TranslateControlDialog : DialogFragment() {
    private val bookUrl get() = requireArguments().getString(ARG_BOOK_URL).orEmpty()
    private val reading get() = ReadBook.book?.bookUrl == bookUrl
    private val book get() = ReadBook.book?.takeIf { it.bookUrl == bookUrl } ?: appDb.bookDao.getBook(bookUrl)
    private val importArchive = registerForActivityResult(OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        val target = book ?: return@registerForActivityResult
        val resolver = requireContext().contentResolver
        runIo({
            checkNotNull(resolver.openInputStream(uri)) { "无法打开文件" }.use {
                translationStore.importArchive(target.getFolderName(), TranslationHub.glossaryStore, it)
            }
        }) {
            toastOnUi("已导入 ${it.chaptersImported} 章")
            if (reading) ReadBook.loadContent(false)
        }
    }

    private fun export(mime: String, options: TranslateExportOptions? = null) =
        registerForActivityResult(CreateDocument(mime)) { uri ->
            if (uri == null) return@registerForActivityResult
            val target = book ?: return@registerForActivityResult
            val resolver = requireContext().contentResolver
            runIo({
                checkNotNull(resolver.openOutputStream(uri)) { "无法写入文件" }.buffered().use { out ->
                    if (options == null) {
                        translationStore.exportArchive(
                            target.getFolderName(), target.name, target.author,
                            TranslationHub.glossaryStore, out
                        )
                    } else {
                        TranslationBookExporter(translationStore).write(
                            target, appDb.bookChapterDao.getChapterList(target.bookUrl), options, out
                        )
                    }
                }
            }) {
                val displayName = (uri.lastPathSegment ?: uri.toString()).substringAfterLast('/').substringAfterLast(':')
                toastOnUi("已导出至: $displayName")
            }
        }

    private val archive = export("application/zip")
    private val epub = export("application/epub+zip", TranslateExportOptions("epub"))
    private val dualEpub = export("application/epub+zip", TranslateExportOptions("epub", true))
    private val txt = export("text/plain", TranslateExportOptions("txt"))
    private val dualTxt = export("text/plain", TranslateExportOptions("txt", true))

    override fun onStart() {
        super.onStart()
        setupThemedDialog()
    }

    override fun onDismiss(dialog: DialogInterface) {
        if (isAdded) {
            parentFragmentManager.setFragmentResult(RESULT_DISMISSED, Bundle.EMPTY)
        }
        super.onDismiss(dialog)
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val context = requireContext()
        val root = context.form()
        val target = book ?: return root.dialog("书籍不存在").setPositiveButton("确定", null).createThemed()
        val currentChapterIdx = if (ReadBook.book?.bookUrl == target.bookUrl) ReadBook.durChapterIndex else target.durChapterIndex
        val folder = target.getFolderName()

        var syncingMaster = false
        lateinit var syncMasterUi: (Boolean) -> Unit
        val masterSwitch = root.switchRow("启用 AI 翻译", TranslateLlmConfig.isEnabled()) { checked ->
            if (syncingMaster) return@switchRow
            TranslateLlmConfig.setEnabled(checked)
            applyTranslateEnabledState()
            syncMasterUi(checked)
        }

        val groupLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = 6.dpToPx() }
        val disabledGroup = context.form().apply {
            statusBanner("AI 翻译当前处于关闭状态，开启上方开关即可使用章节批量翻译与双语对照。")
            button("模型与 MCP 设置") {
                TranslateLlmSettingsDialog().show(parentFragmentManager, "translate_settings")
            }
        }
        val controlsGroup = context.form()
        root.addView(disabledGroup, groupLp)
        root.addView(controlsGroup, LinearLayout.LayoutParams(groupLp))

        val status = controlsGroup.statusBanner()
        fun updateStatus() {
            val count = translationStore.listTranslatedChapterIndices(folder).size
            val history = translationStore.getHistoryCount(folder, currentChapterIdx)
            status.text = "已译 $count / ${target.totalChapterNum} 章 · 本章备份 $history"
        }
        updateStatus()
        lifecycleScope.launch {
            TranslationHub.engine.progressFlow.collect { progress ->
                val state = progress[target.bookUrl]
                if (state?.running == true) {
                    status.text = "${state.stage}：已完成 ${state.completedChapters} / ${state.totalChapters} 章"
                } else {
                    updateStatus()
                    state?.error?.let { status.append("\n$it") }
                }
            }
        }

        fun applyModeChange(change: (Int) -> Unit): (Int) -> Unit = { index ->
            change(index)
            target.save()
            if (reading) {
                ReadBook.loadContent(resetPageOffset = false, preserveReadAloud = true) {
                    if (BaseReadAloudService.isRun) ReadAloud.upReadAloudClass(true)
                }
            }
        }

        controlsGroup.sectionLabel("提示词预设", first = true)
        val builtInButtons = mutableListOf<Pair<io.readr.app.llm.StylePreset, android.widget.TextView>>()
        lateinit var customPresetBtn: android.widget.TextView
        fun refreshPresetHighlights() {
            val cfg = TranslateLlmConfig.load()
            val cur = cfg.customPrompt.trim()
            val activeName = TranslateLlmConfig.resolveActivePresetName(
                cur,
                cfg.activePresetName,
                cfg.customStylePresets
            )
            builtInButtons.forEach { (preset, btn) ->
                btn.applyTonalStyle(activeName == preset.name)
            }
            val matchedCustom = cfg.customStylePresets.firstOrNull { it.name == activeName }
            val isUnnamedCustom = activeName.isEmpty() && cur.isNotEmpty()
            customPresetBtn.text = when {
                matchedCustom != null -> "自定义预设：${matchedCustom.name}"
                isUnnamedCustom -> "自定义预设：已生效（未命名）"
                cfg.customStylePresets.isNotEmpty() -> "自定义预设（已存 ${cfg.customStylePresets.size} 套）"
                else -> "自定义预设（新建 / 管理）"
            }
            customPresetBtn.applyTonalStyle(matchedCustom != null || isUnnamedCustom)
        }
        TranslateLlmConfig.BUILT_IN_STYLE_PRESETS.chunked(2).forEachIndexed { idx, pair ->
            controlsGroup.row(topMarginDp = if (idx == 0) 0 else 6) {
                for (preset in pair) {
                    val btn = button(preset.name) {
                        TranslateLlmConfig.saveCustomPrompt(preset.prompt, preset.name)
                        refreshPresetHighlights()
                        toastOnUi("已切换预设：${preset.name}")
                    }
                    builtInButtons += preset to btn
                }
            }
        }
        customPresetBtn = controlsGroup.button("自定义预设") {
            val cfg = TranslateLlmConfig.load()
            if (cfg.customStylePresets.isEmpty()) {
                context.showEditStylePresetDialog(null, cfg.customPrompt, this) { result ->
                    if (result is StylePresetEditResult.Saved) {
                        TranslateLlmConfig.saveCustomPrompt(result.preset.prompt, result.preset.name)
                    }
                    refreshPresetHighlights()
                }
            } else {
                context.showCustomPresetsDialog(
                    currentPrompt = { TranslateLlmConfig.load().customPrompt },
                    activePresetName = { TranslateLlmConfig.load().activePresetName },
                    lifecycleOwner = this,
                    onApply = { preset ->
                        TranslateLlmConfig.saveCustomPrompt(preset.prompt, preset.name)
                        refreshPresetHighlights()
                        toastOnUi("已切换预设：${preset.name}")
                    },
                    onResult = { result ->
                        if (result is StylePresetEditResult.Saved && result.previousName == null) {
                            TranslateLlmConfig.saveCustomPrompt(result.preset.prompt, result.preset.name)
                        }
                        refreshPresetHighlights()
                    }
                )
            }
        }
        refreshPresetHighlights()

        var syncingSplitSwitch = false
        lateinit var splitSwitch: androidx.appcompat.widget.SwitchCompat
        syncMasterUi = { enabled ->
            if (masterSwitch.isChecked != enabled) {
                syncingMaster = true
                masterSwitch.isChecked = enabled
                syncingMaster = false
            }
            val splitEnabled = TranslateLlmConfig.isSplitLongBilingual()
            if (splitSwitch.isChecked != splitEnabled) {
                syncingSplitSwitch = true
                splitSwitch.isChecked = splitEnabled
                syncingSplitSwitch = false
            }
            disabledGroup.isVisible = !enabled
            controlsGroup.isVisible = enabled
            if (enabled) {
                updateStatus()
                refreshPresetHighlights()
            }
        }

        controlsGroup.segmented(
            "显示模式",
            listOf("关闭(原文)", "整章译文", "双语对照"),
            target.getTranslateMode(),
            applyModeChange(target::setTranslateMode)
        )
        controlsGroup.segmented(
            "双语朗读",
            listOf("仅读译文", "仅读原文", "双语连读"),
            target.getTranslateTtsMode(),
            applyModeChange(target::setTranslateTtsMode)
        )

        fun currentTtsEngineName(): String {
            val id = target.getTranslatedTtsEngine() ?: return "跟随全局"
            appDb.httpTTSDao.all.firstOrNull { it.id.toString() == id }?.name?.let { return it }
            GSON.fromJsonObject<SelectItem<String>>(id).getOrNull()?.let { item ->
                val defaultSys = getString(R.string.system_tts)
                return if (item.value.isNullOrEmpty()) defaultSys else item.title.takeIf { it.isNotBlank() } ?: defaultSys
            }
            return id
        }

        lateinit var ttsValue: android.widget.TextView
        ttsValue = controlsGroup.valueRow("译文 TTS 引擎", currentTtsEngineName()) {
            val engines = appDb.httpTTSDao.all
            val labels = listOf("跟随全局") + engines.map { it.name }
            AlertDialog.Builder(context)
                .setTitle("译文 TTS 引擎")
                .setItems(labels.toTypedArray()) { _, which ->
                    val chosen = engines.getOrNull(which - 1)
                    target.setTranslatedTtsEngine(chosen?.id?.toString())
                    target.save()
                    ttsValue.text = chosen?.name ?: "跟随全局"
                    if (reading && BaseReadAloudService.isRun) ReadAloud.upReadAloudClass(true)
                }
                .setNegativeButton("取消", null)
                .showThemed(this)
        }

        val force = controlsGroup.switchRow("强制重译已译章节", false)
        splitSwitch = controlsGroup.switchRow("双语超长段自动分段", TranslateLlmConfig.isSplitLongBilingual()) { checked ->
            if (syncingSplitSwitch) return@switchRow
            TranslateLlmConfig.setSplitLongBilingual(checked)
            reloadTranslatedReader()
        }
        syncMasterUi(TranslateLlmConfig.isEnabled())
        parentFragmentManager.setFragmentResultListener(RESULT_SETTINGS_UPDATED, this) { _, _ ->
            syncMasterUi(TranslateLlmConfig.isEnabled())
        }

        fun modify(work: () -> Unit) {
            runIo({ work() }) {
                updateStatus()
                if (reading) ReadBook.loadContent(false)
            }
        }

        controlsGroup.sectionLabel("批量翻译")
        controlsGroup.row(topMarginDp = 0) {
            for (count in listOf(1, 3, 5, 10)) {
                button(if (count == 1) "本章" else "后${count}章") {
                    TranslationHub.engine.startChapterBatch(bookUrl, currentChapterIdx, count, force.isChecked)
                }
            }
        }
        controlsGroup.row {
            for (pages in listOf(30, 80)) {
                button("${pages}页") {
                    TranslationHub.engine.startPages(bookUrl, currentChapterIdx, pages, forceRetranslate = force.isChecked)
                }
            }
            button("自定义区间") {
                val form = context.form()
                lateinit var first: android.widget.EditText
                lateinit var last: android.widget.EditText
                form.fieldRow {
                    col {
                        first = field("起始章", (currentChapterIdx + 1).toString(), compactTop = true).apply {
                            inputType = InputType.TYPE_CLASS_NUMBER
                        }
                    }
                    col {
                        last = field("结束章", (currentChapterIdx + 1).toString(), compactTop = true).apply {
                            inputType = InputType.TYPE_CLASS_NUMBER
                        }
                    }
                }
                form.dialog("自定义区间").setPositiveButton("开始") { _, _ ->
                    val start = first.text.toString().toIntOrNull() ?: 0
                    val end = last.text.toString().toIntOrNull() ?: 0
                    if (start > 0 && end >= start) {
                        TranslationHub.engine.startChapterBatch(bookUrl, start - 1, end - start + 1, force.isChecked)
                    } else toastOnUi("请输入有效章节区间")
                }.setNegativeButton("取消", null).showThemed(this@TranslateControlDialog)
            }
        }
        controlsGroup.row {
            button("停止任务") { TranslationHub.engine.cancel(bookUrl) }
            button("回退上一版") { modify { translationStore.rollbackChapter(folder, currentChapterIdx) } }
        }
        controlsGroup.row {
            button("清除本章") { modify { translationStore.deleteChapter(folder, currentChapterIdx) } }
            button("清除整书") {
                val form = context.form()
                val clearGlossary = form.switchRow("同时清除本书词表", false)
                form.dialog("确认清除整书译文和备份？").setPositiveButton("清除") { _, _ ->
                    val keep = !clearGlossary.isChecked
                    modify { translationStore.deleteBookTranslations(folder, keepGlossary = keep) }
                }.setNegativeButton("取消", null).showThemed(this@TranslateControlDialog)
            }
        }

        controlsGroup.sectionLabel("导出与归档")
        controlsGroup.row(topMarginDp = 0) {
            button("导出纯译 EPUB") { epub.launch("${target.name}-译文.epub") }
            button("导出双语 EPUB") { dualEpub.launch("${target.name}-双语.epub") }
        }
        controlsGroup.row {
            button("导出纯译 TXT") { txt.launch("${target.name}-译文.txt") }
            button("导出双语 TXT") { dualTxt.launch("${target.name}-双语.txt") }
        }
        controlsGroup.row {
            button("导出工程包 (.zip)") { archive.launch("${target.name}.readr-trans.zip") }
            button("导入工程包 (.zip)") {
                importArchive.launch(arrayOf("application/zip", "application/octet-stream"))
            }
        }

        controlsGroup.sectionLabel("词表与设置")
        controlsGroup.row(topMarginDp = 0) {
            button("名词表与文风") { GlossaryManageDialog.newInstance(bookUrl).show(parentFragmentManager, "glossary") }
            button("模型与 MCP 设置") { TranslateLlmSettingsDialog().show(parentFragmentManager, "translate_settings") }
        }

        return root.dialog("AI 翻译").setNegativeButton("关闭", null).createThemed()
    }

    companion object {
        private const val ARG_BOOK_URL = "bookUrl"
        internal const val RESULT_SETTINGS_UPDATED = "readr_translate_settings_updated"
        const val RESULT_DISMISSED = "translate_control_dismissed"
        fun newInstance(bookUrl: String) = TranslateControlDialog().apply {
            arguments = Bundle().apply { putString(ARG_BOOK_URL, bookUrl) }
        }
    }
}
