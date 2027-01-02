package io.readr.app.translate.model

data class GlossaryEntry(
    val src: String,
    val aliases: List<String> = emptyList(),
    val dst: String,
    val type: String = "person",
    val note: String = "",
    val locked: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis(),
)

data class BookGlossaryFile(
    val version: Int = 1,
    val styleDirective: String = "",
    val stylePresetName: String = "",
    val linkedGlossaryIds: List<String> = emptyList(),
    val writeTargetGlossaryId: String? = null,
    val entries: List<GlossaryEntry> = emptyList(),
)

data class SharedGlossaryFile(
    val id: String,
    val name: String,
    val entries: List<GlossaryEntry> = emptyList(),
    val updatedAt: Long = System.currentTimeMillis(),
)
