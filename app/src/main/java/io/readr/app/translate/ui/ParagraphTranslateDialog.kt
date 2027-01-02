package io.readr.app.translate.ui

import android.app.Dialog
import android.os.Bundle
import androidx.fragment.app.DialogFragment
import io.legado.app.model.ReadBook
import io.legado.app.utils.toastOnUi
import io.readr.app.translate.TranslationHub
import io.readr.app.translate.TranslationHub.glossaryStore
import io.readr.app.translate.TranslationHub.translationStore
import io.readr.app.translate.engine.loadSource
import io.readr.app.translate.model.GlossaryEntry
import io.readr.app.translate.model.SegmentCodec

class ParagraphTranslateDialog : DialogFragment() {

    override fun onStart() {
        super.onStart()
        setupThemedDialog()
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val root = requireContext().form()
        val selected = requireArguments().getString(ARG_TEXT).orEmpty().trim()
        val book = ReadBook.book
        val chapter = ReadBook.curTextChapter?.chapter

        root.statusBanner(selected)
        val result = root.field("选区译文", hint = "正在翻译…", minLines = 3)
        runIo({ TranslationHub.engine.translateSelectionOnce(book?.bookUrl, selected) }) {
            if (result.text.isBlank()) result.setText(it)
        }

        if (book != null && chapter != null) {
            val folder = book.getFolderName()
            val chapterIndex = chapter.index
            root.button("固定译名到名词表") {
                val text = result.text.toString().trim()
                if (text.isBlank()) return@button toastOnUi("请填写译名")
                glossaryStore.upsertManual(
                    folder,
                    GlossaryEntry(selected, dst = text),
                    glossaryStore.readBookGlossary(folder).writeTargetGlossaryId
                )
                toastOnUi("已固定译名：$selected → $text")
                dismiss()
            }
            runIo({
                val saved = translationStore.getChapter(folder, chapterIndex) ?: return@runIo null
                val source = loadSource(book, chapter)
                val matches = saved.paragraphs.mapNotNull { paragraph ->
                    val i = paragraph.index
                    val src = source.textList.getOrNull(i)?.trim() ?: return@mapNotNull null
                    val dst = SegmentCodec.decodeTranslatedParagraph(
                        paragraph.dst,
                        source.footnoteList.getOrNull(i).orEmpty(),
                        emptyMap()
                    ).first.trim()
                    if (selected in src || selected in dst) paragraph to (src == selected || dst == selected) else null
                }
                matches.singleOrNull() ?: matches.singleOrNull { it.second }
            }) { match ->
                val (paragraph, fullSource) = match ?: return@runIo
                val paragraphIndex = paragraph.index
                val editor = if (fullSource) result else root.field("本段译文", paragraph.dst, minLines = 3)
                root.row {
                    button("保存本段译文") {
                        val editedText = editor.text.toString().trim()
                        if (editedText.isBlank()) return@button toastOnUi("请填写译文")
                        runIo({
                            checkNotNull(
                                translationStore.editParagraphManually(folder, chapterIndex, paragraphIndex, editedText)
                            ) { "未找到本段译文" }
                        }) {
                            if (ReadBook.book?.bookUrl == book.bookUrl) {
                                ReadBook.loadContent(chapterIndex, resetPageOffset = false)
                            }
                            dismiss()
                        }
                    }
                    button("单段重翻") {
                        TranslationHub.engine.retranslateParagraph(book.bookUrl, chapterIndex, paragraphIndex)
                        dismiss()
                    }
                }
            }
        }
        return root.dialog("AI 翻译 / 译名").setNegativeButton("关闭", null).createThemed()
    }

    companion object {
        private const val ARG_TEXT = "text"
        fun newInstance(text: String) = ParagraphTranslateDialog().apply {
            arguments = Bundle().apply { putString(ARG_TEXT, text) }
        }
    }
}
