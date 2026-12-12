package io.legado.app.base

import android.content.DialogInterface
import android.content.DialogInterface.OnDismissListener
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import androidx.annotation.LayoutRes
import androidx.appcompat.widget.Toolbar
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.constant.AppLog
import io.legado.app.help.config.AppConfig
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.lib.theme.ThemeStore
import io.legado.app.lib.theme.UiStyleHelper
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.secondaryTextColor
import io.legado.app.utils.dpToPx
import io.legado.app.utils.setBackgroundKeepPadding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.coroutines.CoroutineContext


abstract class BaseDialogFragment(
    @LayoutRes layoutID: Int,
    private val adaptationSoftKeyboard: Boolean = false
) : DialogFragment(layoutID) {

    private var onDismissListener: OnDismissListener? = null
    private var modernDialogStyled = false
    private var eInkDialogStyled = false

    fun setOnDismissListener(onDismissListener: OnDismissListener?) {
        this.onDismissListener = onDismissListener
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        if (adaptationSoftKeyboard) {
            dialog?.window?.setBackgroundDrawableResource(R.color.transparent)
        } else if (AppConfig.isEInkMode) {
            dialog?.window?.let {
                it.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                val attr = it.attributes
                attr.dimAmount = 0.0f
                attr.windowAnimations = 0
                it.attributes = attr
                it.decorView.setBackgroundKeepPadding(R.color.transparent)
            }
            if (!eInkDialogStyled) {
                eInkDialogStyled = true
                // 修改gravity的时机一般在子类的onStart方法中, 因此需要在onStart之后执行.
                lifecycle.addObserver(LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_START) {
                        when (dialog?.window?.attributes?.gravity) {
                            Gravity.TOP -> view?.setBackgroundResource(R.drawable.bg_eink_border_bottom)
                            Gravity.BOTTOM -> view?.setBackgroundResource(R.drawable.bg_eink_border_top)
                            else -> {
                                val padding = 2.dpToPx();
                                view?.setPadding(padding, padding, padding, padding)
                                view?.setBackgroundResource(R.drawable.bg_eink_border_dialog)
                            }
                        }
                    }
                })
            }
        } else if (!modernDialogStyled) {
            modernDialogStyled = true
            lifecycle.addObserver(LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_START) {
                    applyModernCenteredDialogStyle()
                }
            })
        }
    }

    /**
     * Harmonizes centered floating dialogs across the app with rounded 20dp cards,
     * transparent window frames, and calm integrated toolbars. Leaves bottom sheets
     * and fullscreen dialogs untouched.
     */
    private fun applyModernCenteredDialogStyle() {
        val window = dialog?.window ?: return
        val root = view ?: return
        val attr = window.attributes
        val verticalGravity = attr.gravity and Gravity.VERTICAL_GRAVITY_MASK
        if (verticalGravity == Gravity.BOTTOM || verticalGravity == Gravity.TOP) {
            return
        }
        val screenWidth = root.resources.displayMetrics.widthPixels
        val isFullscreen = (attr.width == ViewGroup.LayoutParams.MATCH_PARENT || attr.width >= screenWidth) &&
            attr.height == ViewGroup.LayoutParams.MATCH_PARENT
        if (isFullscreen) {
            return
        }
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.decorView.setPadding(0, 0, 0, 0)
        window.decorView.background = null
        if ((attr.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND) != 0) {
            attr.dimAmount = 0.34f
        }
        if (attr.width == ViewGroup.LayoutParams.MATCH_PARENT || attr.width >= screenWidth) {
            attr.width = (screenWidth * 0.92f).toInt()
        }
        window.attributes = attr

        val surfaceBg = ThemeStore.backgroundColor()
        val radiusPx = 20f.dpToPx()
        root.background = UiStyleHelper.createRoundedCardDrawable(surfaceBg, 20f)
        root.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                outline.setRoundRect(0, 0, v.width, v.height, radiusPx)
            }
        }
        root.clipToOutline = true

        root.findViewById<Toolbar>(R.id.tool_bar)?.let { toolbar ->
            val ctx = root.context
            val iconColor = ctx.primaryTextColor
            toolbar.background = UiStyleHelper.createHairlineBottomBarDrawable(surfaceBg)
            toolbar.elevation = 0f
            toolbar.setTitleTextColor(iconColor)
            toolbar.setSubtitleTextColor(ctx.secondaryTextColor)
            toolbar.navigationIcon?.mutate()?.setTint(iconColor)
            toolbar.overflowIcon?.mutate()?.setTint(iconColor)
            for (i in 0 until toolbar.menu.size()) {
                toolbar.menu.getItem(i)?.icon?.mutate()?.setTint(iconColor)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            //不加这个android 5.0对话框顶部会有空白
            setStyle(STYLE_NO_TITLE, 0)
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (adaptationSoftKeyboard) {
            view.findViewById<View>(R.id.vw_bg)?.setOnClickListener(null)
            view.setOnClickListener { dismiss() }
        } else if (!AppConfig.isEInkMode) {
            view.setBackgroundColor(ThemeStore.backgroundColor())
        }
        onFragmentCreated(view, savedInstanceState)
        observeLiveBus()
    }

    abstract fun onFragmentCreated(view: View, savedInstanceState: Bundle?)

    override fun show(manager: FragmentManager, tag: String?) {
        kotlin.runCatching {
            //在每个add事务前增加一个remove事务，防止连续的add
            manager.beginTransaction().remove(this).commit()
            super.show(manager, tag)
        }.onFailure {
            AppLog.put("显示对话框失败 tag:$tag", it)
        }
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        onDismissListener?.onDismiss(dialog)
    }

    fun <T> execute(
        scope: CoroutineScope = lifecycleScope,
        context: CoroutineContext = Dispatchers.IO,
        block: suspend CoroutineScope.() -> T
    ) = Coroutine.async(scope, context) { block() }

    open fun observeLiveBus() {
    }
}