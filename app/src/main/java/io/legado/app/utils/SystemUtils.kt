package io.legado.app.utils

import splitties.init.appCtx

@Suppress("unused")
object SystemUtils {

    /**
     * 屏幕像素宽度
     */
    val screenWidthPx by lazy {
        appCtx.resources.displayMetrics.widthPixels
    }
}
