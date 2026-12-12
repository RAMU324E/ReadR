@file:Suppress("DEPRECATION")

package io.legado.app.ui.main.bookshelf.style1

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.widget.SearchView
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.FragmentStatePagerAdapter
import com.google.android.material.tabs.TabLayout
import io.legado.app.R
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookGroup
import io.legado.app.databinding.FragmentBookshelf1Binding
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiStyleHelper
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.lib.theme.primaryColor
import io.legado.app.ui.book.group.GroupEditDialog
import io.legado.app.ui.book.search.SearchActivity
import io.legado.app.ui.main.bookshelf.BaseBookshelfFragment
import io.legado.app.ui.main.bookshelf.style1.books.BooksFragment
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.dpToPx
import io.legado.app.utils.getCompatColor
import io.legado.app.utils.isCreated
import io.legado.app.utils.setEdgeEffectColor
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlin.collections.set

/**
 * 书架界面
 */
class BookshelfFragment1() : BaseBookshelfFragment(R.layout.fragment_bookshelf1),
    TabLayout.OnTabSelectedListener,
    SearchView.OnQueryTextListener {

    constructor(position: Int) : this() {
        val bundle = Bundle()
        bundle.putInt("position", position)
        arguments = bundle
    }

    private val binding by viewBinding(FragmentBookshelf1Binding::bind)
    private val adapter by lazy { TabFragmentPageAdapter(childFragmentManager) }
    private val tabLayout: TabLayout by lazy {
        binding.titleBar.findViewById(R.id.tab_layout)
    }
    private val bookGroups = mutableListOf<BookGroup>()
    private val fragmentMap = hashMapOf<Long, BooksFragment>()
    private var progressFilter = BooksFragment.FILTER_ALL
    override val groupId: Long get() = selectedGroup?.groupId ?: 0

    override val books: List<Book>
        get() {
            val fragment = fragmentMap[groupId]
            return fragment?.getBooks() ?: emptyList()
        }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        setSupportToolbar(binding.titleBar.toolbar)
        initView()
        initBookGroupData()
    }

    private val selectedGroup: BookGroup?
        get() = bookGroups.getOrNull(tabLayout.selectedTabPosition)

    private fun initView() {
        binding.viewPagerBookshelf.setEdgeEffectColor(primaryColor)
        tabLayout.tabMode = TabLayout.MODE_SCROLLABLE
        val accent = requireContext().accentColor
        if (AppConfig.isEInkMode) {
            tabLayout.setSelectedTabIndicator(GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setSize(0, 2.5f.dpToPx().toInt().coerceAtLeast(2))
                setColor(Color.BLACK)
            })
            tabLayout.setSelectedTabIndicatorGravity(TabLayout.INDICATOR_GRAVITY_BOTTOM)
            tabLayout.isTabIndicatorFullWidth = false
            tabLayout.setSelectedTabIndicatorColor(Color.BLACK)
            tabLayout.setTabTextColors(0xFF666666.toInt(), Color.BLACK)
        } else {
            tabLayout.isTabIndicatorFullWidth = true
            tabLayout.setSelectedTabIndicatorColor(ColorUtils.withAlpha(accent, 0.16f))
            val normalText = requireContext().getCompatColor(R.color.secondaryText)
            tabLayout.setTabTextColors(normalText, accent)
        }
        tabLayout.setupWithViewPager(binding.viewPagerBookshelf)
        binding.viewPagerBookshelf.offscreenPageLimit = 1
        binding.viewPagerBookshelf.adapter = adapter
        initProgressFilterBar()
    }

    private fun initProgressFilterBar() = binding.run {
        val chips = listOf(
            chipFilterAll to BooksFragment.FILTER_ALL,
            chipFilterReading to BooksFragment.FILTER_READING,
            chipFilterUnread to BooksFragment.FILTER_UNREAD,
            chipFilterFinished to BooksFragment.FILTER_FINISHED
        )
        chips.forEach { (chip, filter) ->
            chip.setOnClickListener {
                UiStyleHelper.performLightHaptic(it)
                progressFilter = filter
                upProgressFilterChips()
                fragmentMap.values.forEach { frag -> frag.upProgressFilter(filter) }
            }
        }
        upProgressFilterChips()
    }

    private fun upProgressFilterChips() = binding.run {
        val accent = requireContext().accentColor
        val normalBg = UiStyleHelper.tonalSurfaceColor(requireContext().backgroundColor)
        val activeBg = ColorUtils.withAlpha(accent, 0.16f)
        val normalText = requireContext().getCompatColor(R.color.secondaryText)
        val chips = listOf(
            chipFilterAll to BooksFragment.FILTER_ALL,
            chipFilterReading to BooksFragment.FILTER_READING,
            chipFilterUnread to BooksFragment.FILTER_UNREAD,
            chipFilterFinished to BooksFragment.FILTER_FINISHED
        )
        chips.forEach { (chip, filter) ->
            val selected = progressFilter == filter
            if (AppConfig.isEInkMode) {
                chip.background = UiStyleHelper.createRoundedCardDrawable(
                    Color.WHITE,
                    14f,
                    withStroke = selected
                )
                chip.setTextColor(if (selected) Color.BLACK else 0xFF666666.toInt())
            } else {
                chip.background = UiStyleHelper.createRoundedCardDrawable(
                    if (selected) activeBg else normalBg,
                    14f,
                    withStroke = false
                )
                chip.setTextColor(if (selected) accent else normalText)
            }
        }
    }

    override fun toggleProgressFilter() {
        UiStyleHelper.performLightHaptic(binding.titleBar)
        val bar = binding.llProgressFilter
        if (bar.isVisible) {
            bar.animate().cancel()
            bar.visibility = View.GONE
            if (progressFilter != BooksFragment.FILTER_ALL) {
                progressFilter = BooksFragment.FILTER_ALL
                upProgressFilterChips()
                fragmentMap.values.forEach { it.upProgressFilter(progressFilter) }
            }
        } else {
            bar.animate().cancel()
            bar.visibility = View.VISIBLE
            if (AppConfig.isEInkMode) {
                bar.alpha = 1f
            } else {
                bar.alpha = 0f
                bar.animate().alpha(1f).setDuration(150L).start()
            }
        }
    }

    override fun onQueryTextSubmit(query: String?): Boolean {
        SearchActivity.start(requireContext(), query)
        return false
    }

    override fun onQueryTextChange(newText: String?): Boolean {
        return false
    }

    @Synchronized
    override fun upGroup(data: List<BookGroup>) {
        if (data.isEmpty()) {
            appDb.bookGroupDao.enableGroup(BookGroup.IdAll)
        } else {
            if (data != bookGroups) {
                bookGroups.clear()
                bookGroups.addAll(data)
                adapter.notifyDataSetChanged()
                selectLastTab()
                for (i in 0 until adapter.count) {
                    tabLayout.getTabAt(i)?.view?.setOnLongClickListener {
                        showDialogFragment(GroupEditDialog(bookGroups[i]))
                        true
                    }
                }
            }
        }
    }

    override fun upSort() {
        adapter.notifyDataSetChanged()
    }

    private fun selectLastTab() {
        tabLayout.post {
            tabLayout.removeOnTabSelectedListener(this)
            tabLayout.getTabAt(AppConfig.saveTabPosition)?.select()
            tabLayout.addOnTabSelectedListener(this)
        }
    }

    override fun onTabReselected(tab: TabLayout.Tab) {
        selectedGroup?.let { group ->
            fragmentMap[group.groupId]?.let {
                toastOnUi("${group.groupName}(${it.getBooksCount()})")
            }
        }
    }

    override fun onTabUnselected(tab: TabLayout.Tab) = Unit

    override fun onTabSelected(tab: TabLayout.Tab) {
        AppConfig.saveTabPosition = tab.position
    }

    override fun gotoTop() {
        fragmentMap[groupId]?.gotoTop()
    }

    private inner class TabFragmentPageAdapter(fm: FragmentManager) :
        FragmentStatePagerAdapter(fm, BEHAVIOR_RESUME_ONLY_CURRENT_FRAGMENT) {

        override fun getPageTitle(position: Int): CharSequence {
            return bookGroups[position].groupName
        }

        /**
         * 确定视图位置是否更改时调用
         * @return POSITION_NONE 已更改,刷新视图. POSITION_UNCHANGED 未更改,不刷新视图
         */
        override fun getItemPosition(any: Any): Int {
            val fragment = any as BooksFragment
            val position = fragment.position
            val group = bookGroups.getOrNull(position)
            if (fragment.groupId != group?.groupId) {
                return POSITION_NONE
            }
            val bookSort = group.getRealBookSort()
            fragment.setEnableRefresh(group.enableRefresh)
            if (fragment.bookSort != bookSort) {
                fragment.upBookSort(bookSort)
            }
            return POSITION_UNCHANGED
        }

        override fun getItem(position: Int): Fragment {
            val group = bookGroups[position]
            return BooksFragment(position, group)
        }

        override fun getCount(): Int {
            return bookGroups.size
        }

        override fun instantiateItem(container: ViewGroup, position: Int): Any {
            var fragment = super.instantiateItem(container, position) as BooksFragment
            val group = bookGroups[position]
            /**
             * Activity recreate 会复用之前的 Fragment，不正确的需要重新创建
             */
            if (fragment.isCreated && getItemPosition(fragment) == POSITION_NONE) {
                destroyItem(container, position, fragment)
                fragment = super.instantiateItem(container, position) as BooksFragment
            }
            fragmentMap[group.groupId] = fragment
            fragment.upProgressFilter(progressFilter)
            return fragment
        }

    }
}