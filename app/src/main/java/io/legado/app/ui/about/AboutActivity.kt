package io.legado.app.ui.about

import android.os.Bundle
import android.text.Spannable
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.view.Menu
import android.view.MenuItem
import io.legado.app.R
import io.legado.app.base.BaseActivity
import io.legado.app.constant.AppConst.appInfo
import io.legado.app.databinding.ActivityAboutBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiStyleHelper
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.share
import io.legado.app.utils.viewbindingdelegate.viewBinding


class AboutActivity : BaseActivity<ActivityAboutBinding>() {

    override val binding by viewBinding(ActivityAboutBinding::inflate)

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        val cardSurface = UiStyleHelper.cardSurfaceColor(backgroundColor)
        binding.llAbout.background = UiStyleHelper.createRoundedCardDrawable(
            cardSurface,
            if (AppConfig.isEInkMode) 8f else 16f,
            withStroke = true
        )
        binding.tvVersion.text = "v${appInfo.versionName}"
        binding.tvVersion.background = UiStyleHelper.createRoundedCardDrawable(
            if (AppConfig.isEInkMode) cardSurface else ColorUtils.withAlpha(accentColor, 0.14f),
            10f,
            withStroke = AppConfig.isEInkMode
        )
        binding.tvVersion.setTextColor(accentColor)
        val fTag = "aboutFragment"
        var aboutFragment = supportFragmentManager.findFragmentByTag(fTag)
        if (aboutFragment == null) aboutFragment = AboutFragment()
        supportFragmentManager.beginTransaction()
            .replace(R.id.fl_fragment, aboutFragment, fTag)
            .commit()
        binding.tvAppSummary.post {
            kotlin.runCatching {
                val cleanText = binding.tvAppSummary.text.toString().trimStart(' ', '\u3000')
                val spannableString = SpannableString(cleanText)
                val gzh = getString(R.string.legado_gzh)
                val start = spannableString.indexOf(gzh)
                if (start >= 0) {
                    spannableString.setSpan(
                        ForegroundColorSpan(accentColor),
                        start,
                        start + gzh.length,
                        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }
                binding.tvAppSummary.text = spannableString
            }
        }
    }

    override fun onCompatCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.about, menu)
        return super.onCompatCreateOptionsMenu(menu)
    }

    override fun onCompatOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.menu_share_it -> share(
                getString(R.string.app_share_description),
                getString(R.string.app_name)
            )
        }
        return super.onCompatOptionsItemSelected(item)
    }

}
