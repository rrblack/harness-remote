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
import dev.kyleporter.harnessremote.service.DownloadActionReceiver
import dev.kyleporter.harnessremote.service.ensureChannels
import dev.kyleporter.harnessremote.ui.EXTRA_OPEN_FILE_NAME
import dev.kyleporter.harnessremote.ui.EXTRA_OPEN_FILE_PATH
import dev.kyleporter.harnessremote.ui.EXTRA_OPEN_FILE_URI
import dev.kyleporter.harnessremote.ui.fileExtension
import dev.kyleporter.harnessremote.ui.mimeForName
import dev.kyleporter.harnessremote.ui.saveToDownloads
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** [Cancelled] is only seen briefly (a cancel while saving); the panel treats it like no download at all. */
enum class DownloadPhase { Downloading, Saving, Paused, Done, Failed, Cancelled }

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
    /** Which start/resume this state belongs to; a stopped transfer that is still winding down leaves newer runs alone. */
    val run: Int = 0,
    /** The file's Last-Modified from the bridge, sent back as If-Range on resume so a file changed meanwhile restarts. */
    val lastModified: String? = null,
    /** The computer file's mtime/size when this download was started, so a replaced file (same path) re-downloads instead of reopening the old copy. */
    val sourceMtime: Long = 0,
    val sourceSize: Long = -1,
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
 * notification per file with Pause and Cancel; a paused download keeps its partial file in the cache and resumes
 * with an HTTP Range request. The finished notification opens the file (an APK: Install).
 */
object DownloadManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Absolute source path on the computer to its download state. Kept for the life of the process. */
    val states = MutableStateFlow<Map<String, DownloadState>>(emptyMap())

    const val ACTION_PAUSE = "dev.kyleporter.harnessremote.download.PAUSE"
    const val ACTION_RESUME = "dev.kyleporter.harnessremote.download.RESUME"
    const val ACTION_CANCEL = "dev.kyleporter.harnessremote.download.CANCEL"
    const val EXTRA_PATH = "path"
    const val EXTRA_NAME = "name"

    private const val NOTIFY_TAG = "download"
    private const val STATE_STEP_MS = 200L
    private const val STATE_STEP_BYTES = 1L shl 20
    private const val NOTIFY_STEP_MS = 500L // Android drops notification updates posted faster than a few per second
    private const val READ_TIMEOUT_S = 60L

    private fun prefs(app: Context) = app.getSharedPreferences("saved-downloads", Context.MODE_PRIVATE)

    /** Bring the "Saved" badges back across app restarts: Done states are persisted in prefs and
     *  re-injected into [states] when a panel opens. The uri (when we kept one) still opens the file. */
    fun restoreSaved(app: Context) {
        val saved = prefs(app).all
        if (saved.isEmpty()) return
        states.update { m ->
            var next = m
            for ((path, v) in saved) {
                if (path.endsWith("#meta")) continue // sidecar for the path above, not a file of its own
                if (next.containsKey(path)) continue
                val name = path.substringAfterLast('/').substringAfterLast('\\')
                val uri = (v as? String).orEmpty().takeIf { it.startsWith("content://") }?.let { Uri.parse(it) }
                val meta = prefs(app).getString("$path#meta", null)?.split(':')
                next = next + (path to DownloadState(
                    name = name, path = path, received = 0, total = 0,
                    phase = DownloadPhase.Done, error = null, savedUri = uri,
                    isApk = name.endsWith(".apk", true), startedAt = 0,
                    sourceMtime = meta?.getOrNull(0)?.toLongOrNull() ?: 0,
                    sourceSize = meta?.getOrNull(1)?.toLongOrNull() ?: -1,
                ))
            }
            next
        }
    }

    private val runs = AtomicInteger()
    private val calls = ConcurrentHashMap<String, Call>() // the in-flight request per path, for pause and cancel
    private val jobs = ConcurrentHashMap<String, Job>()
    private val clients = ConcurrentHashMap<String, BridgeClient>() // to resume with

    private fun notifyId(path: String) = path.hashCode()

    /** The partial/whole download in the app cache, prefixed with the path's hash so same-named files cannot clash. */
    private fun cacheFile(app: Context, name: String, path: String): File {
        val safe = name.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_").trim().ifEmpty { "download" }
        return File(app.cacheDir, "artifacts/${Integer.toHexString(notifyId(path))}-$safe")
    }

    /** Starts saving [path] (named [name]) to Downloads from byte 0. Does nothing while that path is downloading or saving. */
    fun start(context: Context, client: BridgeClient, name: String, path: String, sourceMtime: Long = 0, sourceSize: Long = -1) {
        val app = context.applicationContext
        val isApk = fileExtension(name) == "apk"
        val run = runs.incrementAndGet()
        var claimed = false
        states.update { m ->
            claimed = m[path]?.active != true
            if (!claimed) m
            else m + (path to DownloadState(name, path, 0, -1, DownloadPhase.Downloading, null, null, isApk, System.currentTimeMillis(), run, sourceMtime = sourceMtime, sourceSize = sourceSize))
        }
        if (!claimed) return
        clients[path] = client
        launchRun(app, client, name, path, isApk, run, resume = false, sourceMtime = sourceMtime, sourceSize = sourceSize)
    }

    /** Drops a Done state whose saved file no longer exists on the phone (deleted from Downloads):
     *  the row shows as not downloaded again and a tap re-fetches it. Live downloads are untouched. */
    fun forget(context: Context, path: String) {
        states.update { m -> if (m[path]?.phase == DownloadPhase.Done) m - path else m }
        prefs(context.applicationContext).edit().remove(path).remove("$path#meta").apply()
    }

    /** Stops [path]'s transfer but keeps the partial file; [resume] continues from where it stopped. */
    fun pause(context: Context, path: String) {
        val app = context.applicationContext
        var paused = false
        states.update { m ->
            val cur = m[path]
            paused = cur?.phase == DownloadPhase.Downloading
            if (paused && cur != null) m + (path to cur.copy(phase = DownloadPhase.Paused)) else m
        }
        if (!paused) {
            if (states.value[path] == null) cancelNotification(app, notifyId(path)) // a leftover notification from a dead process
            return
        }
        // The blocked read fails at once; the download job sees the Paused phase and posts the paused notification.
        calls[path]?.cancel()
    }

    /** Continues a paused download with "Range: bytes=<partial size>-" (a server that ignores it restarts it from 0). */
    fun resume(context: Context, path: String) {
        val app = context.applicationContext
        val client = clients[path]
        val run = runs.incrementAndGet()
        var resumed: DownloadState? = null
        states.update { m ->
            val cur = m[path]
            if (cur?.phase == DownloadPhase.Paused && client != null) {
                val next = cur.copy(phase = DownloadPhase.Downloading, error = null, run = run)
                resumed = next
                m + (path to next)
            } else {
                resumed = null
                m
            }
        }
        val st = resumed
        if (st == null || client == null) {
            if (states.value[path] == null) cancelNotification(app, notifyId(path))
            return
        }
        launchRun(app, client, st.name, path, st.isApk, run, resume = true, sourceMtime = st.sourceMtime, sourceSize = st.sourceSize)
    }

    /**
     * Stops [path]'s download and forgets it (the row shows the file as not downloaded again): the request is
     * aborted, the partial file deleted, the notification removed. While saving into Downloads the copy finishes
     * and the saved file is then deleted again.
     */
    fun cancel(context: Context, path: String, name: String? = null) {
        val app = context.applicationContext
        var removed: DownloadState? = null
        var markedWhileSaving = false
        states.update { m ->
            val cur = m[path]
            removed = cur
            markedWhileSaving = false
            when {
                cur == null -> m
                cur.phase == DownloadPhase.Saving -> { markedWhileSaving = true; m + (path to cur.copy(phase = DownloadPhase.Cancelled)) }
                cur.phase == DownloadPhase.Done -> m // a saved file is not undone by Cancel
                else -> m - path
            }
        }
        val cur = removed
        if (markedWhileSaving || cur?.phase == DownloadPhase.Done) return
        // Only the call: the job's blocking read fails at once and it winds down on its own; a new start joins it
        // before touching the cache file (cancelling the job would let a waiting run skip that join).
        calls[path]?.cancel()
        val fileName = cur?.name ?: name
        if (fileName != null) cacheFile(app, fileName, path).delete()
        cancelNotification(app, notifyId(path))
    }

    private fun launchRun(app: Context, client: BridgeClient, name: String, path: String, isApk: Boolean, run: Int, resume: Boolean, sourceMtime: Long = 0, sourceSize: Long = -1) {
        val previous = jobs[path]
        val job = scope.launch(start = CoroutineStart.LAZY) {
            withContext(NonCancellable) { previous?.join() } // a cancelled or paused run that is still closing its streams
            download(app, client, name, path, isApk, run, resume, sourceMtime, sourceSize)
        }
        jobs[path] = job
        job.invokeOnCompletion { jobs.remove(path, job) }
        job.start()
    }

    private fun mine(path: String, run: Int): DownloadState? = states.value[path]?.takeIf { it.run == run }

    private fun set(path: String, run: Int, change: (DownloadState) -> DownloadState) {
        states.update { m -> m[path]?.takeIf { it.run == run }?.let { m + (path to change(it)) } ?: m }
    }

    /**
     * Posts [n] for a run in [phase], then checks the run is still there in that phase: a cancel (or pause) that
     * landed between the check and the post would otherwise leave a stale notification behind.
     */
    private fun notifyRun(app: Context, id: Int, path: String, run: Int, phase: DownloadPhase, n: android.app.Notification) {
        if (mine(path, run)?.phase != phase) return
        notify(app, id, n)
        if (mine(path, run)?.phase != phase && states.value[path]?.phase != DownloadPhase.Paused) cancelNotification(app, id)
    }

    private suspend fun download(app: Context, client: BridgeClient, name: String, path: String, isApk: Boolean, run: Int, resume: Boolean, sourceMtime: Long = 0, sourceSize: Long = -1) {
        val id = notifyId(path)
        val tmp = cacheFile(app, name, path)
        var lastNotify = 0L
        ensureChannels(app)
        try {
            if (!resume) tmp.delete()
            val first = mine(path, run) ?: return
            notifyRun(app, id, path, run, DownloadPhase.Downloading, progressNotification(app, id, name, path, first.received, first.total))
            fetch(client, path, run, tmp, resume) { received, total ->
                set(path, run) { it.copy(received = received, total = total) }
                val now = SystemClock.elapsedRealtime()
                if (now - lastNotify >= NOTIFY_STEP_MS) {
                    lastNotify = now
                    notifyRun(app, id, path, run, DownloadPhase.Downloading, progressNotification(app, id, name, path, received, total))
                }
            }
            // All bytes are here; a pause that raced the last read is moot, a cancel already cleaned up.
            var saving = false
            states.update { m ->
                val cur = m[path]
                saving = cur != null && cur.run == run && (cur.phase == DownloadPhase.Downloading || cur.phase == DownloadPhase.Paused)
                if (saving && cur != null) m + (path to cur.copy(phase = DownloadPhase.Saving)) else m
            }
            if (!saving) {
                if (states.value[path] == null) cancelNotification(app, id)
                return
            }
            notifyRun(app, id, path, run, DownloadPhase.Saving, savingNotification(app, id, name))
            val uri = saveToDownloads(app, name, tmp, mimeForName(name))
            tmp.delete()
            // Saving -> Done in one step, so a cancel that lands right now is not overwritten.
            var done = false
            states.update { m ->
                val c = m[path]
                done = c != null && c.run == run && c.phase == DownloadPhase.Saving
                if (done && c != null) m + (path to c.copy(phase = DownloadPhase.Done, savedUri = uri, error = null)) else m
            }
            if (done) prefs(app).edit().putString(path, uri?.toString().orEmpty()).putString("$path#meta", "$sourceMtime:$sourceSize").apply()
            if (!done) {
                // Cancelled while it was being copied: take the copy back out of Downloads.
                runCatching { app.contentResolver.delete(uri, null, null) }
                states.update { m -> if (m[path]?.run == run) m - path else m }
                cancelNotification(app, id)
                return
            }
            notifyRun(app, id, path, run, DownloadPhase.Done, doneNotification(app, id, name, path, uri, isApk))
        } catch (e: Exception) {
            // call.cancel() surfaces here as an IOException ("Canceled", "Socket closed"); the phase says why.
            val cur = mine(path, run)
            when {
                cur == null -> if (states.value[path] == null) cancelNotification(app, id) // cancelled (cancel() cleaned up)
                cur.phase == DownloadPhase.Paused -> {
                    val got = if (tmp.isFile) tmp.length() else 0L
                    set(path, run) { it.copy(received = got) }
                    notifyRun(app, id, path, run, DownloadPhase.Paused, pausedNotification(app, id, name, path, got, cur.total))
                }
                cur.phase == DownloadPhase.Cancelled -> {
                    tmp.delete()
                    states.update { m -> if (m[path]?.run == run) m - path else m }
                    cancelNotification(app, id)
                }
                e is CancellationException -> {
                    tmp.delete()
                    set(path, run) { it.copy(phase = DownloadPhase.Failed, error = "Cancelled") }
                    cancelNotification(app, id)
                }
                else -> {
                    tmp.delete()
                    val msg = e.message?.ifBlank { null } ?: "Download failed"
                    set(path, run) { it.copy(phase = DownloadPhase.Failed, error = msg) }
                    notifyRun(app, id, path, run, DownloadPhase.Failed, failedNotification(app, id, name, msg))
                }
            }
            if (e is CancellationException) throw e
        }
    }

    private val contentRangeRe = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)
    private val unsatisfiedRe = Regex("""bytes\s+\*/(\d+)""", RegexOption.IGNORE_CASE)

    /**
     * Streams GET /file?path= into [dest], reporting (received, total) every ~200 ms or 1 MiB and once at the end.
     * With [resume] and a partial [dest], asks for the rest with a Range header (and If-Range with the file's
     * Last-Modified, so a file changed while paused comes back whole): 206 appends, 200 (Range ignored or file
     * changed) rewrites from byte 0, 416 deletes the partial and starts over unless the partial is already complete.
     */
    private fun fetch(client: BridgeClient, path: String, run: Int, dest: File, resume: Boolean, onProgress: (Long, Long) -> Unit) {
        val url = client.server.baseUrl.trimEnd('/') + "/file?path=" + java.net.URLEncoder.encode(path, "UTF-8")
        val offset = if (resume && dest.isFile) dest.length() else 0L
        val known = mine(path, run)
        val builder = Request.Builder().url(url).header("Authorization", "Bearer ${client.server.token}")
        if (offset > 0) {
            builder.header("Range", "bytes=$offset-")
            known?.lastModified?.let { builder.header("If-Range", it) }
        }
        // The shared client never times out reads (it carries the WebSocket); a stalled download should fail instead.
        val http = client.http.newBuilder().readTimeout(READ_TIMEOUT_S, TimeUnit.SECONDS).build()
        val call = http.newCall(builder.build())
        calls[path] = call
        // A pause or cancel that came before this call existed.
        if (mine(path, run)?.phase != DownloadPhase.Downloading) call.cancel()
        var startOver = false
        try {
            call.execute().use { res ->
                val range = if (res.code == 206) contentRangeRe.find(res.header("Content-Range").orEmpty()) else null
                if (offset > 0 && res.code == 416 &&
                    unsatisfiedRe.find(res.header("Content-Range").orEmpty())?.groupValues?.get(1)?.toLongOrNull() == offset &&
                    (known?.total ?: -1L) == offset
                ) {
                    onProgress(offset, offset) // a pause raced the last read: the partial is the whole file
                    return@use
                }
                val rangeTotal = range?.groupValues?.get(3)?.toLongOrNull()
                val total0 = known?.total ?: -1L
                if (offset > 0 && (res.code == 416 || (res.code == 206 && (range?.groupValues?.get(1)?.toLongOrNull() != offset ||
                        (total0 > 0 && rangeTotal != null && rangeTotal != total0))))
                ) {
                    startOver = true // the partial no longer fits the file on the computer
                    return@use
                }
                if (!res.isSuccessful) {
                    val msg = runCatching { JSONObject(res.body?.string().orEmpty()).str("error") }.getOrNull()?.ifBlank { null }
                    throw BridgeException(msg ?: "The bridge refused the download (HTTP ${res.code})")
                }
                val body = res.body ?: throw BridgeException("The bridge sent no data")
                val append = offset > 0 && res.code == 206
                val modified = res.header("Last-Modified")
                if (!append) set(path, run) { it.copy(lastModified = modified) }
                val first = if (append) offset else 0L
                val length = body.contentLength().takeIf { it > 0 } ?: res.header("Content-Length")?.toLongOrNull() ?: -1L
                val total = if (append) {
                    range?.groupValues?.get(3)?.toLongOrNull() ?: if (length > 0) first + length else -1L
                } else length
                dest.parentFile?.mkdirs()
                var received = first
                var lastAt = SystemClock.elapsedRealtime()
                var lastBytes = received
                onProgress(received, total)
                body.byteStream().use { input ->
                    FileOutputStream(dest, append).use { out ->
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
        } finally {
            calls.remove(path, call)
        }
        if (startOver) {
            dest.delete()
            set(path, run) { it.copy(received = 0) }
            fetch(client, path, run, dest, resume = false, onProgress = onProgress)
        }
    }

    private fun openApp(app: Context, id: Int): PendingIntent = PendingIntent.getActivity(
        app, id, Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /** A notification button routed to [DownloadActionReceiver]; the action string keeps the three apart. */
    private fun action(app: Context, action: String, path: String, name: String, requestCode: Int): PendingIntent =
        PendingIntent.getBroadcast(
            app, requestCode,
            Intent(app, DownloadActionReceiver::class.java).setAction(action).putExtra(EXTRA_PATH, path).putExtra(EXTRA_NAME, name),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun base(app: Context, id: Int, title: String) = NotificationCompat.Builder(app, CHANNEL_DOWNLOADS)
        .setSmallIcon(R.drawable.ic_stat_harness)
        .setContentTitle(title)
        .setContentIntent(openApp(app, id))
        .setOnlyAlertOnce(true)

    private fun progressNotification(app: Context, id: Int, name: String, path: String, received: Long, total: Long): android.app.Notification {
        val pct = if (total > 0) (received * 100 / total).toInt().coerceIn(0, 100) else -1
        return base(app, id, "Downloading $name")
            .setContentText(if (pct >= 0) "$pct%  \u00b7  ${downloadProgressText(received, total)}" else downloadProgressText(received, total))
            .setProgress(100, pct.coerceAtLeast(0), pct < 0)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .addAction(0, "Pause", action(app, ACTION_PAUSE, path, name, id xor 0x7A05E))
            .addAction(0, "Cancel", action(app, ACTION_CANCEL, path, name, id xor 0xCA9CE))
            .build()
    }

    private fun pausedNotification(app: Context, id: Int, name: String, path: String, received: Long, total: Long): android.app.Notification {
        val pct = if (total > 0) (received * 100 / total).toInt().coerceIn(0, 100) else -1
        return base(app, id, "Paused: $name (${downloadProgressText(received, total)})")
            .setContentText(if (pct >= 0) "$pct% downloaded  \u00b7  Resume continues from here" else "Resume continues from here")
            .setProgress(100, pct.coerceAtLeast(0), false)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .addAction(0, "Resume", action(app, ACTION_RESUME, path, name, id xor 0x2E5D3))
            .addAction(0, "Cancel", action(app, ACTION_CANCEL, path, name, id xor 0xCA9CE))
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

    /**
     * Opening a saved file from the notification always goes through MainActivity, which probes the saved URI
     * first: a file deleted from Downloads must drop its stale Done state instead of firing a raw intent at a
     * dead grant (that crashed the app). MainActivity then routes it — an APK to the installer, a text file
     * (md, txt, json, csv) to the in-app viewer, anything else to the app the user picks.
     */
    private fun openIntent(app: Context, id: Int, name: String, path: String, uri: Uri): PendingIntent =
        PendingIntent.getActivity(
            app, id xor 0x0BE4,
            Intent(app, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_OPEN_FILE_URI, uri.toString())
                .putExtra(EXTRA_OPEN_FILE_NAME, name)
                .putExtra(EXTRA_OPEN_FILE_PATH, path),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun doneNotification(app: Context, id: Int, name: String, path: String, uri: Uri, isApk: Boolean): android.app.Notification {
        val open = openIntent(app, id, name, path, uri)
        return base(app, id, "Saved to Downloads: $name")
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentText(if (isApk) "Tap Install to install it" else "Tap to open it")
            .setContentIntent(open)
            .addAction(0, if (isApk) "Install" else "Open", open)
            .build()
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

    private fun cancelNotification(app: Context, id: Int) {
        runCatching { NotificationManagerCompat.from(app).cancel(NOTIFY_TAG, id) }
    }

    /** Drops every download notification left over from a previous process: an upgrade does not clear posted
     *  notifications, and one posted by an older version still carries a raw intent at a saved URI that can
     *  crash when tapped. Downloads run in this object's scope, so a fresh process has none in flight. */
    fun cancelStaleDownloadNotifications(app: Context) {
        runCatching {
            val nm = app.getSystemService(android.content.Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
            nm.activeNotifications?.filter { it.tag == NOTIFY_TAG }?.forEach { nm.cancel(it.tag, it.id) }
        }
    }
}
