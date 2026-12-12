package io.legado.app.ui.book.search

import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View.GONE
import android.view.View.VISIBLE
import android.widget.TextView
import androidx.activity.viewModels
import androidx.appcompat.widget.SearchView
import androidx.core.graphics.ColorUtils as AndroidColorUtils
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.flexbox.FlexboxLayoutManager
import io.legado.app.R
import io.legado.app.base.VMBaseActivity
import io.legado.app.constant.AppLog
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.SearchBook
import io.legado.app.data.entities.SearchKeyword
import io.legado.app.databinding.ActivityBookSearchBinding
import io.legado.app.help.book.isNotShelf
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.theme.Selector
import io.legado.app.lib.theme.UiStyleHelper
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.lib.theme.primaryColor
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.secondaryTextColor
import io.legado.app.ui.about.AppLogDialog
import io.legado.app.ui.book.info.BookInfoActivity
import io.legado.app.ui.book.source.manage.BookSourceActivity
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.applyNavigationBarMargin
import io.legado.app.utils.applyNavigationBarPadding
import io.legado.app.utils.applyTint
import io.legado.app.utils.dpToPx
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.gone
import io.legado.app.utils.invisible
import io.legado.app.utils.putPrefBoolean
import io.legado.app.utils.setEdgeEffectColor
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.startActivity
import io.legado.app.utils.startActivityForBook
import io.legado.app.utils.viewbindingdelegate.viewBinding
import io.legado.app.utils.visible
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import splitties.init.appCtx
import kotlin.math.abs

class SearchActivity : VMBaseActivity<ActivityBookSearchBinding, SearchViewModel>(),
    BookAdapter.CallBack,
    BookshelfSearchAdapter.CallBack,
    HistoryKeyAdapter.CallBack,
    SearchScopeDialog.Callback,
    SearchAdapter.CallBack {

    override val binding by viewBinding(ActivityBookSearchBinding::inflate)
    override val viewModel by viewModels<SearchViewModel>()

    private val adapter by lazy { SearchAdapter(this, this) }
    private val bookAdapter by lazy {
        BookAdapter(this, this).apply {
            setHasStableIds(true)
        }
    }
    private val bookshelfSearchAdapter by lazy {
        BookshelfSearchAdapter(this, this)
    }
    private val historyKeyAdapter by lazy {
        HistoryKeyAdapter(this, this).apply {
            setHasStableIds(true)
        }
    }
    private val searchView: SearchView by lazy {
        binding.titleBar.findViewById(R.id.search_view)
    }
    private var menu: Menu? = null
    private var historyFlowJob: Job? = null
    private var booksFlowJob: Job? = null
    private var bookshelfOnlyFlowJob: Job? = null
    private var bookshelfOnlyMode = false
    private var userToggledBookshelfMode = false
    private var isManualStopSearch = false

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        binding.llInputHelp.setBackgroundColor(backgroundColor)
        binding.llBookshelfMode.setBackgroundColor(backgroundColor)
        initRecyclerView()
        initFilterBar()
        initSearchView()
        initOtherView()
        initData()
        receiptIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receiptIntent(intent)
    }

    override fun onCompatCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.book_search, menu)
        this.menu = menu
        return super.onCompatCreateOptionsMenu(menu)
    }

    override fun onCompatOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.menu_search_scope -> alertSearchScope()
            R.id.menu_source_manage -> startActivity<BookSourceActivity>()
            R.id.menu_log -> showDialogFragment(AppLogDialog())
        }
        return super.onCompatOptionsItemSelected(item)
    }

    private fun initFilterBar() {
        binding.hsvFilterBar.background = UiStyleHelper.createHairlineBottomBarDrawable(backgroundColor)
        binding.tvFilterBookshelf.setOnClickListener {
            UiStyleHelper.performLightHaptic(it)
            userToggledBookshelfMode = true
            setBookshelfOnlyMode(!bookshelfOnlyMode)
        }
        binding.tvFilterPrecision.setOnClickListener {
            UiStyleHelper.performLightHaptic(it)
            val next = !getPrefBoolean(PreferKey.precisionSearch)
            putPrefBoolean(PreferKey.precisionSearch, next)
            updateFilterPills()
            if (!bookshelfOnlyMode && !binding.llInputHelp.isVisible) {
                searchView.query?.toString()?.trim()?.takeIf { q -> q.isNotEmpty() }?.let { q ->
                    searchView.setQuery(q, true)
                }
            }
        }
        binding.tvFilterScope.setOnClickListener {
            UiStyleHelper.performLightHaptic(it)
            alertSearchScope()
        }
        UiStyleHelper.applyPressFeedback(binding.tvFilterBookshelf, 0.96f)
        UiStyleHelper.applyPressFeedback(binding.tvFilterPrecision, 0.96f)
        UiStyleHelper.applyPressFeedback(binding.tvFilterScope, 0.96f)
        updateFilterPills()
    }

    private fun createFilterPillDrawable(active: Boolean): GradientDrawable {
        val bgColor = backgroundColor
        val fill = when {
            AppConfig.isEInkMode -> if (active) primaryTextColor else bgColor
            active -> AndroidColorUtils.blendARGB(bgColor, accentColor, 0.14f)
            else -> UiStyleHelper.tonalSurfaceColor(bgColor)
        }
        val stroke = when {
            AppConfig.isEInkMode -> primaryTextColor
            active -> AndroidColorUtils.blendARGB(bgColor, accentColor, 0.42f)
            else -> UiStyleHelper.hairlineColor(bgColor)
        }
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 15f.dpToPx()
            setColor(fill)
            setStroke(1, stroke)
        }
    }

    private fun styleFilterPill(tv: TextView, active: Boolean) {
        tv.background = createFilterPillDrawable(active)
        tv.setTextColor(
            when {
                AppConfig.isEInkMode && active -> backgroundColor
                active -> accentColor
                else -> secondaryTextColor
            }
        )
    }

    private fun updateFilterPills() {
        val precision = getPrefBoolean(PreferKey.precisionSearch)
        val scope = viewModel.searchScope
        val scopeActive = !scope.isAll()
        styleFilterPill(binding.tvFilterBookshelf, bookshelfOnlyMode)
        styleFilterPill(binding.tvFilterPrecision, precision)
        styleFilterPill(binding.tvFilterScope, scopeActive)
        binding.tvFilterScope.text = "范围：${scope.display} ▾"
        binding.tvFilterPrecision.isVisible = !bookshelfOnlyMode
        binding.tvFilterScope.isVisible = !bookshelfOnlyMode
    }

    private fun setBookshelfOnlyMode(enabled: Boolean) {
        if (bookshelfOnlyMode == enabled) return
        bookshelfOnlyMode = enabled
        updateFilterPills()
        val key = searchView.query?.toString()?.trim().orEmpty()
        if (enabled) {
            viewModel.stop()
            binding.refreshProgressBar.isAutoLoading = false
            binding.refreshProgressBar.gone()
            binding.fbStartStop.invisible()
            binding.llInputHelp.gone()
            binding.llBookshelfMode.visible()
            searchView.queryHint = "搜索书架中的书名或作者"
            upBookshelfOnlyResults(key)
        } else {
            bookshelfOnlyFlowJob?.cancel()
            binding.llBookshelfMode.gone()
            searchView.queryHint = getString(R.string.search_book_key)
            if (key.isEmpty() || adapter.isEmpty()) {
                visibleInputHelp(true)
            } else {
                visibleInputHelp(false)
            }
        }
    }

    private fun upBookshelfOnlyResults(key: String) {
        bookshelfOnlyFlowJob?.cancel()
        bookshelfOnlyFlowJob = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                val flow = if (key.isBlank()) {
                    appDb.bookDao.flowAll()
                } else {
                    appDb.bookDao.flowSearch(key)
                }
                flow.map { raw ->
                    raw.filterNot { it.isNotShelf }.sortedByDescending { it.durChapterTime }
                }.catch {
                    AppLog.put("书架本地搜索失败\n${it.localizedMessage}", it)
                }.flowOn(IO).conflate().collect { list ->
                    bookshelfSearchAdapter.setItems(list)
                    binding.tvBookshelfEmpty.isVisible = list.isEmpty()
                    binding.tvBookshelfCount.text = if (key.isBlank()) {
                        "书架共 ${list.size} 本（点击直接阅读，长按看详情）"
                    } else {
                        "书架内找到 ${list.size} 本"
                    }
                }
            }
        }
    }

    private fun initSearchView() {
        searchView.applyTint(primaryTextColor)
        searchView.isSubmitButtonEnabled = true
        searchView.queryHint = getString(R.string.search_book_key)
        searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String): Boolean {
                searchView.clearFocus()
                val searchKey = query.trim()
                if (bookshelfOnlyMode) {
                    upBookshelfOnlyResults(searchKey)
                    return true
                }
                searchKey.let {
                    isManualStopSearch = false
                    viewModel.saveSearchKey(it)
                    viewModel.searchKey = ""
                    viewModel.search(it)
                }
                visibleInputHelp(false)
                return true
            }

            override fun onQueryTextChange(newText: String): Boolean {
                val key = newText.trim()
                if (bookshelfOnlyMode) {
                    upBookshelfOnlyResults(key)
                    return true
                }
                viewModel.stop()
                binding.fbStartStop.invisible()
                upHistory(key)
                return false
            }
        })
        searchView.setOnQueryTextFocusChangeListener { _, hasFocus ->
            if (bookshelfOnlyMode) return@setOnQueryTextFocusChangeListener
            if (binding.refreshProgressBar.isAutoLoading || (!hasFocus && adapter.isNotEmpty() && searchView.query.isNotBlank())) {
                visibleInputHelp(false)
            } else {
                visibleInputHelp(true)
            }
        }
        visibleInputHelp(true)
    }

    private fun initRecyclerView() {
        binding.recyclerView.setEdgeEffectColor(primaryColor)
        binding.rvBookshelfSearch.setEdgeEffectColor(primaryColor)
        binding.rvBookshelfOnly.setEdgeEffectColor(primaryColor)
        binding.rvHistoryKey.setEdgeEffectColor(primaryColor)
        binding.rvBookshelfSearch.layoutManager = FlexboxLayoutManager(this)
        binding.rvBookshelfSearch.adapter = bookAdapter
        binding.rvBookshelfSearch.applyNavigationBarMargin()
        binding.rvBookshelfOnly.layoutManager = LinearLayoutManager(this)
        binding.rvBookshelfOnly.adapter = bookshelfSearchAdapter
        binding.rvBookshelfOnly.itemAnimator = null
        binding.rvBookshelfOnly.applyNavigationBarPadding()
        binding.rvHistoryKey.layoutManager = FlexboxLayoutManager(this)
        binding.rvHistoryKey.adapter = historyKeyAdapter
        binding.rvHistoryKey.applyNavigationBarMargin()
        binding.recyclerView.layoutManager = LinearLayoutManager(this)
        binding.recyclerView.adapter = adapter
        binding.recyclerView.itemAnimator = null
        binding.recyclerView.applyNavigationBarPadding()
        adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
                super.onItemRangeInserted(positionStart, itemCount)
                if (positionStart == 0) {
                    binding.recyclerView.scrollToPosition(0)
                }
            }

            override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) {
                super.onItemRangeMoved(fromPosition, toPosition, itemCount)
                if (toPosition == 0) {
                    binding.recyclerView.scrollToPosition(0)
                }
            }
        })
        binding.recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                super.onScrolled(recyclerView, dx, dy)
                if (!recyclerView.canScrollVertically(1)) {
                    val layoutManager = recyclerView.layoutManager as LinearLayoutManager
                    val lastPosition = layoutManager.findLastCompletelyVisibleItemPosition()
                    if (lastPosition == RecyclerView.NO_POSITION) {
                        return
                    }
                    val lastView = layoutManager.findViewByPosition(lastPosition)
                    if (lastView == null) {
                        scrollToBottom()
                        return
                    }
                    val bottom =
                        abs(lastView.bottom - recyclerView.height) - recyclerView.paddingBottom
                    if (bottom <= 1) {
                        scrollToBottom()
                    }
                }
            }
        })
    }

    private fun initOtherView() {
        binding.fbStartStop.backgroundTintList =
            Selector.colorBuild()
                .setDefaultColor(accentColor)
                .setPressedColor(ColorUtils.darkenColor(accentColor))
                .create()
        binding.fbStartStop.setOnClickListener {
            if (viewModel.isSearchLiveData.value == true) {
                isManualStopSearch = true
                viewModel.stop()
                binding.refreshProgressBar.isAutoLoading = false
            } else {
                viewModel.search("")
            }
        }
        binding.fbStartStop.applyNavigationBarMargin(true)
        binding.tvClearHistory.setOnClickListener { alertClearHistory() }
    }

    private fun initData() {
        viewModel.searchScope.stateLiveData.observe(this) {
            updateFilterPills()
            if (!bookshelfOnlyMode && !binding.llInputHelp.isVisible) {
                searchView.query?.toString()?.trim()?.let {
                    searchView.setQuery(it, true)
                }
            }
        }
        viewModel.isSearchLiveData.observe(this) {
            if (it) {
                startSearch()
            } else {
                searchFinally()
            }
        }
        viewModel.searchBookLiveData.observe(this) {
            adapter.setItems(it)
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                viewModel.resume()
                try {
                    awaitCancellation()
                } finally {
                    viewModel.pause()
                }
            }
        }
    }

    /**
     * 处理传入数据
     */
    private fun receiptIntent(intent: Intent? = null) {
        val searchScope = intent?.getStringExtra("searchScope")
        searchScope?.let {
            viewModel.searchScope.update(searchScope, false)
        }
        val key = intent?.getStringExtra("key")
        if (intent?.hasExtra("bookshelfOnly") == true) {
            setBookshelfOnlyMode(intent.getBooleanExtra("bookshelfOnly", false))
            applyInitialQuery(key)
        } else if (searchScope != null) {
            setBookshelfOnlyMode(false)
            applyInitialQuery(key)
        } else {
            lifecycleScope.launch {
                val noEnabledSources = withContext(IO) {
                    appDb.bookSourceDao.allEnabledPart.isEmpty()
                }
                if (noEnabledSources && !userToggledBookshelfMode) {
                    setBookshelfOnlyMode(true)
                }
                applyInitialQuery(key)
            }
        }
    }

    private fun applyInitialQuery(key: String?) {
        if (key.isNullOrBlank()) {
            searchView.findViewById<TextView>(androidx.appcompat.R.id.search_src_text)
                .requestFocus()
        } else {
            searchView.setQuery(key, true)
        }
    }

    /**
     * 滚动到底部事件
     */
    private fun scrollToBottom() {
        if (isManualStopSearch) {
            return
        }
        if (viewModel.isSearchLiveData.value == false
            && viewModel.searchKey.isNotEmpty()
            && viewModel.hasMore
        ) {
            viewModel.search("")
        }
    }

    /**
     * 打开关闭输入帮助
     */
    private fun visibleInputHelp(visible: Boolean) {
        if (visible) {
            upHistory(searchView.query.toString())
            binding.llInputHelp.visibility = VISIBLE
        } else {
            binding.llInputHelp.visibility = GONE
        }
    }

    /**
     * 更新搜索历史
     */
    private fun upHistory(key: String? = null) {
        booksFlowJob?.cancel()
        booksFlowJob = lifecycleScope.launch {
            if (key.isNullOrBlank()) {
                binding.tvBookShow.gone()
                binding.rvBookshelfSearch.gone()
            } else {
                appDb.bookDao.flowSearch(key).conflate().collect {
                    if (it.isEmpty()) {
                        binding.tvBookShow.gone()
                        binding.rvBookshelfSearch.gone()
                    } else {
                        binding.tvBookShow.visible()
                        binding.rvBookshelfSearch.visible()
                    }
                    bookAdapter.setItems(it)
                }
            }
        }
        historyFlowJob?.cancel()
        historyFlowJob = lifecycleScope.launch {
            when {
                key.isNullOrBlank() -> appDb.searchKeywordDao.flowByTime()
                else -> appDb.searchKeywordDao.flowSearch(key)
            }.catch {
                AppLog.put("搜索界面获取搜索历史数据失败\n${it.localizedMessage}", it)
            }.flowOn(IO).conflate().collect {
                historyKeyAdapter.setItems(it)
                if (it.isEmpty()) {
                    binding.tvClearHistory.invisible()
                } else {
                    binding.tvClearHistory.visible()
                }
            }
        }
    }

    /**
     * 开始搜索
     */
    private fun startSearch() {
        binding.refreshProgressBar.visible()
        binding.refreshProgressBar.isAutoLoading = true
        binding.fbStartStop.setImageResource(R.drawable.ic_stop_black_24dp)
        binding.fbStartStop.visible()
    }

    /**
     * 搜索结束
     */
    private fun searchFinally() {
        binding.refreshProgressBar.isAutoLoading = false
        binding.refreshProgressBar.gone()
        if (!isManualStopSearch && viewModel.hasMore) {
            binding.fbStartStop.setImageResource(R.drawable.ic_play_24dp)
        } else {
            binding.fbStartStop.invisible()
        }
    }

    override fun observeLiveBus() {
        viewModel.upAdapterLiveData.observe(this) {
            adapter.notifyItemRangeChanged(0, adapter.itemCount, bundleOf(it to null))
        }
        viewModel.searchFinishLiveData.observe(this) { isEmpty ->
            if (bookshelfOnlyMode || !isEmpty || viewModel.searchScope.isAll()) return@observe
            alert("搜索结果为空") {
                val precisionSearch = appCtx.getPrefBoolean(PreferKey.precisionSearch)
                val displayScope = viewModel.searchScope.display
                if (precisionSearch) {
                    setMessage("${displayScope}分组搜索结果为空，是否关闭精准搜索？")
                    yesButton {
                        appCtx.putPrefBoolean(PreferKey.precisionSearch, false)
                        updateFilterPills()
                        viewModel.searchKey = ""
                        viewModel.search(searchView.query.toString())
                    }
                } else {
                    setMessage("${displayScope}分组搜索结果为空，是否切换到全部分组？")
                    yesButton {
                        viewModel.searchScope.update("")
                    }
                }
                noButton()
            }
        }
    }

    /**
     * 显示书籍详情
     */
    override fun showBookInfo(name: String, author: String, bookUrl: String) {
        startActivity<BookInfoActivity> {
            putExtra("name", name)
            putExtra("author", author)
            putExtra("bookUrl", bookUrl)
        }
    }

    /**
     * 是否已经加入书架
     */
    override fun isInBookshelf(book: SearchBook): Boolean {
        return viewModel.isInBookShelf(book)
    }

    override fun openBook(book: Book) {
        startActivityForBook(book)
    }

    /**
     * 显示书籍详情
     */
    override fun showBookInfo(book: Book) {
        showBookInfo(book.name, book.author, book.bookUrl)
    }

    /**
     * 点击历史关键字
     */
    override fun searchHistory(key: String) {
        lifecycleScope.launch {
            when {
                searchView.query.toString() == key -> {
                    searchView.setQuery(key, true)
                }

                withContext(IO) { appDb.bookDao.findByName(key).isEmpty() } -> {
                    searchView.setQuery(key, true)
                }

                else -> {
                    searchView.setQuery(key, false)
                }
            }
        }
    }

    /**
     * 删除搜索记录
     */
    override fun deleteHistory(searchKeyword: SearchKeyword) {
        viewModel.deleteHistory(searchKeyword)
    }


    override fun onSearchScopeOk(searchScope: SearchScope) {
        if (bookshelfOnlyMode) {
            setBookshelfOnlyMode(false)
        }
        viewModel.searchScope.update(searchScope.toString())
    }

    private fun alertSearchScope() {
        showDialogFragment(SearchScopeDialog.newInstance(viewModel.searchScope.toString()))
    }

    private fun alertClearHistory() {
        alert(R.string.draw) {
            setMessage(R.string.sure_clear_search_history)
            yesButton {
                viewModel.clearHistory()
            }
            noButton()
        }
    }

    companion object {

        fun start(context: Context, key: String?) {
            context.startActivity<SearchActivity> {
                putExtra("key", key)
            }
        }

    }
}