package com.shadow.app

import android.content.SharedPreferences

/** KTX edit(commit = true) discards the Boolean needed by callers to detect disk failures. */
@android.annotation.SuppressLint("UseKtx")
internal inline fun SharedPreferences.commitChanges(change: SharedPreferences.Editor.() -> Unit): Boolean {
    val editor = edit()
    editor.change()
    return editor.commit()
}
