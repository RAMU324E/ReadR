package io.legado.app.ui.widget.code

import android.content.Context
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.text.*
import android.text.style.ForegroundColorSpan
import android.util.AttributeSet
import androidx.annotation.ColorInt
import io.legado.app.ui.widget.text.ScrollMultiAutoCompleteTextView
import java.util.regex.Matcher
import java.util.regex.Pattern

@Suppress("unused")
class CodeView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    ScrollMultiAutoCompleteTextView(context, attrs) {

    private var modified = true
    private val mUpdateHandler = Handler(Looper.getMainLooper())
    private val displayDensity = resources.displayMetrics.density
    private val mSyntaxPatternMap: MutableMap<Pattern, Int> = HashMap()
    private val mIndentCharacterList = listOf('{', '+', '-', '*', '/', '=')

    private val mUpdateRunnable = Runnable {
        val source = text
        highlightWithoutChange(source)
    }

    private val mEditorTextWatcher: TextWatcher = object : TextWatcher {
        override fun beforeTextChanged(
            charSequence: CharSequence,
            start: Int,
            before: Int,
            count: Int
        ) = Unit

        override fun onTextChanged(
            charSequence: CharSequence,
            start: Int,
            before: Int,
            count: Int
        ) {
            if (!modified) return
            if (mSyntaxPatternMap.isNotEmpty()) {
                mUpdateHandler.postDelayed(mUpdateRunnable, UPDATE_DELAY_MS)
            }
        }

        override fun afterTextChanged(editable: Editable) = Unit
    }

    init {
        setTokenizer(KeywordTokenizer())
        filters = arrayOf(
            InputFilter { source, start, end, dest, dStart, dEnd ->
                if (modified && end - start == 1 && start < source.length && dStart < dest.length) {
                    val c = source[start]
                    if (c == '\n') {
                        return@InputFilter autoIndent(source, dest, dStart, dEnd)
                    }
                }
                source
            }
        )
        addTextChangedListener(mEditorTextWatcher)
    }

    override fun showDropDown() {
        val screenPoint = IntArray(2)
        getLocationOnScreen(screenPoint)
        val displayFrame = Rect()
        getWindowVisibleDisplayFrame(displayFrame)
        val position = selectionStart
        val layout = layout
        val line = layout.getLineForOffset(position)
        val verticalDistanceInDp = (750 + 140 * line) / displayDensity
        dropDownVerticalOffset = verticalDistanceInDp.toInt()
        val horizontalDistanceInDp = layout.getPrimaryHorizontal(position) / displayDensity
        dropDownHorizontalOffset = horizontalDistanceInDp.toInt()
        super.showDropDown()
    }

    private fun autoIndent(
        source: CharSequence,
        dest: Spanned,
        dStart: Int,
        dEnd: Int
    ): CharSequence {
        var indent = ""
        var iStart = dStart - 1
        var dataBefore = false
        var pt = 0
        while (iStart > -1) {
            val c = dest[iStart]
            if (c == '\n') break
            if (c != ' ' && c != '\t') {
                if (!dataBefore) {
                    if (mIndentCharacterList.contains(c)) --pt
                    dataBefore = true
                }
                if (c == '(') {
                    --pt
                } else if (c == ')') {
                    ++pt
                }
            }
            --iStart
        }
        if (iStart > -1) {
            val charAtCursor = dest[dStart]
            var iEnd: Int = ++iStart
            while (iEnd < dEnd) {
                val c = dest[iEnd]
                if (charAtCursor != '\n' && c == '/' && iEnd + 1 < dEnd && dest[iEnd] == c) {
                    iEnd += 2
                    break
                }
                if (c != ' ' && c != '\t') {
                    break
                }
                ++iEnd
            }
            indent += dest.subSequence(iStart, iEnd)
        }
        if (pt < 0) {
            indent += "\t"
        }
        return source.toString() + indent
    }

    private fun highlightSyntax(editable: Editable) {
        if (mSyntaxPatternMap.isEmpty()) return
        for (pattern in mSyntaxPatternMap.keys) {
            val color = mSyntaxPatternMap[pattern]!!
            val m = pattern.matcher(editable)
            while (m.find()) {
                createForegroundColorSpan(editable, m, color)
            }
        }
    }

    private fun createForegroundColorSpan(
        editable: Editable,
        matcher: Matcher,
        @ColorInt color: Int
    ) {
        editable.setSpan(
            ForegroundColorSpan(color),
            matcher.start(), matcher.end(),
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
        )
    }

    private fun highlight(editable: Editable): Editable {
        if (editable.length !in 1..1024) {
            return editable
        }
        try {
            clearSpans(editable)
            highlightSyntax(editable)
        } catch (e: IllegalStateException) {
            e.printStackTrace()
        }
        return editable
    }

    private fun highlightWithoutChange(editable: Editable) {
        modified = false
        highlight(editable)
        modified = true
    }

    private fun clearSpans(editable: Editable) {
        val foregroundSpans = editable.getSpans(
            0, editable.length, ForegroundColorSpan::class.java
        )
        var i = foregroundSpans.size
        while (i-- > 0) {
            editable.removeSpan(foregroundSpans[i])
        }
    }

    fun addSyntaxPattern(pattern: Pattern, @ColorInt color: Int) {
        mSyntaxPatternMap[pattern] = color
    }

    companion object {
        private const val UPDATE_DELAY_MS = 500L
    }
}