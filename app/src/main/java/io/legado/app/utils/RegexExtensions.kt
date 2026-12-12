package io.legado.app.utils

import com.script.ScriptBindings
import com.script.rhino.RhinoScriptEngine
import io.legado.app.exception.RegexTimeoutException
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.regex.Matcher

private val regexThreadCounter = AtomicInteger(0)

private val regexExecutor: ExecutorService by lazy {
    Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "regex-timeout-${regexThreadCounter.incrementAndGet()}").apply {
            isDaemon = true
        }
    }
}

/**
 * 带有超时检测的正则替换
 */
fun CharSequence.replace(regex: Regex, replacement: String, timeout: Long): String {
    val charSequence = this@replace
    val effectiveTimeoutMs = if (timeout > 0L) timeout else 3000L
    val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(effectiveTimeoutMs)
    val future = regexExecutor.submit(Callable {
        val pattern = regex.toPattern()
        val matcher = pattern.matcher(charSequence)
        if (!matcher.find()) {
            return@Callable charSequence.toString()
        }
        val isJs = replacement.startsWith("@js:")
        val replacement1 = if (isJs) replacement.substring(4) else replacement
        val stringBuffer = StringBuffer(charSequence.length)
        do {
            if (Thread.currentThread().isInterrupted || System.nanoTime() - deadlineNanos > 0L) {
                throw RegexTimeoutException("替换超时\n替换规则:$regex")
            }
            if (isJs) {
                val jsResult = RhinoScriptEngine.run {
                    val bindings = ScriptBindings()
                    bindings["result"] = matcher.group()
                    eval(replacement1, bindings)
                }.toString()
                val quotedResult = Matcher.quoteReplacement(jsResult)
                matcher.appendReplacement(stringBuffer, quotedResult)
            } else {
                matcher.appendReplacement(stringBuffer, replacement1)
            }
        } while (matcher.find())
        matcher.appendTail(stringBuffer)
        stringBuffer.toString()
    })
    return try {
        future.get(effectiveTimeoutMs, TimeUnit.MILLISECONDS)
    } catch (_: TimeoutException) {
        future.cancel(true)
        throw RegexTimeoutException("替换超时\n替换规则:$regex")
    } catch (e: InterruptedException) {
        future.cancel(true)
        Thread.currentThread().interrupt()
        throw e
    } catch (e: ExecutionException) {
        when (val cause = e.cause) {
            is RegexTimeoutException -> throw cause
            is Exception -> throw cause
            is Error -> throw cause
            else -> throw e
        }
    }
}

