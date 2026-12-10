package com.indidevs.virtumic.core.diag

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Writes every diagnostic line to a plain text file inside the app's storage.
 *
 * Location: `<externalFilesDir>/virtumic-logs/route-<time>.log`, falling back to filesDir,
 * then cacheDir. Each line is appended and flushed immediately, so the file can be pulled
 * while the probe is still running.
 */
object DiagLog {
    private const val TAG = "VMicDiag"
    private val lock = Any()
    private val clock = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val fileStamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
    @Volatile private var file: File? = null

    /** Creates the log file on the first call. Later calls return the same file. */
    fun open(context: Context): File? {
        synchronized(lock) {
            file?.let { return it }
            val dir = cascade<File>(
                "log dir",
                "externalFilesDir" to { dirUnder(context.getExternalFilesDir(null)) },
                "filesDir" to { dirUnder(context.filesDir) },
                "cacheDir" to { dirUnder(context.cacheDir) }
            ) ?: return null
            file = File(dir, "route-${fileStamp.format(Date())}.log")
        }
        log("=== VirtuMic route log ===")
        log("file=${file?.absolutePath}")
        log("device=${Build.MANUFACTURER} ${Build.MODEL} sdk=${Build.VERSION.SDK_INT} release=${Build.VERSION.RELEASE}")
        log("fingerprint=${Build.FINGERPRINT}")
        return file
    }

    fun log(message: String, error: Throwable? = null) {
        synchronized(lock) {
            val text = buildString {
                append(clock.format(Date())).append(' ').append(message)
                error?.let { append('\n').append(it.stackTraceToString()) }
            }
            Log.i(TAG, text)
            file?.let { f ->
                try {
                    f.appendText(text + "\n")
                } catch (e: Exception) {
                    Log.e(TAG, "file write failed", e)
                }
            }
        }
    }

    private fun dirUnder(base: File?): File? {
        val dir = File(base ?: return null, "virtumic-logs")
        dir.mkdirs()
        return dir.takeIf { it.isDirectory && it.canWrite() }
    }
}
