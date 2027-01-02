@file:Suppress("NOTHING_TO_INLINE", "unused")

package io.legado.app.lib.dialogs

import android.content.Context
import android.content.DialogInterface
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment

fun Context.alert(
    title: CharSequence? = null,
    message: CharSequence? = null,
    init: (AlertBuilder<DialogInterface>.() -> Unit)? = null
): AlertDialog {
    return AndroidAlertBuilder(this).apply {
        if (title != null) {
            this.setTitle(title)
        }
        if (message != null) {
            this.setMessage(message)
        }
        if (init != null) init()
    }.show()
}

inline fun Fragment.alert(
    title: CharSequence? = null,
    message: CharSequence? = null,
    noinline init: (AlertBuilder<DialogInterface>.() -> Unit)? = null
) = requireActivity().alert(title, message, init)

fun Context.alert(
    titleResource: Int? = null,
    messageResource: Int? = null,
    init: (AlertBuilder<DialogInterface>.() -> Unit)? = null
): AlertDialog {
    return AndroidAlertBuilder(this).apply {
        if (titleResource != null) {
            this.setTitle(titleResource)
        }
        if (messageResource != null) {
            this.setMessage(messageResource)
        }
        if (init != null) init()
    }.show()
}

inline fun Fragment.alert(
    titleResource: Int? = null,
    messageResource: Int? = null,
    noinline init: (AlertBuilder<DialogInterface>.() -> Unit)? = null
) = requireActivity().alert(titleResource, messageResource, init)

fun Context.alert(init: AlertBuilder<AlertDialog>.() -> Unit): AlertDialog =
    AndroidAlertBuilder(this).apply {
        init()
    }.show()

inline fun Fragment.alert(noinline init: AlertBuilder<DialogInterface>.() -> Unit) =
    requireContext().alert(init)
