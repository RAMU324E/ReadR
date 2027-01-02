package io.legado.app.help.book

import io.legado.app.data.entities.ReplaceRule
import io.readr.app.translate.model.PositionMapper

data class BookContent(
    val sameTitleRemoved: Boolean,
    val textList: List<String>,
    //起效的替换规则
    val effectiveReplaceRules: List<ReplaceRule>?,
    val rubyList: List<List<RubySpan>> = emptyList(),
    val footnoteList: List<List<FootnoteSpan>> = emptyList(),
    val paragraphRoles: ByteArray = ByteArray(0),
    val speakRoles: ByteArray = ByteArray(0),
    val positionMapper: PositionMapper = PositionMapper.IDENTITY,
    val precomputedQuoteKinds: List<ByteArray?> = emptyList(),
) {

    override fun toString(): String {
        return textList.joinToString("\n")
    }

}
