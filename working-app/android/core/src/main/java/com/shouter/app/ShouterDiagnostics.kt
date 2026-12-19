package com.shouter.app

import android.content.Context
import java.text.DateFormat
import java.util.Date

object ShouterDiagnostics {
    private const val PREFS = "shouter_status"
    private const val HISTORY = "diagnostic_history"
    private const val MAX_ENTRIES = 100

    fun record(context: Context, stage: String, detail: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val old = prefs.getString(HISTORY, "").orEmpty()
        val entry = DateFormat.getTimeInstance().format(Date()) + " | " + stage + " | " + detail
        val lines = (old.lines().filter { it.isNotBlank() } + entry).takeLast(MAX_ENTRIES)
        prefs.edit().putString(HISTORY, lines.joinToString("\n")).apply()
    }

    fun read(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(HISTORY, "").orEmpty()

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(HISTORY).apply()
    }
}