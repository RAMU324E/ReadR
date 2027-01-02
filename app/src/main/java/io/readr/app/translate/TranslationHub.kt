package io.readr.app.translate

import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.service.BaseReadAloudService
import io.readr.app.llm.TranslateLlmConfig
import io.readr.app.translate.engine.TranslationBatchManager
import io.readr.app.translate.store.GlossaryStore
import io.readr.app.translate.store.TranslationStore

data class BatchProgress(
    val bookUrl: String,
    val running: Boolean,
    val currentChapterIndex: Int = 0,
    val completedChapters: Int = 0,
    val totalChapters: Int = 0,
    val stage: String = "",
    val error: String? = null,
)

data class TranslateExportOptions(
    val format: String = "epub", // "epub" or "txt"
    val bilingual: Boolean = false,
    val onlyTranslatedChapters: Boolean = false,
)

object TranslationHub {
    val translationStore by lazy { TranslationStore() }
    val glossaryStore by lazy { GlossaryStore() }

    val engine get() = TranslationBatchManager
}

@Volatile
private var lastAppliedTranslateEnabled: Boolean? = null

fun reloadTranslatedReader() {
    if (ReadBook.book != null && (ReadBook.callBack != null || BaseReadAloudService.isRun)) {
        ReadBook.loadContent(resetPageOffset = false, preserveReadAloud = true) {
            if (BaseReadAloudService.isRun) ReadAloud.upReadAloudClass(true)
        }
    } else {
        ReadBook.clearTextChapter()
    }
}

fun applyTranslateEnabledState() {
    val enabled = TranslateLlmConfig.isEnabled()
    if (!enabled) {
        TranslationBatchManager.cancelAll()
    }
    if (lastAppliedTranslateEnabled == enabled) return
    lastAppliedTranslateEnabled = enabled
    reloadTranslatedReader()
}
