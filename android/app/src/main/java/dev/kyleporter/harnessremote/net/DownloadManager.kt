package dev.kyleporter.harnessremote.net

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.kyleporter.harnessremote.MainActivity
import dev.kyleporter.harnessremote.R
import dev.kyleporter.harnessremote.service.CHANNEL_DOWNLOADS
import dev.kyleporter.harnessremote.service.ensureChannels
import dev.kyleporter.harnessremote.ui.fileExtension
import dev.kyleporter.harnessremote.ui.installApkIntent
import dev.kyleporter.harnessremote.ui.mimeForName
import dev.kyleporter.harnessremote.ui.saveToDownloads
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

enum class DownloadPhase { Downloading, Saving, Done, Failed }

/** One file being (or done being) saved from the computer to the phone's Downloads folder; keyed by [path]. */
data class DownloadState(
    val name: String,
    val path: String,
    val received: Long,
    val total: Long,
    val phase: DownloadPhase,
    val error: String?,
    val savedUri: Uri?,
    val isApk: Boolean,
    val startedAt: Long,
) {
    val active: Boolean get() = phase == DownloadPhase.Downloading || phase == DownloadPhase.Saving

    /** 0..100, or -1 while the size is unknown (the bridge sent no Content-Length). */
    val percent: Int get() = if (total > 0) (received * 100 / total).toInt().coerceIn(0, 100) else -1
}

/** "1.2 of 3.4 MB", or "1.2 MB" while the total is unknown. */
fun downloadProgressText(received: Long, total: Long): String {
    fun mb(b: Long) = String.format(Locale.US, "%.1f", b / 1_048_576.0)
    return if (total > 0) "${mb(received)} of ${mb(total)} MB" else "${mb(received)} MB"
}

/**
 * Downloads files from the computer (GET /file) into the phone's Downloads folder, independent of any screen: the
 * job runs in this object's own scope, so leaving the chat or backgrounding the app does not stop it (the bridge
 * connection's foreground service keeps the process alive). Progress is in [states] for the UI and in a
 * notification per file; the finished notification of an APK has an Install action.
 */
object DownloadManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Absolute source path on the computer to its download state. Kept for the life of the process. */
    val states = MutableStateFlow<Map<String, DownloadState>>(emptyMap())

    private const val NOTIFY_TAG = "download"
    private const val STATE_STEP_MS = 200L
    private const val STATE_STEP_BYTES = 1L shl 20
    private const val NOTIFY_STEP_MS = 500L // Android drops notification updates posted faster than a few per second
    private const val READ_TIMEOUT_S = 60L

    /** Starts saving [path] (named [name]) to Downloads. Does nothing while that path is already downloading or saving. */
    fun start(context: Context, client: BridgeClient, name: String, path: String) {
        val app = context.applicationContext
        val isApk = fileExtension(name) == "apk"
        var claimed = false
        states.update { m ->
            claimed = m[path]?.active != true
            if (!claimed) m
            else m + (path to DownloadState(name, path, 0, -1, DownloadPhase.Downloading, null, null, isApk, System.currentTimeMillis()))
        }
        if (!claimed) return
        scope.launch { download(app, client, name, path, isApk) }
    }

    private fun set(path: String, change: (DownloadState) -> DownloadState) {
        states.update { m -> m[path]?.let { m + (path to change(it)) } ?: m }
    }

    private suspend fun download(app: Context, client: BridgeClient, name: String, path: String, isApk: Boolean) {
        val id = path.hashCode()
        val safe = name.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_").trim().ifEmpty { "download" }
        // Prefixed with the path's hash so two same-named files from different folders cannot share a cache file.
        val tmp = File(app.cacheDir, "artifacts/${Integer.toHexString(id)}-$safe")
        var lastNotify = 0L
        ensureChannels(app)
        try {
            notify(app, id, progressNotification(app, id, name, 0, -1))
            fetch(client, path, tmp) { received, total ->
                set(path) { it.copy(received = received, total = total) }
                val now = SystemClock.elapsedRealtime()
                if (now - lastNotify >= NOTIFY_STEP_MS) {
                    lastNotify = now
                    notify(app, id, progressNotification(app, id, name, received, total))
                }
            }
            set(path) { it.copy(phase = DownloadPhase.Saving) }
            notify(app, id, savingNotification(app, id, name))
            val uri = saveToDownloads(app, name, tmp, mimeForName(name))
            set(path) { it.copy(phase = DownloadPhase.Done, savedUri = uri, error = null) }
            notify(app, id, doneNotification(app, id, name, uri, isApk))
        } catch (e: CancellationException) {
            set(path) { it.copy(phase = DownloadPhase.Failed, error = "Cancelled") }
            runCatching { NotificationManagerCompat.from(app).cancel(NOTIFY_TAG, id) }
            throw e
        } catch (e: Exception) {
            val msg = e.message?.ifBlank { null } ?: "Download failed"
            set(path) { it.copy(phase = DownloadPhase.Failed, error = msg) }
            notify(app, id, failedNotification(app, id, name, msg))
        } finally {
            tmp.delete()
        }
    }

    /** Streams GET /file?path= into [dest], reporting (received, total) every ~200 ms or 1 MiB and once at the end. */
    private fun fetch(client: BridgeClient, path: String, dest: File, onProgress: (Long, Long) -> Unit) {
        val url = client.server.baseUrl.trimEnd('/') + "/file?path=" + java.net.URLEncoder.encode(path, "UTF-8")
        val req = Request.Builder().url(url).header("Authorization", "Bearer ${client.server.token}").build()
        // The shared client never times out reads (it carries the WebSocket); a stalled download should fail instead.
        val http = client.http.newBuilder().readTimeout(READ_TIMEOUT_S, TimeUnit.SECONDS).build()
        http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) {
                val msg = runCatching { JSONObject(res.body?.string().orEmpty()).str("error") }.getOrNull()?.ifBlank { null }
                throw BridgeException(msg ?: "The bridge refused the download (HTTP ${res.code})")
            }
            val body = res.body ?: throw BridgeException("The bridge sent no data")
            val total = body.contentLength().takeIf { it > 0 } ?: res.header("Content-Length")?.toLongOrNull() ?: -1L
            dest.parentFile?.mkdirs()
            var received = 0L
            var lastAt = SystemClock.elapsedRealtime()
            var lastBytes = 0L
            onProgress(0, total)
            body.byteStream().use { input ->
                dest.outputStream().use { out ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        received += n
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastAt >= STATE_STEP_MS || received - lastBytes >= STATE_STEP_BYTES) {
                            lastAt = now
                            lastBytes = received
                            onProgress(received, total)
                        }
                    }
                }
            }
            if (total > 0 && received < total) {
                throw BridgeException("The download was cut off at ${downloadProgressText(received, total)}")
            }
            onProgress(received, total)
        }
    }

    private fun openApp(app: Context, id: Int): PendingIntent = PendingIntent.getActivity(
        app, id, Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun base(app: Context, id: Int, title: String) = NotificationCompat.Builder(app, CHANNEL_DOWNLOADS)
        .setSmallIcon(R.drawable.ic_stat_harness)
        .setContentTitle(title)
        .setContentIntent(openApp(app, id))
        .setOnlyAlertOnce(true)

    private fun progressNotification(app: Context, id: Int, name: String, received: Long, total: Long): android.app.Notification {
        val pct = if (total > 0) (received * 100 / total).toInt().coerceIn(0, 100) else -1
        return base(app, id, "Downloading $name")
            .setContentText(if (pct >= 0) "$pct%  \u00b7  ${downloadProgressText(received, total)}" else downloadProgressText(received, total))
            .setProgress(100, pct.coerceAtLeast(0), pct < 0)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .build()
    }

    private fun savingNotification(app: Context, id: Int, name: String) =
        base(app, id, "Downloading $name")
            .setContentText("Saving to Downloads\u2026")
            .setProgress(100, 0, true)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .build()

    private fun doneNotification(app: Context, id: Int, name: String, uri: Uri, isApk: Boolean): android.app.Notification {
        val b = base(app, id, "Saved to Downloads: $name").setAutoCancel(true).setCategory(NotificationCompat.CATEGORY_STATUS)
        if (isApk) {
            val install = PendingIntent.getActivity(
                app, id xor 0x1A57, installApkIntent(uri),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            b.setContentText("Tap Install to install it").setContentIntent(install).addAction(0, "Install", install)
        } else {
            val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mimeForName(name)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val open = PendingIntent.getActivity(
                app, id xor 0x0BE4, Intent.createChooser(view, "Open $name").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            b.setContentText("Tap to open it").setContentIntent(open)
        }
        return b.build()
    }

    private fun failedNotification(app: Context, id: Int, name: String, error: String) =
        base(app, id, "Download failed: $name")
            .setContentText(error)
            .setStyle(NotificationCompat.BigTextStyle().bigText(error))
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .build()

    private fun notify(app: Context, id: Int, n: android.app.Notification) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        runCatching { NotificationManagerCompat.from(app).notify(NOTIFY_TAG, id, n) }
    }
}
