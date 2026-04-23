package com.omama.gpstestlogger

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object CsvExporter {

    private val fileFmt = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)

    /**
     * Copies the persistent log file to the public Downloads folder so the
     * user can access it via a file manager or pull it over USB.
     * The source file is never modified.
     */
    fun exportFile(context: Context, sourceFile: File): Result<String> {
        if (!sourceFile.exists() || sourceFile.length() == 0L) {
            return Result.failure(IllegalStateException("Log file is empty or does not exist at ${sourceFile.path}"))
        }

        val filename = "gps_log_${fileFmt.format(Date())}.csv"

        return try {
            val outStream = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, filename)
                    put(MediaStore.Downloads.MIME_TYPE, "text/csv")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = context.contentResolver.insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
                ) ?: return Result.failure(Exception("MediaStore insert failed"))
                context.contentResolver.openOutputStream(uri)
                    ?: return Result.failure(Exception("Cannot open output stream"))
            } else {
                @Suppress("DEPRECATION")
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                dir.mkdirs()
                File(dir, filename).outputStream()
            }

            sourceFile.inputStream().use { input ->
                outStream.use { output -> input.copyTo(output) }
            }

            Result.success(filename)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
