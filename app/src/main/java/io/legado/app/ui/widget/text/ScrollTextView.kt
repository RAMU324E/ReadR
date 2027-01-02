package io.legado.app.ui.widget.text

import android.annotation.SuppressLint
import android.content.Context
import android.text.method.LinkMovementMethod
import android.util.AttributeSet
import android.view.MotionEvent
import androidx.appcompat.widget.AppCompatTextView
import kotlin.math.min

/**
 * 嵌套惯性滚动 TextView
 */
class ScrollTextView(context: Context, attrs: AttributeSet?) :
    AppCompatTextView(context, attrs) {

    private var scrollHelper: NestedScrollTextHelper? = null

    init {
        scrollHelper = NestedScrollTextHelper(this)
        movementMethod = LinkMovementMethod.getInstance()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        scrollHelper?.initOffsetHeight()
    }

    override fun onTextChanged(
        text: CharSequence,
        start: Int,
        lengthBefore: Int,
        lengthAfter: Int
    ) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
        scrollHelper?.initOffsetHeight()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        scrollHelper?.onDispatchTouchEvent(event)
        return super.dispatchTouchEvent(event)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val result = super.onTouchEvent(event)
        scrollHelper?.onAfterTouchEvent()
        return result
    }

    override fun scrollTo(x: Int, y: Int) {
        super.scrollTo(x, min(y, scrollHelper?.offsetHeight ?: 0))
    }
}
