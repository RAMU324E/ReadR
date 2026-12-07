package io.legado.app.ui.book.search

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.base.adapter.ItemViewHolder
import io.legado.app.constant.AppLog
import io.legado.app.data.AppDatabase
import io.legado.app.data.appDb
import io.legado.app.data.entities.BookSourcePart
import io.legado.app.databinding.DialogSearchScopeBinding
import io.legado.app.databinding.ItemCheckBoxBinding
import io.legado.app.databinding.ItemRadioButtonBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiStyleHelper
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.secondaryTextColor
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.applyNavigationBarPadding
import io.legado.app.utils.dpToPx
import io.legado.app.utils.flowWithLifecycleAndDatabaseChange
import io.legado.app.utils.setLayout
import io.legado.app.utils.splitNotBlank
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SearchScopeDialog : BaseDialogFragment(R.layout.dialog_search_scope) {

    private val binding by viewBinding(DialogSearchScopeBinding::bind)
    private var sourceFlowJob: Job? = null
    val callback: Callback get() = parentFragment as? Callback ?: activity as Callback
    var groups: List<String> = emptyList()
    val screenSources = arrayListOf<BookSourcePart>()
    var screenText: String? = null
    private var isSourceTab = false
    private var initialSourceUrl: String? = null

    val adapter by lazy {
        RecyclerAdapter()
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.run {
            val bg = requireContext().backgroundColor
            UiStyleHelper.applyZeroBorderSheetWindow(this, bg, dimAmount = 0.28f)
            val attr = attributes
            attr.gravity = Gravity.BOTTOM
            attributes = attr
            if (!AppConfig.isEInkMode) {
                setWindowAnimations(R.style.AppleSheetWindowAnimation)
            }
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, 0.78f)
        }
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        val initialScope = arguments?.getString(ARG_SCOPE).orEmpty()
        if (initialScope.contains("::")) {
            isSourceTab = true
            initialSourceUrl = initialScope.substringAfter("::")
        } else if (initialScope.isNotBlank()) {
            adapter.selectGroups.clear()
            adapter.selectGroups.addAll(initialScope.splitNotBlank(","))
        }
        setupSheetChrome()
        binding.recyclerView.adapter = adapter
        initSearchInput()
        initOtherView()
        updateTabStyle()
        initData()
    }

    private fun setupSheetChrome() {
        val ctx = requireContext()
        val sheetBg = ctx.backgroundColor
        val accent = ctx.accentColor
        val tonalBg = UiStyleHelper.tonalSurfaceColor(sheetBg)

        binding.llRoot.background = if (AppConfig.isEInkMode) {
            null
        } else {
            UiStyleHelper.createTopRoundedSheetDrawable(sheetBg, 24f)
        }
        val handleBar = UiStyleHelper.createDraggableHandleBar(
            ctx,
            sheetBg,
            binding.llRoot,
            windowProvider = { dialog?.window },
            onDismiss = { dismissAllowingStateLoss() }
        )
        binding.llRoot.addView(
            handleBar,
            0,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                28.dpToPx()
            )
        )

        val einkStroke = AppConfig.isEInkMode
        binding.tvAllSource.background = UiStyleHelper.createRoundedCardDrawable(tonalBg, 14f, withStroke = einkStroke)
        binding.tvAllSource.setTextColor(accent)
        binding.llSegment.background = UiStyleHelper.createRoundedCardDrawable(tonalBg, 12f, withStroke = einkStroke)
        binding.etFilter.background = UiStyleHelper.createRoundedCardDrawable(tonalBg, 12f, withStroke = true)
        binding.llBottomBar.background = UiStyleHelper.createHairlineTopBarDrawable(sheetBg)
        binding.llBottomBar.applyNavigationBarPadding(withInitialPadding = true)

        binding.tvCancel.background = UiStyleHelper.createRoundedCardDrawable(tonalBg, 19f, withStroke = einkStroke)
        binding.tvCancel.setTextColor(ctx.secondaryTextColor)
        binding.tvOk.background = UiStyleHelper.createRoundedCardDrawable(accent, 19f, withStroke = false)
        binding.tvOk.setTextColor(if (ColorUtils.isColorLight(accent)) Color.BLACK else Color.WHITE)
        UiStyleHelper.applyPressFeedback(binding.tvOk, 0.96f)
        UiStyleHelper.applyPressFeedback(binding.tvAllSource, 0.96f)
    }

    private fun updateTabStyle() {
        val ctx = requireContext()
        val sheetBg = ctx.backgroundColor
        val activeBg = UiStyleHelper.cardSurfaceColor(sheetBg)
        val activeDrawable = UiStyleHelper.createRoundedCardDrawable(activeBg, 9f, withStroke = true)

        if (!isSourceTab) {
            binding.tvTabGroup.background = activeDrawable
            binding.tvTabGroup.setTextColor(ctx.primaryTextColor)
            binding.tvTabSource.background = null
            binding.tvTabSource.setTextColor(ctx.secondaryTextColor)
        } else {
            binding.tvTabGroup.background = null
            binding.tvTabGroup.setTextColor(ctx.secondaryTextColor)
            binding.tvTabSource.background = activeDrawable
            binding.tvTabSource.setTextColor(ctx.primaryTextColor)
        }
        binding.etFilter.isVisible = isSourceTab
    }

    private fun initSearchInput() {
        binding.etFilter.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                screenText = s?.toString()?.trim()
                if (isSourceTab) {
                    upBookSource(screenText)
                }
            }
        })
    }

    private fun initOtherView() {
        binding.tvTabGroup.setOnClickListener {
            if (isSourceTab) {
                isSourceTab = false
                updateTabStyle()
                upData()
            }
        }
        binding.tvTabSource.setOnClickListener {
            if (!isSourceTab) {
                isSourceTab = true
                updateTabStyle()
                upData()
            }
        }
        binding.tvCancel.setOnClickListener {
            dismissAllowingStateLoss()
        }
        binding.tvAllSource.setOnClickListener {
            UiStyleHelper.performLightHaptic(it)
            callback.onSearchScopeOk(SearchScope(""))
            dismissAllowingStateLoss()
        }
        binding.tvOk.setOnClickListener {
            UiStyleHelper.performLightHaptic(it)
            if (!isSourceTab) {
                callback.onSearchScopeOk(SearchScope(adapter.selectGroups))
            } else {
                val selectSource = adapter.selectSource
                if (selectSource != null) {
                    callback.onSearchScopeOk(SearchScope(selectSource))
                } else {
                    callback.onSearchScopeOk(SearchScope(""))
                }
            }
            dismissAllowingStateLoss()
        }
    }

    private fun initData() {
        viewLifecycleOwner.lifecycleScope.launch {
            groups = withContext(IO) {
                appDb.bookSourceDao.allEnabledGroups()
            }
            upData()
        }
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun upData() {
        if (isSourceTab) {
            upBookSource(screenText)
        } else {
            sourceFlowJob?.cancel()
            adapter.notifyDataSetChanged()
            binding.tvEmpty.isVisible = groups.isEmpty()
            binding.tvEmpty.text = "暂无已启用的书源分组"
        }
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun upBookSource(searchKey: String? = null) {
        sourceFlowJob?.cancel()
        sourceFlowJob = viewLifecycleOwner.lifecycleScope.launch {
            when {
                searchKey.isNullOrEmpty() -> {
                    appDb.bookSourceDao.flowAll()
                }

                else -> {
                    appDb.bookSourceDao.flowSearch(searchKey)
                }
            }.flowWithLifecycleAndDatabaseChange(
                viewLifecycleOwner.lifecycle,
                table = AppDatabase.BOOK_SOURCE_TABLE_NAME
            ).catch {
                AppLog.put("多分组/书源界面更新书源出错", it)
            }.flowOn(IO).conflate().collect { data ->
                screenSources.clear()
                screenSources.addAll(data)
                if (adapter.selectSource == null && !initialSourceUrl.isNullOrBlank()) {
                    adapter.selectSource = data.firstOrNull { it.bookSourceUrl == initialSourceUrl }
                }
                adapter.notifyDataSetChanged()
                binding.tvEmpty.isVisible = screenSources.isEmpty()
                binding.tvEmpty.text = if (searchKey.isNullOrBlank()) "暂无书源" else "未找到匹配书源"
                delay(300)
            }
        }
    }

    inner class RecyclerAdapter : RecyclerView.Adapter<ItemViewHolder>() {

        val selectGroups = arrayListOf<String>()
        var selectSource: BookSourcePart? = null

        override fun getItemViewType(position: Int): Int {
            return if (isSourceTab) 1 else 0
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ItemViewHolder {
            return if (viewType == 1) {
                ItemViewHolder(ItemRadioButtonBinding.inflate(layoutInflater, parent, false))
            } else {
                ItemViewHolder(ItemCheckBoxBinding.inflate(layoutInflater, parent, false))
            }
        }

        override fun onBindViewHolder(
            holder: ItemViewHolder,
            position: Int,
            payloads: MutableList<Any>
        ) {
            if (payloads.isEmpty()) {
                super.onBindViewHolder(holder, position, payloads)
            } else {
                when (holder.binding) {
                    is ItemCheckBoxBinding -> {
                        groups.getOrNull(position)?.let {
                            holder.binding.checkBox.isChecked = selectGroups.contains(it)
                            holder.binding.checkBox.text = it
                        }
                    }

                    is ItemRadioButtonBinding -> {
                        screenSources.getOrNull(position)?.let {
                            holder.binding.radioButton.isChecked = selectSource == it
                            holder.binding.radioButton.text = it.bookSourceName
                        }
                    }
                }
            }
        }

        override fun onBindViewHolder(holder: ItemViewHolder, position: Int) {
            when (holder.binding) {
                is ItemCheckBoxBinding -> {
                    groups.getOrNull(position)?.let {
                        holder.binding.checkBox.isChecked = selectGroups.contains(it)
                        holder.binding.checkBox.text = it
                        holder.binding.checkBox.setOnUserCheckedChangeListener { isChecked ->
                            if (isChecked) {
                                if (!selectGroups.contains(it)) selectGroups.add(it)
                            } else {
                                selectGroups.remove(it)
                            }
                            holder.itemView.post {
                                notifyItemRangeChanged(0, itemCount, "up")
                            }
                        }
                    }
                }

                is ItemRadioButtonBinding -> {
                    screenSources.getOrNull(position)?.let {
                        holder.binding.radioButton.isChecked = selectSource == it
                        holder.binding.radioButton.text = it.bookSourceName
                        holder.binding.radioButton.setOnUserCheckedChangeListener { isChecked ->
                            if (isChecked) {
                                selectSource = it
                            }
                            holder.itemView.post {
                                notifyItemRangeChanged(0, itemCount, "up")
                            }
                        }
                    }
                }
            }
        }

        override fun getItemCount(): Int {
            return if (isSourceTab) {
                screenSources.size
            } else {
                groups.size
            }
        }

    }

    interface Callback {

        /**
         * 搜索范围确认
         */
        fun onSearchScopeOk(searchScope: SearchScope)

    }

    companion object {
        private const val ARG_SCOPE = "scope"

        fun newInstance(scope: String): SearchScopeDialog {
            return SearchScopeDialog().apply {
                arguments = Bundle().apply {
                    putString(ARG_SCOPE, scope)
                }
            }
        }
    }

}
