package io.theficos.ereader.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build

/** Copies [text]. True when the app has to say so: Android 13 and later show the copy themselves. */
internal fun Context.copyText(label: String, text: String): Boolean {
    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
    return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
}
