package com.crushword

import android.app.Application
import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * 崩溃兜底：把未捕获异常写到应用私有目录 last_crash.txt，便于真机无 adb 时排查。
 * 不替换系统默认 handler（仍会正常弹出"应用已停止"），只是额外留一份堆栈。
 */
object CrashLog {
    private const val FILE_NAME = "last_crash.txt"

    fun install(app: Application) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                File(app.filesDir, FILE_NAME).writeText(
                    "thread=${thread.name} time=${System.currentTimeMillis()}\n$sw"
                )
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    fun read(context: Context): String? =
        File(context.filesDir, FILE_NAME).takeIf { it.exists() }?.readText()

    fun clear(context: Context) {
        File(context.filesDir, FILE_NAME).delete()
    }
}
