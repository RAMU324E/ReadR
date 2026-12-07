package io.legado.app.ui.book.changecover

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.webkit.MimeTypeMap
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle.State.STARTED
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.databinding.DialogChangeCoverBinding
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.FileUtils
import io.legado.app.utils.MD5Utils
import io.legado.app.utils.SelectImageContract
import io.legado.app.utils.dpToPx
import io.legado.app.utils.externalFiles
import io.legado.app.utils.launch
import io.legado.app.utils.setLayout
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import splitties.init.appCtx
import java.io.FileOutputStream

/**
 * 更换封面：默认优先选择本地图片，按需手动触发书源搜索。
 */
class ChangeCoverDialog() : BaseDialogFragment(R.layout.dialog_change_cover),
    CoverAdapter.CallBack {

    constructor(name: String, author: String) : this() {
        arguments = Bundle().apply {
            putString("name", name)
            putString("author", author)
        }
    }

    private val binding by viewBinding(DialogChangeCoverBinding::bind)
    private val callBack: CallBack? get() = activity as? CallBack
    private val viewModel: ChangeCoverViewModel by viewModels()
    private val adapter by lazy { CoverAdapter(requireContext(), this) }

    private val selectLocalImage = registerForActivityResult(SelectImageContract()) { result ->
        result.uri?.let { uri ->
            saveLocalCover(uri)
        }
    }

    override fun onStart() {
        super.onStart()
        setLayout(0.92f, 0.78f)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        binding.toolBar.setTitle(R.string.change_cover_source)
        viewModel.initData(arguments)
        initView()
        initData()
    }

    private fun initView() {
        val ctx = requireContext()
        val radius = 14.dpToPx().toFloat()
        binding.btnPickLocalCover.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(ctx.accentColor)
        }
        binding.btnPickLocalCover.setTextColor(Color.WHITE)
        binding.btnPickLocalCover.setOnClickListener {
            selectLocalImage.launch()
        }

        binding.btnSearchSourceCover.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(ColorUtils.withAlpha(ctx.primaryTextColor, 0.08f))
            setStroke(1.dpToPx(), ColorUtils.withAlpha(ctx.primaryTextColor, 0.14f))
        }
        binding.btnSearchSourceCover.setTextColor(ctx.primaryTextColor)
        binding.btnSearchSourceCover.setOnClickListener {
            viewModel.startOrStopSearch()
        }

        binding.recyclerView.layoutManager = GridLayoutManager(ctx, 3)
        binding.recyclerView.adapter = adapter
    }

    private fun initData() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.lifecycle.currentStateFlow.first { it.isAtLeast(STARTED) }
            viewModel.dataFlow.conflate().collect {
                adapter.setItems(it)
                delay(400)
            }
        }
    }

    override fun observeLiveBus() {
        super.observeLiveBus()
        viewModel.searchStateData.observe(viewLifecycleOwner) { searching ->
            binding.refreshProgressBar.isAutoLoading = searching
            binding.btnSearchSourceCover.text = if (searching) "停止搜索" else "从书源搜索"
            binding.tvCoverHint.text = if (searching) "正在从书源搜索封面…" else "默认与候选封面"
        }
    }

    private fun saveLocalCover(uri: Uri) {
        val ctx = context?.applicationContext ?: appCtx
        viewLifecycleOwner.lifecycleScope.launch {
            val savedPath = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalStateException("无法读取所选图片")
                    if (bytes.isEmpty()) throw IllegalStateException("所选图片为空")
                    val mime = ctx.contentResolver.getType(uri)
                    val extFromMime = mime?.let {
                        MimeTypeMap.getSingleton().getExtensionFromMimeType(it)
                    }
                    val ext = extFromMime?.takeIf { it.isNotBlank() }
                        ?: uri.lastPathSegment?.substringAfterLast('.', "")
                            ?.takeIf { it.length in 2..5 && it.all(Char::isLetterOrDigit) }
                        ?: "jpg"
                    val fileName = MD5Utils.md5Encode(bytes.inputStream()) + "." + ext.lowercase()
                    val coverFile = FileUtils.createFileIfNotExist(ctx.externalFiles, "covers", fileName)
                    FileOutputStream(coverFile).use { out ->
                        out.write(bytes)
                    }
                    coverFile.absolutePath
                }
            }
            savedPath.onSuccess { path ->
                changeTo(path)
            }.onFailure { err ->
                appCtx.toastOnUi("保存封面失败：${err.localizedMessage ?: err.javaClass.simpleName}")
            }
        }
    }

    override fun changeTo(coverUrl: String) {
        callBack?.coverChangeTo(coverUrl)
        dismissAllowingStateLoss()
    }

    interface CallBack {
        fun coverChangeTo(coverUrl: String)
    }
}
