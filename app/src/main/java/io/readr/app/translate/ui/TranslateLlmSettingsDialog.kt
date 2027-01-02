package io.readr.app.translate.ui

import android.app.Dialog
import android.content.DialogInterface
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import androidx.fragment.app.DialogFragment
import io.legado.app.utils.applyTint
import io.legado.app.utils.dpToPx
import io.legado.app.utils.toastOnUi
import io.readr.app.llm.ChatMessage
import io.readr.app.llm.OpenAiChatClient
import io.readr.app.llm.TranslateLlmConfig
import io.readr.app.mcp.McpHttpClient
import io.readr.app.mcp.McpServerConfig
import io.readr.app.translate.applyTranslateEnabledState
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.UUID
import kotlin.time.TimeSource

class TranslateLlmSettingsDialog : DialogFragment() {

    override fun onStart() {
        super.onStart()
        setupThemedDialog()
    }

    override fun onDismiss(dialog: DialogInterface) {
        if (isAdded) {
            parentFragmentManager.setFragmentResult(TranslateControlDialog.RESULT_SETTINGS_UPDATED, Bundle.EMPTY)
        }
        super.onDismiss(dialog)
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val context = requireContext()
        val current = TranslateLlmConfig.load()
        val root = context.form()

        val enabledSwitch = root.switchRow("启用 AI 翻译", current.enabled)

        val customPromptField = root.stylePresetSection(
            sectionTitle = "提示词预设",
            fieldTitle = "全局翻译风格要求（可选，内置精译提示词已默认生效）",
            initialValue = current.customPrompt,
            initialPresetName = current.activePresetName,
            fieldHint = "留空则使用内置文学精译提示词",
            first = false,
            lifecycleOwner = this
        )

        root.sectionLabel("接口与模型")
        lateinit var url: EditText
        lateinit var key: EditText
        fun updateEndpoint(useShared: Boolean) {
            url.isEnabled = !useShared
            key.isEnabled = !useShared
            url.alpha = if (useShared) 0.48f else 1f
            key.alpha = if (useShared) 0.48f else 1f
        }
        val shared = root.switchRow("复用 AI 情感打标接口地址与密钥", current.useSharedEndpoint) { checked ->
            updateEndpoint(checked)
        }
        url = root.field("API URL", current.apiUrl, hint = "https://api.example.com/v1")
        key = root.field("API Key", current.apiKey, hint = "sk-...").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        updateEndpoint(shared.isChecked)

        val main = root.field("主控模型（统筹与名词表）", current.mainModel)
        val sub = root.field("翻译模型（留空同主控模型）", current.subModel)

        val effortValues = listOf("", "none", "low", "medium", "high")
        val effortLabels = listOf("省略", "none", "low", "medium", "high")
        var selectedEffort = effortValues.firstOrNull { it == current.reasoningEffort } ?: ""
        root.segmented("思考强度", effortLabels, effortValues.indexOf(selectedEffort)) { idx ->
            selectedEffort = effortValues[idx]
        }

        root.sectionLabel("生成参数")
        lateinit var temp: EditText
        lateinit var tokens: EditText
        root.fieldRow {
            col {
                temp = field("温度 (0–2，留空省略)", current.temperature?.toString().orEmpty(), compactTop = true).apply {
                    inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                }
            }
            col {
                tokens = field("最大 Token (0 省略)", current.maxTokens.toString(), compactTop = true).apply {
                    inputType = InputType.TYPE_CLASS_NUMBER
                }
            }
        }
        lateinit var timeout: EditText
        lateinit var lang: EditText
        root.fieldRow {
            col {
                timeout = field("超时 (秒)", current.timeoutSec.toString(), compactTop = true).apply {
                    inputType = InputType.TYPE_CLASS_NUMBER
                }
            }
            col {
                lang = field("目标语言", current.targetLang, compactTop = true)
            }
        }

        root.sectionLabel("联网与自动续译")
        val web = root.switchRow("启用原生联网搜索", current.enableNativeWebSearch)
        val auto = root.switchRow("自动续译", current.autoContinueBuffer)
        lateinit var threshold: EditText
        lateinit var count: EditText
        root.fieldRow {
            col {
                threshold = field("续译阈值 (剩余章)", current.autoContinueThreshold.toString(), compactTop = true).apply {
                    inputType = InputType.TYPE_CLASS_NUMBER
                }
            }
            col {
                count = field("每次续译章数", current.autoContinueCount.toString(), compactTop = true).apply {
                    inputType = InputType.TYPE_CLASS_NUMBER
                }
            }
        }

        fun buildConfig(): TranslateLlmConfig? {
            val temperature = temp.text.toString().toDoubleOrNull()
            val maxTokens = tokens.text.toString().toIntOrNull() ?: -1
            val seconds = timeout.text.toString().toIntOrNull() ?: 0
            val remaining = threshold.text.toString().toIntOrNull() ?: -1
            val chapters = count.text.toString().toIntOrNull() ?: 0
            val promptText = customPromptField.editText.text.toString().trim()
            val error = when {
                promptText.length > 2000 -> "全局翻译风格要求最多 2000 字"
                lang.text.isBlank() -> "请输入目标语言"
                temp.text.isNotBlank() && (temperature == null || temperature !in 0.0..2.0) -> "温度范围：0–2"
                maxTokens !in 0..65536 -> "最大 Token 范围：0–65536"
                seconds !in 1..600 -> "超时范围：1–600 秒"
                remaining !in 0..100 -> "续译阈值范围：0–100"
                chapters !in 1..100 -> "续译章节数范围：1–100"
                else -> null
            }
            if (error != null) {
                toastOnUi(error)
                return null
            }
            return TranslateLlmConfig(
                enabled = enabledSwitch.isChecked,
                useSharedEndpoint = shared.isChecked,
                apiUrl = url.text.toString().trim(),
                apiKey = key.text.toString().trim(),
                mainModel = main.text.toString().trim(),
                subModel = sub.text.toString().trim(),
                reasoningEffort = selectedEffort,
                temperature = temperature,
                maxTokens = maxTokens,
                timeoutSec = seconds,
                targetLang = lang.text.toString().trim(),
                splitLongBilingual = TranslateLlmConfig.isSplitLongBilingual(),
                enableNativeWebSearch = web.isChecked,
                autoContinueBuffer = auto.isChecked,
                autoContinueThreshold = remaining,
                autoContinueCount = chapters,
                customPrompt = promptText,
                activePresetName = customPromptField.activePresetName(),
                customStylePresets = TranslateLlmConfig.load().customStylePresets
            )
        }

        root.sectionLabel("诊断与扩展")
        root.row(topMarginDp = 0) {
            button("测试连通性") {
                val config = buildConfig() ?: return@button
                runIo({
                    val endpoint = requireNotNull(config.resolveMain()) { "请配置有效的接口地址与主控模型" }
                    val start = TimeSource.Monotonic.markNow()
                    val reply = OpenAiChatClient().chat(endpoint, listOf(ChatMessage("user", "请只回复 OK")))
                    "${start.elapsedNow().inWholeMilliseconds} ms\n${reply.text}"
                }) { showResult("测试连通性", it) }
            }
            button("外部 MCP 工具") { manageServers() }
        }

        val dialog = root.dialog("AI 翻译与 MCP 设置")
            .setPositiveButton("保存", null)
            .setNegativeButton("取消", null)
            .create()
        dialog.setOnShowListener {
            dialog.prepareThemed()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val wasEnabled = TranslateLlmConfig.isEnabled()
                val values = buildConfig() ?: return@setOnClickListener
                values.save()
                if (wasEnabled != values.enabled) {
                    applyTranslateEnabledState()
                }
                toastOnUi("已保存翻译设置")
                dismiss()
            }
        }
        return dialog
    }

    private fun showResult(title: String, text: String) {
        val form = requireContext().form()
        form.statusBanner(text)
        form.dialog(title).setPositiveButton("确定", null).showThemed(this)
    }

    private fun manageServers() {
        val context = requireContext()
        val palette = context.dialogPalette()
        val root = context.form()
        val servers = McpServerConfig.load().toMutableList()
        fun refresh() {
            root.removeAllViews()
            fun edit(server: McpServerConfig?) {
                editServer(server) { updated ->
                    if (server == null) servers.add(requireNotNull(updated))
                    else if (updated == null) servers.remove(server)
                    else servers[servers.indexOf(server)] = updated
                    McpServerConfig.save(servers)
                    refresh()
                }
            }
            if (servers.isEmpty()) {
                root.label("暂未配置外部 MCP 工具", muted = true)
            } else {
                servers.forEachIndexed { index, server ->
                    root.row {
                        button(server.name, alignStart = true) { edit(servers[index]) }
                        val toggle = SwitchCompat(context).apply {
                            isChecked = server.enabled
                            applyTint(palette.accent)
                            setOnCheckedChangeListener { _, checked ->
                                servers[index] = servers[index].copy(enabled = checked)
                                McpServerConfig.save(servers)
                            }
                        }
                        addView(
                            toggle,
                            LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            ).apply { marginStart = 8.dpToPx() }
                        )
                    }
                }
            }
            root.button("添加服务") { edit(null) }
        }
        refresh()
        root.dialog("外部 MCP 工具").setNegativeButton("关闭", null).showThemed(this)
    }

    private fun editServer(server: McpServerConfig?, save: (McpServerConfig?) -> Unit) {
        val root = requireContext().form()
        val name = root.field("名称", server?.name.orEmpty(), compactTop = true)
        val url = root.field("URL", server?.url.orEmpty(), hint = "https://mcp.example.com/mcp")
        val initialHeaders = server?.headers.orEmpty().entries.joinToString("\n") { (k, v) ->
            "$k: ${if (v.isNotBlank()) "***" else ""}"
        }
        val headers = root.field(
            "Authorization / Header（每行 名称: 值，*** 保留原值）",
            initialHeaders,
            minLines = 3
        )
        var selectedTools = server?.enabledTools.orEmpty()
        lateinit var toolsStatus: android.widget.TextView
        fun updateToolsLabel() {
            toolsStatus.text = if (selectedTools.isEmpty()) {
                "已启用工具：全部"
            } else {
                "已启用工具 (${selectedTools.size})：${selectedTools.joinToString(", ")}"
            }
        }
        fun read(): McpServerConfig? {
            val title = name.text.toString().trim()
            val address = url.text.toString().trim()
            val parsed = address.toHttpUrlOrNull()
            if (title.isEmpty() || parsed == null || parsed.scheme !in listOf("http", "https")) {
                toastOnUi("请输入名称和有效的 HTTP(S) 地址")
                return null
            }
            val sameOrigin = server != null && server.url.toHttpUrlOrNull()?.let {
                it.scheme == parsed.scheme && it.host == parsed.host && it.port == parsed.port
            } == true
            val values = headers.text.lines().filter { it.isNotBlank() }.associate {
                val key = it.substringBefore(':', "").trim()
                if (key.isBlank()) {
                    headers.error = "格式：Authorization: Bearer …"
                    return null
                }
                val rawVal = it.substringAfter(':').trim()
                val preserved = server?.headers?.entries?.firstOrNull { e -> e.key.equals(key, true) }?.value
                val finalVal = if (rawVal == "***") {
                    if (sameOrigin && preserved != null) preserved else {
                        toastOnUi("更改服务器地址后请重新输入密钥")
                        return null
                    }
                } else rawVal
                key to finalVal
            }
            return server?.copy(name = title, url = address, headers = values, enabledTools = selectedTools)
                ?: McpServerConfig(UUID.randomUUID().toString(), title, address, values, enabledTools = selectedTools)
        }
        toolsStatus = root.label("", muted = true)
        updateToolsLabel()
        root.button("测试连接并勾选启用工具") {
            val config = read() ?: return@button
            runIo({
                McpHttpClient(config.copy(enabled = true, enabledTools = emptySet())).use { client ->
                    client.listTools().map { it.remoteName to it.description }
                }
            }) { discovered ->
                if (discovered.isEmpty()) {
                    showResult("连接成功", "服务器未返回可用工具")
                    return@runIo
                }
                val toolNames = discovered.map { it.first }
                val checked = BooleanArray(toolNames.size) { i ->
                    val t = toolNames[i]
                    if (selectedTools.isEmpty()) t !in setOf("agent_run", "agent_run_status")
                    else t in selectedTools
                }
                AlertDialog.Builder(requireContext())
                    .setTitle("连接成功 · 勾选启用的工具")
                    .setMultiChoiceItems(toolNames.toTypedArray(), checked) { _, which, isChecked ->
                        checked[which] = isChecked
                    }
                    .setPositiveButton("确定") { _, _ ->
                        val picked = toolNames.filterIndexed { i, _ -> checked[i] }.toSet()
                        if (picked.isEmpty()) {
                            toastOnUi("请至少保留一个工具，或直接关闭该服务")
                            return@setPositiveButton
                        }
                        selectedTools = if (picked.size == toolNames.size) emptySet() else picked
                        updateToolsLabel()
                    }
                    .setNegativeButton("取消", null)
                    .showThemed(this)
            }
        }
        val builder = root.dialog(if (server == null) "添加服务" else "编辑服务")
            .setPositiveButton("保存", null)
            .setNegativeButton("取消", null)
        if (server != null) {
            builder.setNeutralButton("删除") { _, _ -> save(null) }
        }
        val dialog = builder.create().bindLifecycle(this)
        dialog.setOnShowListener {
            dialog.prepareThemed()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                save(read() ?: return@setOnClickListener)
                dialog.dismiss()
            }
        }
        dialog.show()
    }
}
