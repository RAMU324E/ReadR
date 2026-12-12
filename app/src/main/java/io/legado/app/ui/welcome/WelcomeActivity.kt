package io.legado.app.ui.welcome

import android.content.Intent
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import androidx.core.view.postDelayed
import androidx.lifecycle.lifecycleScope
import io.legado.app.base.BaseActivity
import io.legado.app.constant.PreferKey
import io.legado.app.constant.Theme
import io.legado.app.data.appDb
import io.legado.app.databinding.ActivityWelcomeBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ThemeConfig
import io.legado.app.lib.theme.UiStyleHelper
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.lib.theme.getPrimaryTextColor
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.main.MainActivity
import io.legado.app.utils.BitmapUtils
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.dpToPx
import io.legado.app.utils.fullScreen
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.getPrefString
import io.legado.app.utils.setNavigationBarColorAuto
import io.legado.app.utils.setStatusBarColorAuto
import io.legado.app.utils.startActivity
import io.legado.app.utils.viewbindingdelegate.viewBinding
import io.legado.app.utils.visible
import io.legado.app.utils.windowSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

open class WelcomeActivity : BaseActivity<ActivityWelcomeBinding>() {

    override val binding by viewBinding(ActivityWelcomeBinding::inflate)

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        // 避免从桌面启动程序后，会重新实例化入口类的activity
        if (intent.flags and Intent.FLAG_ACTIVITY_BROUGHT_TO_FRONT != 0) {
            finish()
            return
        }
        // Android 12+ 已由系统 SplashScreen 承接启动过渡，非自定义欢迎页直接进入主界面，避免二次闪屏
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !getPrefBoolean(PreferKey.customWelcome)) {
            startMainActivity(skipTransition = true)
            return
        }
        binding.root.setBackgroundColor(backgroundColor)
        binding.tvTitle.setTextColor(getPrimaryTextColor(ColorUtils.isColorLight(backgroundColor)))
        binding.vwTitleLine.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 2f.dpToPx()
            setColor(ColorUtils.withAlpha(accentColor, 0.72f))
        }
        binding.tvSubTitle.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(accentColor)
        }
        if (!AppConfig.isEInkMode) {
            binding.tvLegado.alpha = 0f
            binding.tvLegado.translationY = 10f.dpToPx()
            binding.tvLegado.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(240L)
                .setInterpolator(UiStyleHelper.easeOutInterpolator)
                .start()
        }
        binding.root.postDelayed(380) { startMainActivity() }
    }

    override fun upNavigationBarColor() {
        setNavigationBarColorAuto(backgroundColor)
    }

    override fun setupSystemBar() {
        fullScreen()
        setStatusBarColorAuto(backgroundColor, true, fullScreen)
        upNavigationBarColor()
    }

    override fun upBackgroundImage() {
        if (getPrefBoolean(PreferKey.customWelcome)) {
            kotlin.runCatching {
                when (ThemeConfig.getTheme()) {
                    Theme.Dark -> getPrefString(PreferKey.welcomeImageDark)?.let { path ->
                        val size = windowManager.windowSize
                        BitmapUtils.decodeBitmap(path, size.widthPixels, size.heightPixels).let {
                            binding.tvLegado.visible(AppConfig.welcomeShowTextDark)
                            binding.ivBook.visible(AppConfig.welcomeShowIconDark)
                            binding.tvGzh.visible(AppConfig.welcomeShowTextDark)
                            window.decorView.background = BitmapDrawable(resources, it)
                            return
                        }
                    }

                    else -> getPrefString(PreferKey.welcomeImage)?.let { path ->
                        val size = windowManager.windowSize
                        BitmapUtils.decodeBitmap(path, size.widthPixels, size.heightPixels).let {
                            binding.tvLegado.visible(AppConfig.welcomeShowText)
                            binding.ivBook.visible(AppConfig.welcomeShowIcon)
                            binding.tvGzh.visible(AppConfig.welcomeShowText)
                            window.decorView.background = BitmapDrawable(resources, it)
                            return
                        }
                    }
                }
            }
        }
        super.upBackgroundImage()
    }

    private fun startMainActivity(skipTransition: Boolean = false) {
        if (!getPrefBoolean(PreferKey.defaultToRead)) {
            launchMainAndFinish(openLastRead = false, skipTransition = skipTransition)
            return
        }
        lifecycleScope.launch(Dispatchers.IO) {
            val hasLastReadBook = appDb.bookDao.lastReadBook != null
            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed) return@withContext
                launchMainAndFinish(openLastRead = hasLastReadBook, skipTransition = skipTransition)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun launchMainAndFinish(openLastRead: Boolean, skipTransition: Boolean) {
        startActivity<MainActivity>()
        if (openLastRead) {
            startActivity<ReadBookActivity>()
        }
        if (skipTransition) {
            overridePendingTransition(0, 0)
        } else if (!AppConfig.isEInkMode) {
            overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        }
        finish()
    }

}