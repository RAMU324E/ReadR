package io.readr.app.translate.model

import kotlin.math.roundToInt

class PositionMapper(
    val sourceParaStarts: IntArray,
    val displayParaStarts: IntArray,
) {
    val isIdentity: Boolean = sourceParaStarts.contentEquals(displayParaStarts)

    init {
        require(sourceParaStarts.size == displayParaStarts.size)
        require(sourceParaStarts.isNotEmpty())
    }

    fun withTitle(sourceLength: Int, displayLength: Int): PositionMapper {
        fun IntArray.prefixed(length: Int) = IntArray(size + 1) { i ->
            if (i == 0) 0 else this[i - 1] + length
        }
        return PositionMapper(sourceParaStarts.prefixed(sourceLength), displayParaStarts.prefixed(displayLength))
    }

    fun sourceToDisplayPos(sourcePos: Int): Int {
        if (isIdentity) return if (sourceParaStarts.size == 1) sourcePos else sourcePos.coerceIn(0, sourceParaStarts.last())
        val p = paragraphAt(sourceParaStarts, sourcePos)
        return mapWithin(sourcePos, sourceParaStarts, displayParaStarts, p)
    }

    fun displayToSourcePos(displayPos: Int): Int {
        if (isIdentity) return if (displayParaStarts.size == 1) displayPos else displayPos.coerceIn(0, displayParaStarts.last())
        val p = paragraphAt(displayParaStarts, displayPos)
        return mapWithin(displayPos, displayParaStarts, sourceParaStarts, p)
    }

    fun pageStartToSourcePos(displayPos: Int): Int {
        val sourcePos = displayToSourcePos(displayPos)
        return if (sourceToDisplayPos(sourcePos) < displayPos && sourcePos < sourceParaStarts.last()) {
            sourcePos + 1
        } else sourcePos
    }

    private fun paragraphAt(starts: IntArray, position: Int): Int {
        val pos = position.coerceIn(0, starts.last())
        var low = 0
        var high = starts.lastIndex
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (starts[mid] <= pos) low = mid + 1 else high = mid - 1
        }
        return high.coerceIn(0, starts.lastIndex - 1)
    }

    private fun mapWithin(pos: Int, from: IntArray, to: IntArray, p: Int): Int {
        val fromStart = from[p]
        val fromEnd = from[p + 1]
        val toStart = to[p]
        val toEnd = to[p + 1]
        if (fromEnd <= fromStart) return toStart.coerceIn(toStart, toEnd)
        val offset = (pos.coerceIn(fromStart, fromEnd) - fromStart).toFloat() / (fromEnd - fromStart)
        return (toStart + ((toEnd - toStart) * offset).roundToInt()).coerceIn(toStart, toEnd)
    }

    companion object {
        val IDENTITY = PositionMapper(intArrayOf(0), intArrayOf(0))
    }
}
