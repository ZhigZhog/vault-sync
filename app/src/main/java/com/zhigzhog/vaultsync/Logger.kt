package com.zhigzhog.vaultsync

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Logger {
    private const val MAX_LINES = 500
    private val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.US)

    private fun logFile(ctx: Context) = File(ctx.filesDir, "sync.log")

    fun log(ctx: Context, msg: String) {
        android.util.Log.i("vaultsync", msg)
        val line = "${fmt.format(Date())} $msg"
        val f = logFile(ctx)
        val lines = (if (f.exists()) f.readLines() else emptyList()) + line
        f.writeText(lines.takeLast(MAX_LINES).joinToString("\n") + "\n")
    }

    fun read(ctx: Context): String =
        logFile(ctx).let { if (it.exists()) it.readText() else "" }
}
