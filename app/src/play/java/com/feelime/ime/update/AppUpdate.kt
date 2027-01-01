package com.feelime.ime.update

import android.content.Context

/** Play updates only go through the store. */
@Suppress("UNUSED_PARAMETER")
internal class AppUpdate(context: Context, report: (Int) -> Unit) {
    fun start(url: String) = Unit
    fun close() = Unit
}
