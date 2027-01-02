package io.readr.app.translate.model

object TranslationModes {
    const val MODE_OFF = 0
    const val MODE_REPLACE = 1
    const val MODE_BILINGUAL = 2

    const val TTS_TRANSLATED_ONLY = 0
    const val TTS_ORIGINAL_ONLY = 1
    const val TTS_BILINGUAL = 2

    const val ROLE_NORMAL: Byte = 0
    const val ROLE_PRIMARY: Byte = 1
    const val ROLE_SECONDARY: Byte = 2

    const val SPEAK_NONE: Byte = 0
    const val SPEAK_TRANSLATED: Byte = 1
    const val SPEAK_ORIGINAL: Byte = 2
}
