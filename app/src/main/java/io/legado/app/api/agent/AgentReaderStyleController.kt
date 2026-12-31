package io.legado.app.api.agent

import androidx.core.graphics.toColorInt
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import io.legado.app.api.ReturnData
import io.legado.app.constant.EventBus
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.model.ReadBook
import io.legado.app.utils.postEvent

object AgentReaderStyleController {
    private val color = Regex("#[0-9a-fA-F]{6}")

    fun getReaderStyle(): ReturnData = onAgentMain { ReturnData().setData(snapshot()) }

    private fun snapshot(): Map<String, Any> = with(ReadBookConfig) {
        // Colors and name belong to the preset even when its layout is shared.
        val preset = durConfig
        mapOf(
            "styleSelect" to styleSelect,
            "shareLayout" to shareLayout,
            "configCount" to configList.size,
            "name" to preset.name,
            "textSize" to textSize,
            "letterSpacing" to letterSpacing,
            "lineSpacingExtra" to lineSpacingExtra,
            "paragraphSpacing" to paragraphSpacing,
            "pageAnim" to pageAnim,
            "paddingTop" to paddingTop,
            "paddingBottom" to paddingBottom,
            "paddingLeft" to paddingLeft,
            "paddingRight" to paddingRight,
            "titleMode" to titleMode,
            "titleSize" to titleSize,
            "textColor" to "#%06X".format(textColor and 0xFFFFFF),
            "bgStr" to preset.curBgStr(),
            "presets" to configList.mapIndexed { index, item ->
                mapOf("index" to index, "name" to item.name)
            }
        )
    }

    fun updateReaderStyle(postData: String?): ReturnData {
        val body = parseAgentObject(postData) ?: return ReturnData().setErrorMsg("需要 JSON 对象")
        val updates = body.get("updates") ?: body
        if (!updates.isJsonObject || updates.asJsonObject.size() == 0) {
            return ReturnData().setErrorMsg("缺少阅读样式参数")
        }
        return onAgentMain {
            val fields = updates.asJsonObject
            val invalid = fields.entrySet().firstOrNull { (key, value) ->
                !valid(key, value, ReadBookConfig.configList.size)
            }
            if (invalid != null) {
                return@onAgentMain ReturnData().setErrorMsg("无效的阅读样式参数：${invalid.key}")
            }
            val before = snapshot()
            applyStyle(fields)
            ReturnData().setData(mapOf("before" to before, "after" to snapshot(), "status" to "applied"))
        }
    }

    internal fun valid(key: String, value: JsonElement, count: Int): Boolean {
        if (!value.isJsonPrimitive) return false
        val primitive = value.asJsonPrimitive
        val range = when (key) {
            "styleSelect" -> 0 until count
            "shareLayout" -> return primitive.isBoolean
            "name" -> return primitive.isString && primitive.asString.length in 1..64 &&
                primitive.asString.isNotBlank() && primitive.asString.none { it.isISOControl() }
            "textSize" -> 10..50
            "letterSpacing" -> return primitive.isNumber &&
                primitive.asString.toDoubleOrNull()?.let { it in -0.5..0.5 } == true
            "lineSpacingExtra", "paragraphSpacing" -> 0..30
            "pageAnim" -> 0..4
            "paddingTop", "paddingBottom", "paddingLeft", "paddingRight" -> 0..100
            "titleMode" -> 0..2
            "titleSize" -> 0..10
            "textColor", "bgStr" -> return primitive.isString && color.matches(primitive.asString)
            else -> return false
        }
        return value.agentInt()?.let { it in range } == true
    }

    private fun applyStyle(fields: JsonObject): Unit = with(ReadBookConfig) {
        // Resolve the target before changing any fields, independent of JSON key order.
        fields["styleSelect"]?.let { styleSelect = it.asInt }
        fields["shareLayout"]?.let { shareLayout = it.asBoolean }
        fields["name"]?.let { durConfig.name = it.asString }
        fields["textSize"]?.let { textSize = it.asInt }
        fields["letterSpacing"]?.let { letterSpacing = it.asFloat }
        fields["lineSpacingExtra"]?.let { lineSpacingExtra = it.asInt }
        fields["paragraphSpacing"]?.let { paragraphSpacing = it.asInt }
        fields["paddingTop"]?.let { paddingTop = it.asInt }
        fields["paddingBottom"]?.let { paddingBottom = it.asInt }
        fields["paddingLeft"]?.let { paddingLeft = it.asInt }
        fields["paddingRight"]?.let { paddingRight = it.asInt }
        fields["titleMode"]?.let { titleMode = it.asInt }
        fields["titleSize"]?.let { titleSize = it.asInt }
        fields["textColor"]?.let { durConfig.setCurTextColor(it.asString.toColorInt()) }
        fields["bgStr"]?.let { durConfig.setCurBg(0, it.asString) }
        fields["pageAnim"]?.let {
            ReadBook.book?.setPageAnim(-1)
            pageAnim = it.asInt
        }
        save()
        if (fields.has("pageAnim") || fields.has("styleSelect") || fields.has("shareLayout")) {
            ReadBook.callBack?.upPageAnim()
        }
        // upStyle (2) also updates ChapterProvider style and layout.
        postEvent(EventBus.UP_CONFIG, arrayListOf(1, 2, 5, 9))
        if (AppConfig.readBarStyleFollowPage) postEvent(EventBus.UPDATE_READ_ACTION_BAR, true)
    }
}
