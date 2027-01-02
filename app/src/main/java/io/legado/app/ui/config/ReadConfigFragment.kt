package io.legado.app.ui.config

import android.annotation.SuppressLint
import android.content.SharedPreferences
import android.os.Bundle
import android.view.View
import android.view.ViewConfiguration
import androidx.preference.Preference
import io.legado.app.R
import io.legado.app.constant.EventBus
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.lib.prefs.fragment.PreferenceFragment
import io.legado.app.lib.theme.primaryColor
import io.legado.app.model.ReadBook
import io.legado.app.ui.book.read.config.ClickActionConfigDialog
import io.legado.app.ui.book.read.config.PageKeyDialog
import io.legado.app.ui.book.read.page.provider.ChapterProvider
import io.legado.app.ui.widget.number.NumberPickerDialog
import io.legado.app.utils.canvasrecorder.CanvasRecorderFactory
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.postEvent
import io.legado.app.utils.removePref
import io.legado.app.utils.setEdgeEffectColor
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.startActivity

class ReadConfigFragment : PreferenceFragment(),
    SharedPreferences.OnSharedPreferenceChangeListener {

    private val slopSquare by lazy { ViewConfiguration.get(requireContext()).scaledTouchSlop }

    @SuppressLint("RestrictedApi")
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.pref_config_read)
        upPreferenceSummary(PreferKey.pageTouchSlop, slopSquare.toString())
        if (!CanvasRecorderFactory.isSupport) {
            removePref(PreferKey.optimizeRender)
            preferenceScreen.removePreferenceRecursively(PreferKey.optimizeRender)
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        activity?.title = "阅读与翻页"
        listView.setEdgeEffectColor(primaryColor)
    }

    override fun onResume() {
        super.onResume()
        preferenceManager.sharedPreferences?.registerOnSharedPreferenceChangeListener(this)
    }

    override fun onPause() {
        preferenceManager.sharedPreferences?.unregisterOnSharedPreferenceChangeListener(this)
        super.onPause()
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        when (preference.key) {
            "customPageKey" -> {
                PageKeyDialog(requireContext()).show()
                return true
            }

            "clickRegionalConfig" -> {
                showDialogFragment<ClickActionConfigDialog>()
                return true
            }

            "typography_setting_jump" -> {
                startActivity<ConfigActivity> {
                    putExtra("configTag", ConfigTag.TYPOGRAPHY_CONFIG)
                }
                return true
            }

            PreferKey.pageTouchSlop -> {
                NumberPickerDialog(requireContext())
                    .setTitle(getString(R.string.page_touch_slop_dialog_title))
                    .setMaxValue(9999)
                    .setMinValue(0)
                    .setValue(AppConfig.pageTouchSlop)
                    .show {
                        AppConfig.pageTouchSlop = it
                        if (ReadBook.callBack != null) {
                            postEvent(EventBus.UP_CONFIG, arrayListOf(4))
                        }
                    }
                return true
            }
        }
        return super.onPreferenceTreeClick(preference)
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        val active = ReadBook.callBack != null
        when (key) {
            PreferKey.hideStatusBar -> {
                ReadBookConfig.hideStatusBar = getPrefBoolean(PreferKey.hideStatusBar)
                if (active) postEvent(EventBus.UP_CONFIG, arrayListOf(0, 2))
            }

            PreferKey.hideNavigationBar -> {
                ReadBookConfig.hideNavigationBar = getPrefBoolean(PreferKey.hideNavigationBar)
                if (active) postEvent(EventBus.UP_CONFIG, arrayListOf(0, 2))
            }

            PreferKey.keepLight -> if (active) postEvent(key, true)
            PreferKey.textSelectAble -> if (active) postEvent(key, getPrefBoolean(key))

            PreferKey.showBrightnessView -> {
                if (active) postEvent(PreferKey.showBrightnessView, "")
            }

            PreferKey.doublePageHorizontal -> {
                if (active) {
                    ChapterProvider.upLayout()
                    ReadBook.loadContent(false)
                }
            }

            PreferKey.showReadTitleAddition,
            PreferKey.readBarStyleFollowPage -> {
                if (active) postEvent(EventBus.UPDATE_READ_ACTION_BAR, true)
            }

            PreferKey.progressBarBehavior -> {
                if (active) postEvent(EventBus.UP_SEEK_BAR, true)
            }

            PreferKey.noAnimScrollPage -> {
                ReadBook.callBack?.upPageAnim()
            }

            PreferKey.optimizeRender -> {
                if (active) {
                    ChapterProvider.upStyle()
                    ReadBook.callBack?.upPageAnim(true)
                    ReadBook.loadContent(false)
                }
            }

            PreferKey.paddingDisplayCutouts -> {
                if (active) postEvent(EventBus.UP_CONFIG, arrayListOf(2))
            }
        }
    }

    private fun upPreferenceSummary(preferenceKey: String, value: String?) {
        val preference = findPreference<Preference>(preferenceKey) ?: return
        if (preferenceKey == PreferKey.pageTouchSlop) {
            preference.summary = getString(R.string.page_touch_slop_summary, value)
        }
    }
}
