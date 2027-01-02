package io.readr.app.translate.ui

import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.DialogInterface
import android.os.Bundle
import android.widget.EditText
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.DialogFragment
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.model.ReadBook
import io.legado.app.utils.toastOnUi
import io.readr.app.translate.TranslationHub
import io.readr.app.translate.TranslationHub.glossaryStore
import io.readr.app.translate.TranslationHub.translationStore
import io.readr.app.translate.engine.loadSource
import io.readr.app.translate.model.GlossaryEntry

class GlossaryManageDialog : DialogFragment() {
    private val bookUrl get() = requireArguments().getString(ARG_BOOK_URL).orEmpty()
    private lateinit var book: Book
    private val folder get() = book.getFolderName()
    private val saveFile = registerForActivityResult(CreateDocument("application/json")) { uri ->
        if (uri == null) return@registerForActivityResult
        val resolver = requireContext().contentResolver
        runIo({
            checkNotNull(resolver.openOutputStream(uri)) { "无法写入文件" }.bufferedWriter().use {
                it.write(export("json"))
            }
        }) {
            val displayName = (uri.lastPathSegment ?: uri.toString()).substringAfterLast('/').substringAfterLast(':')
            toastOnUi("已导出至: $displayName")
        }
    }

    override fun onStart() {
        super.onStart()
        setupThemedDialog()
    }

    override fun onDismiss(dialog: DialogInterface) {
        if (isAdded) {
            parentFragmentManager.setFragmentResult(TranslateControlDialog.RESULT_SETTINGS_UPDATED, Bundle.EMPTY)
        }
        super.onDismiss(dialog)
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val context = requireContext()
        val root = context.form()
        book = ReadBook.book?.takeIf { it.bookUrl == bookUrl } ?: appDb.bookDao.getBook(bookUrl)
            ?: return root.dialog("书籍不存在").setPositiveButton("确定", null).createThemed()

        val initialGlossary = glossaryStore.readBookGlossary(folder)
        val style = root.stylePresetSection(
            sectionTitle = "本书提示词预设",
            fieldTitle = "本书文风要求（可选，叠加在全局风格之上）",
            initialValue = initialGlossary.styleDirective,
            initialPresetName = initialGlossary.stylePresetName.orEmpty(),
            fieldHint = "留空则沿用全局翻译风格",
            first = true,
            lifecycleOwner = this
        )

        val entries = context.form()
        lateinit var status: android.widget.TextView
        fun refresh() {
            val local = glossaryStore.readBookGlossary(folder)
            val shared = local.linkedGlossaryIds.mapNotNull(glossaryStore::readSharedGlossary)
            status.text = if (shared.isEmpty()) "未共用词表" else "共用词表：" + shared.joinToString { it.name }
            entries.removeAllViews()
            val effective = glossaryStore.resolveEffectiveEntries(folder)
            if (effective.isEmpty()) {
                entries.label("暂无词条", muted = true)
            } else {
                for (entry in effective) {
                    val meta = buildList {
                        if (entry.type.isNotBlank()) add(entry.type)
                        if (entry.locked) add("🔒")
                    }.joinToString(" ")
                    entries.itemRow("${entry.src} → ${entry.dst}", meta) {
                        val owner = if (entry in local.entries) null else shared.first { entry in it.entries }.id
                        edit(entry, owner, ::refresh)
                    }
                }
            }
        }

        root.sectionLabel("词表操作")
        root.row(topMarginDp = 0) {
            button("分卷实时共用") {
                pickBook("选择共用词表的书") { other ->
                    glossaryStore.shareLiveBetweenBooks(other.getFolderName(), folder, other.name)
                    refresh()
                }
            }
            button("合并他书词表") {
                pickBook("选择来源书籍") { other ->
                    val count = glossaryStore.copyFromBook(other.getFolderName(), folder)
                    toastOnUi("已合并 $count 条")
                    refresh()
                }
            }
        }
        root.row {
            button("添加词条") { edit(null, glossaryStore.readBookGlossary(folder).writeTargetGlossaryId, ::refresh) }
            button("导入词表") { importEntries(::refresh) }
            button("导出词表") { exportEntries() }
        }

        status = root.label("", muted = true)
        root.sectionLabel("当前生效词条")
        root.addView(entries)
        refresh()

        return root.dialog("名词表与文风").setPositiveButton("保存文风") { _, _ ->
            glossaryStore.setStyleDirective(
                folder,
                style.editText.text.toString().trim(),
                style.activePresetName()
            )
            toastOnUi("已保存本书文风")
        }.setNegativeButton("关闭", null).createThemed()
    }

    private fun pickBook(title: String, select: (Book) -> Unit) {
        val context = requireContext()
        runIo({ appDb.bookDao.all.filter { it.bookUrl != bookUrl } }) { books ->
            if (books.isEmpty()) return@runIo toastOnUi("书架没有其他书籍")
            val names = books.map { "${it.name} · ${it.author}" }.toTypedArray()
            AlertDialog.Builder(context)
                .setTitle(title)
                .setItems(names) { _, i -> select(books[i]) }
                .setNegativeButton("取消", null)
                .showThemed(this)
        }
    }

    private fun edit(entry: GlossaryEntry?, sharedId: String?, refresh: () -> Unit) {
        val root = requireContext().form()
        lateinit var source: EditText
        lateinit var target: EditText
        root.fieldRow {
            col { source = field("原文", entry?.src.orEmpty(), compactTop = true) }
            col { target = field("译名", entry?.dst.orEmpty(), compactTop = true) }
        }
        lateinit var aliases: EditText
        lateinit var type: EditText
        root.fieldRow {
            col { aliases = field("别名(逗号分隔)", entry?.aliases.orEmpty().joinToString(", "), compactTop = true) }
            col { type = field("分类", entry?.type ?: "person", compactTop = true) }
        }
        val note = root.field("性别/语气备注", entry?.note.orEmpty())
        val builder = root.dialog(if (sharedId == null) "本书词条" else "共用词条")
            .setPositiveButton("保存", null)
            .setNegativeButton("取消", null)
        if (entry != null) {
            builder.setNeutralButton("删除") { _, _ ->
                glossaryStore.deleteEntry(folder, entry.src, sharedId)
                refresh()
            }
        }
        val dialog = builder.create().bindLifecycle(this)
        dialog.setOnShowListener {
            dialog.prepareThemed()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val src = source.text.toString().trim()
                val dst = target.text.toString().trim()
                if (src.isBlank() || dst.isBlank()) {
                    toastOnUi("请填写原文和译名")
                    return@setOnClickListener
                }
                val terms = aliases.text.split(',', '，').map { it.trim() }.filter { it.isNotEmpty() }
                val updated = GlossaryEntry(src, terms, dst, type.text.toString().trim(), note.text.toString())
                if (entry != null && entry.src != src) glossaryStore.deleteEntry(folder, entry.src, sharedId)
                glossaryStore.upsertManual(folder, updated, sharedId)
                dialog.dismiss()
                refresh()
                checkAffected(src)
            }
        }
        dialog.show()
    }

    private fun checkAffected(src: String) {
        runIo({
            val indices = translationStore.listTranslatedChapterIndices(folder)
            if (indices.isEmpty()) return@runIo 0
            val chapters = appDb.bookChapterDao.getChapterList(bookUrl).filter { it.index in indices }
            val texts = chapters.associate { chapter ->
                val editable = translationStore.getChapter(folder, chapter.index)?.paragraphs.orEmpty()
                    .filterNot { it.manualEdited }.mapTo(hashSetOf()) { it.index }
                chapter.index to loadSource(book, chapter).textList.mapIndexed { i, text ->
                    if (i in editable) text else ""
                }
            }
            glossaryStore.findAffectedSegments(folder, src, texts, translationStore).size
        }) { count ->
            if (count == 0) return@runIo
            val root = requireContext().form()
            root.label("是否局部重翻包含「$src」的 $count 个已译段落？")
            root.dialog("局部重翻").setPositiveButton("重翻") { _, _ ->
                TranslationHub.engine.retranslateAffectedSegments(bookUrl, src)
            }.setNegativeButton("取消", null).showThemed(this)
        }
    }

    private fun export(format: String) =
        glossaryStore.exportStandalone(glossaryStore.resolveEffectiveEntries(folder), format)

    private fun exportEntries() {
        val context = requireContext()
        val root = context.form()
        lateinit var dialog: AlertDialog
        root.row(topMarginDp = 0) {
            for (format in listOf("JSON", "TSV")) {
                button("复制 $format") {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("词表", export(format)))
                    toastOnUi("已复制 $format")
                    dialog.dismiss()
                }
            }
        }
        root.button("保存 JSON 文件") {
            saveFile.launch("${book.name}-词表.json")
            dialog.dismiss()
        }
        dialog = root.dialog("导出词表").setNegativeButton("取消", null).createThemed(this)
        dialog.show()
    }

    private fun importEntries(refresh: () -> Unit) {
        val root = requireContext().form()
        val input = root.field("粘贴 JSON / 扁平 JSON / TSV", minLines = 5, compactTop = true)
        val dialog = root.dialog("导入词表")
            .setPositiveButton("导入", null)
            .setNegativeButton("取消", null)
            .create()
            .bindLifecycle(this)
        dialog.setOnShowListener {
            dialog.prepareThemed()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val raw = input.text.toString()
                runIo({
                    val entries = glossaryStore.importStandalone(raw)
                    require(entries.isNotEmpty() && entries.all { it.src.isNotBlank() && it.dst.isNotBlank() }) {
                        "请输入有效词表，原文和译名不能为空"
                    }
                    val sharedId = glossaryStore.readBookGlossary(folder).writeTargetGlossaryId
                    entries.forEach { glossaryStore.upsertManual(folder, it, sharedId) }
                    entries.size
                }) {
                    toastOnUi("已导入 $it 条")
                    dialog.dismiss()
                    refresh()
                }
            }
        }
        dialog.show()
    }

    companion object {
        private const val ARG_BOOK_URL = "bookUrl"
        fun newInstance(bookUrl: String) = GlossaryManageDialog().apply {
            arguments = Bundle().apply { putString(ARG_BOOK_URL, bookUrl) }
        }
    }
}
