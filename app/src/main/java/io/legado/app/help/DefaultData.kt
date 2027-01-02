package io.legado.app.help

import io.legado.app.constant.AppConst
import io.legado.app.data.appDb
import io.legado.app.data.entities.DictRule
import io.legado.app.data.entities.HttpTTS
import io.legado.app.data.entities.KeyboardAssist
import io.legado.app.data.entities.RssSource
import io.legado.app.data.entities.TxtTocRule
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.help.config.ThemeConfig
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.model.BookCover
import io.legado.app.utils.GSON
import io.legado.app.utils.fromJsonArray
import io.legado.app.utils.fromJsonObject
import io.legado.app.utils.printOnDebug
import splitties.init.appCtx
import java.io.File

object DefaultData {

    fun upVersion() {
        if (LocalConfig.versionCode < AppConst.appInfo.versionCode) {
            Coroutine.async {
                if (LocalConfig.httpTtsVersion.needsUpdate) {
                    importDefaultHttpTTS()
                    LocalConfig.httpTtsVersion.markUpdated()
                }
                if (LocalConfig.txtTocRuleVersion.needsUpdate) {
                    importDefaultTocRules()
                    LocalConfig.txtTocRuleVersion.markUpdated()
                }
                if (LocalConfig.localBookTocVersion.needsUpdate) {
                    val (ok, fail) = io.legado.app.model.localBook.LocalBook.refreshAllLocalBookToc()
                    io.legado.app.constant.AppLog.put(
                        "升级后自动刷新本地书籍目录完成：成功 $ok 本，跳过/失败 $fail 本"
                    )
                    if (fail == 0) LocalConfig.localBookTocVersion.markUpdated()
                }
                if (rssSources.isNotEmpty() && LocalConfig.rssSourceVersion.needsUpdate) {
                    importDefaultRssSources()
                    LocalConfig.rssSourceVersion.markUpdated()
                }
                if (LocalConfig.dictRuleVersion.needsUpdate) {
                    importDefaultDictRules()
                    LocalConfig.dictRuleVersion.markUpdated()
                }
                if (!LocalConfig.localBookTocVersion.needsUpdate) {
                    LocalConfig.versionCode = AppConst.appInfo.versionCode
                }
            }.onError {
                it.printOnDebug()
            }
        }
    }

    val httpTTS: List<HttpTTS> by lazy {
        val json =
            String(
                appCtx.assets.open("defaultData${File.separator}httpTTS.json")
                    .readBytes()
            )
        HttpTTS.fromJsonArray(json).getOrThrow()
    }

    val readConfigs: List<ReadBookConfig.Config> by lazy {
        val json = String(
            appCtx.assets.open("defaultData${File.separator}${ReadBookConfig.configFileName}")
                .readBytes()
        )
        GSON.fromJsonArray<ReadBookConfig.Config>(json).getOrNull()
            ?: emptyList()
    }

    val txtTocRules: List<TxtTocRule> by lazy {
        val json = String(
            appCtx.assets.open("defaultData${File.separator}txtTocRule.json")
                .readBytes()
        )
        GSON.fromJsonArray<TxtTocRule>(json).getOrThrow()
    }

    val themeConfigs: List<ThemeConfig.Config> by lazy {
        val json = String(
            appCtx.assets.open("defaultData${File.separator}${ThemeConfig.configFileName}")
                .readBytes()
        )
        GSON.fromJsonArray<ThemeConfig.Config>(json).getOrNull() ?: emptyList()
    }

    private val rssSources: List<RssSource> by lazy {
        val json = String(
            appCtx.assets.open("defaultData${File.separator}rssSources.json")
                .readBytes()
        )
        GSON.fromJsonArray<RssSource>(json).getOrThrow()
    }

    val coverRule: BookCover.CoverRule by lazy {
        val json = String(
            appCtx.assets.open("defaultData${File.separator}coverRule.json")
                .readBytes()
        )
        GSON.fromJsonObject<BookCover.CoverRule>(json).getOrThrow()
    }

    private val dictRules: List<DictRule> by lazy {
        val json = String(
            appCtx.assets.open("defaultData${File.separator}dictRules.json")
                .readBytes()
        )
        GSON.fromJsonArray<DictRule>(json).getOrThrow()
    }

    val keyboardAssists: List<KeyboardAssist> by lazy {
        val json = String(
            appCtx.assets.open("defaultData${File.separator}keyboardAssists.json")
                .readBytes()
        )
        GSON.fromJsonArray<KeyboardAssist>(json).getOrThrow()
    }

    fun importDefaultHttpTTS() {
        appDb.runInTransaction {
            appDb.httpTTSDao.deleteDefault()
            appDb.httpTTSDao.insert(*httpTTS.toTypedArray())
        }
    }

    fun importDefaultTocRules() {
        appDb.runInTransaction {
            appDb.txtTocRuleDao.deleteDefault()
            appDb.txtTocRuleDao.insert(*txtTocRules.toTypedArray())
        }
    }

    fun importDefaultRssSources() {
        if (rssSources.isEmpty()) return
        appDb.runInTransaction {
            appDb.rssSourceDao.deleteDefault()
            appDb.rssSourceDao.insert(*rssSources.toTypedArray())
        }
    }

    fun importDefaultDictRules() {
        appDb.dictRuleDao.insert(*dictRules.toTypedArray())
    }

}