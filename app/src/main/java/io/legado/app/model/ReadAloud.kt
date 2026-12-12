package io.legado.app.model

import android.content.Context
import android.content.Intent
import android.os.Bundle
import io.legado.app.constant.AppLog
import io.legado.app.constant.EventBus
import io.legado.app.constant.IntentAction
import io.legado.app.data.appDb
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.config.AppConfig
import io.legado.app.service.BaseReadAloudService
import io.legado.app.service.HttpReadAloudService
import io.legado.app.service.TTSReadAloudService
import io.legado.app.utils.LogUtils
import io.legado.app.utils.StringUtils
import io.legado.app.utils.postEvent
import io.legado.app.utils.startForegroundServiceCompat
import io.legado.app.utils.toastOnUi
import splitties.init.appCtx

object ReadAloud {
    private var aloudClass: Class<*> = getReadAloudClass()
    val ttsEngine get() = ReadBook.book?.getTtsEngine() ?: AppConfig.ttsEngine
    var httpTTS: HttpTTS? = null

    private fun getReadAloudClass(): Class<*> {
        val ttsEngine = ttsEngine
        if (ttsEngine.isNullOrBlank()) {
            return TTSReadAloudService::class.java
        }
        if (StringUtils.isNumeric(ttsEngine)) {
            httpTTS = appDb.httpTTSDao.get(ttsEngine.toLong())
            if (httpTTS != null) {
                return HttpReadAloudService::class.java
            }
        }
        return TTSReadAloudService::class.java
    }

    fun upReadAloudClass() {
        stop(appCtx)
        aloudClass = getReadAloudClass()
    }

    fun play(
        context: Context,
        play: Boolean = true,
        pageIndex: Int = ReadBook.durPageIndex,
        startPos: Int = 0
    ) {
        val intent = Intent(context, aloudClass)
        intent.action = IntentAction.play
        intent.putExtra("play", play)
        intent.putExtra("pageIndex", pageIndex)
        intent.putExtra("startPos", startPos)
        LogUtils.d("ReadAloud", intent.toString())
        try {
            context.startForegroundServiceCompat(intent)
        } catch (e: Exception) {
            val msg = "启动朗读服务出错\n${e.localizedMessage}"
            AppLog.put(msg, e)
            context.toastOnUi(msg)
        }
    }

    fun playByEventBus(
        play: Boolean = true,
        pageIndex: Int = ReadBook.durPageIndex,
        startPos: Int = 0
    ) {
        val bundle = Bundle().apply {
            putBoolean("play", play)
            putInt("pageIndex", pageIndex)
            putInt("startPos", startPos)
        }
        postEvent(EventBus.READ_ALOUD_PLAY, bundle)
    }

    private fun dispatchServiceAction(
        context: Context,
        action: String,
        config: (Intent.() -> Unit)? = null
    ) {
        val intent = Intent(context, aloudClass).apply {
            this.action = action
            config?.invoke(this)
        }
        runCatching {
            context.startForegroundServiceCompat(intent)
        }.recoverCatching {
            context.startService(intent)
        }.onFailure { e ->
            AppLog.put("发送朗读控制指令($action)失败\n${e.localizedMessage}", e)
        }
    }

    fun pause(context: Context) {
        if (BaseReadAloudService.isRun) {
            dispatchServiceAction(context, IntentAction.pause)
        }
    }

    fun resume(context: Context) {
        if (BaseReadAloudService.isRun) {
            dispatchServiceAction(context, IntentAction.resume)
        }
    }

    fun stop(context: Context) {
        if (BaseReadAloudService.isRun) {
            val stopped = runCatching {
                context.stopService(Intent(context, aloudClass))
            }.getOrElse { e ->
                AppLog.put("停止朗读服务出错\n${e.localizedMessage}", e)
                false
            }
            if (!stopped && BaseReadAloudService.isRun) {
                val otherAloudClass = if (aloudClass == HttpReadAloudService::class.java) {
                    TTSReadAloudService::class.java
                } else {
                    HttpReadAloudService::class.java
                }
                runCatching {
                    context.stopService(Intent(context, otherAloudClass))
                }.onFailure { e ->
                    AppLog.put("停止朗读服务出错\n${e.localizedMessage}", e)
                }
            }
        }
    }

    fun prevParagraph(context: Context) {
        if (BaseReadAloudService.isRun) {
            dispatchServiceAction(context, IntentAction.prevParagraph)
        }
    }

    fun nextParagraph(context: Context) {
        if (BaseReadAloudService.isRun) {
            dispatchServiceAction(context, IntentAction.nextParagraph)
        }
    }

    fun upTtsSpeechRate(context: Context) {
        if (BaseReadAloudService.isRun) {
            dispatchServiceAction(context, IntentAction.upTtsSpeechRate)
        }
    }

    fun setTimer(context: Context, minute: Int) {
        if (BaseReadAloudService.isRun) {
            dispatchServiceAction(context, IntentAction.setTimer) {
                putExtra("minute", minute)
            }
        }
    }

    fun setStopAfterChapter(context: Context, enabled: Boolean) {
        BaseReadAloudService.stopAfterChapter = enabled
        if (BaseReadAloudService.isRun) {
            dispatchServiceAction(context, BaseReadAloudService.ACTION_STOP_AFTER_CHAPTER) {
                putExtra("stopAfterChapter", enabled)
            }
        }
    }

}