package io.legado.app.api.agent

import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Method
import fi.iki.elonen.NanoHTTPD.Response.Status
import io.legado.app.api.ReturnData
import io.legado.app.api.controller.BookController
import io.readr.app.translate.api.AgentTranslateController
import kotlinx.coroutines.runBlocking

object AgentRouter {
    const val PREFIX = "/api/agent/"
    const val UPLOAD = "${PREFIX}book/upload"

    fun handle(
        method: Method,
        uri: String,
        session: IHTTPSession,
        postData: String?,
        files: Map<String, String>
    ): Pair<Status, ReturnData>? {
        if (!uri.startsWith(PREFIX)) return null
        val auth = AgentAuth.authorize(session.remoteIpAddress, session.headers)
        if (auth is AgentAuth.AuthResult.Denied) {
            return auth.httpStatus to ReturnData().setErrorMsg(auth.message)
        }
        val result = runBlocking {
            dispatch(method, uri.removePrefix(PREFIX), session.parameters, postData, files)
        } ?: return Status.NOT_FOUND to ReturnData().setErrorMsg("未知的 Agent API 路径或方法")
        return Status.OK to result
    }

    private suspend fun dispatch(
        method: Method,
        path: String,
        params: Map<String, List<String>>,
        postData: String?,
        files: Map<String, String>
    ): ReturnData? {
        return when (method) {
            Method.GET -> when (path) {
                "status" -> AgentContentController.getStatus()
                "translate/status" -> AgentTranslateController.status(params)
                "translate/glossary" -> AgentTranslateController.glossary(params)
                "books" -> AgentContentController.getBooks(params)
                "toc" -> AgentContentController.getToc(params)
                "bookmarks" -> AgentContentController.getBookmarks(params)
                "settings" -> ReturnData().setData(
                    AgentSettingsRegistry.listSettings(
                        params["category"]?.firstOrNull(), params["query"]?.firstOrNull()
                    )
                )
                "readerStyle" -> AgentReaderStyleController.getReaderStyle()
                "sources" -> AgentRulesController.getSources(params)
                "source" -> AgentRulesController.getSource(params)
                "replaceRules" -> AgentRulesController.getReplaceRules(params)
                "txtTocRules" -> AgentRulesController.getTxtTocRules(params)
                "ttsEngines" -> AgentRulesController.getTtsEngines()
                "diagnostics" -> AgentRulesController.getDiagnostics()
                else -> null
            }

            Method.POST -> when (path) {
                "find" -> AgentContentController.find(postData)
                "translate/start" -> AgentTranslateController.start(postData)
                "translate/cancel" -> AgentTranslateController.cancel(postData)
                "translate/glossary/save" -> AgentTranslateController.saveGlossary(postData)
                "translate/mcp/save" -> AgentTranslateController.saveMcp(postData)
                "translate/chapter" -> AgentTranslateController.chapter(postData)
                "chapters" -> AgentContentController.getChapters(postData)
                "book/manage" -> AgentContentController.manageBook(postData)
                "book/upload" -> {
                    val upload = files["file"]?.takeUnless { "fileData" in files }
                    BookController.addLocalBook(
                        params, if (upload == null) files else files + ("fileData" to upload)
                    )
                }
                "book/delete" -> AgentContentController.deleteBook(postData)
                "bookmark/save" -> AgentContentController.saveBookmark(postData)
                "bookmark/delete" -> AgentContentController.deleteBookmark(postData)
                "settings/update" -> AgentSettingsRegistry.updateSettings(postData)
                "readerStyle/update" -> AgentReaderStyleController.updateReaderStyle(postData)
                "source/save" -> AgentRulesController.saveSource(postData)
                "source/delete" -> AgentRulesController.deleteSources(postData)
                "source/debug" -> AgentRulesController.debugSource(postData)
                "replaceRule/save" -> AgentRulesController.saveReplaceRule(postData)
                "replaceRule/delete" -> AgentRulesController.deleteReplaceRule(postData)
                "replaceRule/test" -> AgentRulesController.testReplaceRule(postData)
                "txtTocRule/save" -> AgentRulesController.saveTxtTocRule(postData)
                "txtTocRule/delete" -> AgentRulesController.deleteTxtTocRule(postData)
                "txtTocRule/preview" -> AgentRulesController.previewTxtTocRule(postData)
                "ttsEngine/save" -> AgentRulesController.saveTtsEngine(postData)
                "ttsEngine/delete" -> AgentRulesController.deleteTtsEngine(postData)
                "ttsEngine/test" -> AgentRulesController.testTtsEngine(postData)
                "ttsEmotion/test" -> AgentRulesController.testTtsEmotion(postData)
                else -> null
            }

            else -> null
        }
    }
}
