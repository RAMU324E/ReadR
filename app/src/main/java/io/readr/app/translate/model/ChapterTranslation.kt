package io.readr.app.translate.model

data class TranslatedFootnote(val label: String, val content: String)

data class TranslatedParagraph(
    val index: Int,
    val srcHash: Int,
    val dst: String,
    val manualEdited: Boolean = false,
    val footnotes: List<TranslatedFootnote> = emptyList(),
)

data class ChapterTranslation(
    val version: Int = 1,
    val chapterIndex: Int,
    val chapterTitle: String,
    val translatedTitle: String,
    val sourceContentHash: String,
    val targetLang: String,
    val model: String,
    val updatedAt: Long,
    val paragraphs: List<TranslatedParagraph>,
)
