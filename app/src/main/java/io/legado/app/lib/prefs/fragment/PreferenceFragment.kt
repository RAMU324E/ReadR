package io.legado.app.lib.prefs.fragment

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.View
import androidx.fragment.app.DialogFragment
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroupAdapter
import androidx.recyclerview.widget.RecyclerView
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.prefs.EditTextPreferenceDialog
import io.legado.app.lib.prefs.ListPreferenceDialog
import io.legado.app.lib.prefs.MultiSelectListPreferenceDialog
import io.legado.app.lib.theme.UiStyleHelper
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.utils.applyNavigationBarPadding
import io.legado.app.utils.dpToPx

abstract class PreferenceFragment : PreferenceFragmentCompat() {

    private val dialogFragmentTag = "androidx.preference.PreferenceFragment.DIALOG"

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        listView.clipToPadding = false
        val isMainTab = activity is io.legado.app.ui.main.MainActivity
        val extraBottom = when {
            isMainTab && AppConfig.isEInkMode -> 84.dpToPx()
            isMainTab -> 108.dpToPx()
            else -> 16.dpToPx()
        }
        val topPad = if (AppConfig.isEInkMode) listView.paddingTop else 6.dpToPx()
        listView.setPadding(
            listView.paddingLeft,
            topPad,
            listView.paddingRight,
            extraBottom
        )
        listView.applyNavigationBarPadding(withInitialPadding = true)
        if (!AppConfig.isEInkMode) {
            setDivider(ColorDrawable(Color.TRANSPARENT))
            setDividerHeight(0)
            listView.addItemDecoration(InsetGroupedDecoration(requireContext().backgroundColor))
        }
    }

    @SuppressLint("RestrictedApi")
    private class InsetGroupedDecoration(canvasColor: Int) : RecyclerView.ItemDecoration() {
        private val horizontalInset = 14.dpToPx()
        private val groupGap = 10.dpToPx()
        private val dividerInsetStart = 16.dpToPx().toFloat()
        private val radius = 15f.dpToPx()

        private val cardColor = UiStyleHelper.cardSurfaceColor(canvasColor)
        private val strokeColor = UiStyleHelper.hairlineColor(cardColor)

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = cardColor
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 0.75f.dpToPx().coerceAtLeast(1f)
            color = strokeColor
        }
        private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = strokeColor
        }
        private val rect = RectF()
        private val path = Path()
        private val cornerRadii = FloatArray(8)
        private val dividerH = 0.6f.dpToPx().coerceAtLeast(1f)

        private fun isCategory(adapter: RecyclerView.Adapter<*>?, pos: Int): Boolean {
            if (adapter !is PreferenceGroupAdapter) return false
            if (pos < 0 || pos >= adapter.itemCount) return true
            return adapter.getItem(pos) is PreferenceCategory
        }

        override fun getItemOffsets(
            outRect: Rect,
            view: View,
            parent: RecyclerView,
            state: RecyclerView.State
        ) {
            val pos = parent.getChildAdapterPosition(view)
            val adapter = parent.adapter
            if (pos == RecyclerView.NO_POSITION || isCategory(adapter, pos)) {
                outRect.set(0, 0, 0, 0)
                return
            }
            val isFirstInGroup = isCategory(adapter, pos - 1)
            val isLastInGroup = isCategory(adapter, pos + 1)
            outRect.set(
                horizontalInset,
                if (isFirstInGroup && pos == 0) 6.dpToPx() else 0,
                horizontalInset,
                if (isLastInGroup) groupGap else 0
            )
        }

        override fun onDraw(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
            val adapter = parent.adapter ?: return
            val childCount = parent.childCount
            if (childCount == 0) return

            var i = 0
            while (i < childCount) {
                val child = parent.getChildAt(i)
                val pos = parent.getChildAdapterPosition(child)
                if (pos == RecyclerView.NO_POSITION || isCategory(adapter, pos)) {
                    i++
                    continue
                }
                // Find contiguous visible run belonging to the same preference group
                val startIdx = i
                var endIdx = i
                while (endIdx + 1 < childCount) {
                    val nextChild = parent.getChildAt(endIdx + 1)
                    val nextPos = parent.getChildAdapterPosition(nextChild)
                    if (nextPos == RecyclerView.NO_POSITION || isCategory(adapter, nextPos)) {
                        break
                    }
                    endIdx++
                }

                val firstView = parent.getChildAt(startIdx)
                val lastView = parent.getChildAt(endIdx)
                val firstPos = parent.getChildAdapterPosition(firstView)
                val lastPos = parent.getChildAdapterPosition(lastView)
                val roundTop = isCategory(adapter, firstPos - 1)
                val roundBottom = isCategory(adapter, lastPos + 1)

                val left = horizontalInset.toFloat()
                val right = (parent.width - horizontalInset).toFloat()
                val top = firstView.top.toFloat()
                val bottom = lastView.bottom.toFloat()
                if (right > left && bottom > top) {
                    rect.set(left, top, right, bottom)
                    if (roundTop && roundBottom) {
                        c.drawRoundRect(rect, radius, radius, fillPaint)
                        c.drawRoundRect(rect, radius, radius, strokePaint)
                    } else {
                        val tr = if (roundTop) radius else 0f
                        val br = if (roundBottom) radius else 0f
                        cornerRadii[0] = tr; cornerRadii[1] = tr
                        cornerRadii[2] = tr; cornerRadii[3] = tr
                        cornerRadii[4] = br; cornerRadii[5] = br
                        cornerRadii[6] = br; cornerRadii[7] = br
                        path.reset()
                        path.addRoundRect(rect, cornerRadii, Path.Direction.CW)
                        c.drawPath(path, fillPaint)
                        c.drawPath(path, strokePaint)
                    }

                    // Indented hairline dividers between items inside the same group
                    for (j in startIdx until endIdx) {
                        val itemView = parent.getChildAt(j)
                        val y = itemView.bottom.toFloat()
                        c.drawRect(
                            left + dividerInsetStart,
                            y - dividerH / 2f,
                            right - dividerInsetStart,
                            y + dividerH / 2f,
                            dividerPaint
                        )
                    }
                }
                i = endIdx + 1
            }
        }
    }

    @SuppressLint("RestrictedApi")
    override fun onDisplayPreferenceDialog(preference: Preference) {

        var handled = false
        if (callbackFragment is OnPreferenceDisplayDialogCallback) {
            handled =
                (callbackFragment as OnPreferenceDisplayDialogCallback)
                    .onPreferenceDisplayDialog(this, preference)
        }
        if (!handled && activity is OnPreferenceDisplayDialogCallback) {
            handled = (activity as OnPreferenceDisplayDialogCallback)
                .onPreferenceDisplayDialog(this, preference)
        }

        if (handled) {
            return
        }

        // check if dialog is already showing
        if (parentFragmentManager.findFragmentByTag(dialogFragmentTag) != null) {
            return
        }

        val dialogFragment: DialogFragment = when (preference) {
            is EditTextPreference -> {
                EditTextPreferenceDialog.newInstance(preference.getKey())
            }
            is ListPreference -> {
                ListPreferenceDialog.newInstance(preference.getKey())
            }
            is MultiSelectListPreference -> {
                MultiSelectListPreferenceDialog.newInstance(preference.getKey())
            }
            else -> {
                throw IllegalArgumentException(
                    "Cannot display dialog for an unknown Preference type: "
                            + preference.javaClass.simpleName
                            + ". Make sure to implement onPreferenceDisplayDialog() to handle "
                            + "displaying a custom dialog for this Preference."
                )
            }
        }
        @Suppress("DEPRECATION")
        dialogFragment.setTargetFragment(this, 0)

        dialogFragment.show(parentFragmentManager, dialogFragmentTag)
    }

}
