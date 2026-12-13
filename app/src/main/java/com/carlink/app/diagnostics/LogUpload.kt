package com.carlink.app.diagnostics

import android.content.Context
import android.util.Base64
import android.util.Base64OutputStream
import com.carlink.app.BuildConfig
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.GZIPOutputStream

/**
 * Personal build: Diagnostics' "Send log" puts the full connection log (the same file Share log
 * makes) into a private GitHub repository as one gzip file, so it need not be carried off the
 * stereo by hand. The repository, folder and a token that may only write there come from
 * `~/.carlink-private/logupload.properties` at build time (never in git); a build without them
 * has no Send log button.
 */
object LogUpload {
    sealed interface Result {
        data class Sent(val name: String, val bytes: Long) : Result
        /** GitHub answered, but not with "created". */
        data class Refused(val code: Int) : Result
        data object NoInternet : Result
        data object ConnectionFailed : Result
        data object NothingToSend : Result
    }

    val ready: Boolean get() = BuildConfig.LOG_UPLOAD_TOKEN.isNotEmpty() && BuildConfig.LOG_UPLOAD_REPO.isNotEmpty()

    /** The name the log gets in the repository: when it was sent and the build it came from. */
    fun fileName(date: Date, version: String, commit: String): String {
        val build = listOf(version, commit).map { it.replace(Regex("[^A-Za-z0-9._-]"), "") }.filter { it.isNotEmpty() }
        return (listOf(SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.US).format(date)) + build).joinToString("_") + ".txt.gz"
    }

    /** Length of [bytes] bytes written as base64 without line breaks. */
    fun base64Length(bytes: Long): Long = 4 * ((bytes + 2) / 3)

    /** [source] as a gzip file at [target]; returns how many bytes went in. */
    fun pack(source: File, target: File): Long {
        if (!source.isFile) return 0
        GZIPOutputStream(target.outputStream()).use { out -> return source.inputStream().use { it.copyTo(out) } }
    }

    /** Builds the log, packs it and sends it. Blocking: call it off the main thread. */
    fun send(context: Context, header: String): Result {
        val gz = File(context.cacheDir, "log_upload.gz")
        try {
            val log = runCatching { ConnectionLog.export(context, header) }.getOrNull() ?: return Result.NothingToSend
            if (pack(log, gz) == 0L) return Result.NothingToSend
            val name = fileName(Date(), BuildConfig.VERSION_NAME, BuildConfig.GIT_COMMIT)
            val code = put(name, gz)
            return if (code == 201 || code == 200) Result.Sent(name, gz.length()) else Result.Refused(code)
        } catch (e: UnknownHostException) {
            return Result.NoInternet
        } catch (e: IOException) {
            return Result.ConnectionFailed
        } finally {
            gz.delete()
        }
    }

    /** GitHub "create a file": the gzip goes out as base64 inside a small JSON body, never held in memory. */
    private fun put(name: String, gz: File): Int {
        val head = """{"message":"Log $name","content":"""".toByteArray()
        val tail = "\"}".toByteArray()
        val folder = BuildConfig.LOG_UPLOAD_DIR.trim('/').ifEmpty { "logs" }
        val connection = URL("https://api.github.com/repos/${BuildConfig.LOG_UPLOAD_REPO}/contents/$folder/$name")
            .openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "PUT"
            connection.connectTimeout = 15_000
            connection.readTimeout = 60_000
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer ${BuildConfig.LOG_UPLOAD_TOKEN}")
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("User-Agent", "CarLink-log-upload")
            connection.setFixedLengthStreamingMode(head.size + base64Length(gz.length()) + tail.size)
            connection.outputStream.use { out ->
                out.write(head)
                // close() writes the padding; NO_CLOSE leaves the request open for the tail.
                Base64OutputStream(out, Base64.NO_WRAP or Base64.NO_CLOSE).use { b64 -> gz.inputStream().use { it.copyTo(b64) } }
                out.write(tail)
            }
            return connection.responseCode
        } finally {
            connection.disconnect()
        }
    }
}
