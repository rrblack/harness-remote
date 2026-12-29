package dev.kyleporter.harnessremote.service

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.kyleporter.harnessremote.MainActivity
import dev.kyleporter.harnessremote.R
import dev.kyleporter.harnessremote.net.Server
import dev.kyleporter.harnessremote.net.SessionSummary
import dev.kyleporter.harnessremote.net.plainText

const val CHANNEL_CONNECTION = "connection"
const val CHANNEL_AGENT = "agent"
const val CHANNEL_DOWNLOADS = "downloads"
const val EXTRA_SESSION = "session"

fun ensureChannels(context: Context) {
    val nm = context.getSystemService(NotificationManager::class.java)
    nm.createNotificationChannel(
        NotificationChannel(CHANNEL_CONNECTION, "Bridge connection", NotificationManager.IMPORTANCE_MIN).apply {
            description = "Keeps the connection to your computer open while the app is in the background"
        }
    )
    nm.createNotificationChannel(
        NotificationChannel(CHANNEL_AGENT, "Agent activity", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "A turn finished or a harness is waiting for your input"
        }
    )
    nm.createNotificationChannel(
        NotificationChannel(CHANNEL_DOWNLOADS, "Downloads", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Progress and results of files saved from your computer to the phone"
        }
    )
}

class Notifier(private val context: Context) {
    fun onSessions(
        server: Server,
        old: List<SessionSummary>,
        new: List<SessionSummary>,
        foreground: Boolean,
    ) {
        if (old.isEmpty()) return
        val before = old.associateBy { it.id }
        for (s in new) {
            // The bridge lists one session per Bionic chat and may switch which one: compare with the one it replaced.
            val prev = before[s.id] ?: s.aliases.firstNotNullOfOrNull { before[it] } ?: continue
            if (prev.state == s.state || foreground) continue
            val (title, body) = when {
                s.state == "waiting" -> waitingText(s)
                // A turn that ended in a model error (e.g. a 402) is not "done": say so, with the error.
                prev.busy && s.state == "idle" && s.lastError.isNotBlank() -> "${s.title} hit an error" to
                    s.lastError.lines().first().removePrefix("⚠").trim().ifBlank { "The model call failed. Tap to see it." }
                // Body is the agent's last text reply only. The preview fallback used to leak the
                // last tool command (e.g. a shell grep) when the turn ended mid-tool with no reply.
                prev.busy && s.state == "idle" -> "${s.title} is done" to
                    plainText(s.reply).ifBlank { "Finished. Tap to see the result." }
                prev.busy && s.state == "exited" -> "${s.title} stopped" to "The agent process ended. Tap to open the session."
                else -> null
            } ?: continue
            post(server, s, title, body)
        }
    }

    // An approval card reads "Run this command?\nnpm install\n\nReviewer: …": the first line is the question.
    private fun waitingText(s: SessionSummary): Pair<String, String> {
        val ask = plainText(s.ask)
        if (ask.isBlank()) return "${s.title} needs you" to "The agent is waiting for your answer. Tap to open it."
        val question = ask.lines().first().removePrefix("⚠").trim()
        val detail = ask.lines().drop(1).joinToString("\n").trim()
        val title = when {
            ask.startsWith("⚠") -> "${s.title}: check before it runs"
            question.endsWith("?") -> "${s.title} needs your OK"
            else -> "${s.title} needs you"
        }
        return title to listOf(question, detail).filter { it.isNotBlank() }.joinToString("\n")
    }

    private fun post(server: Server, s: SessionSummary, title: String, text: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        ensureChannels(context)
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(EXTRA_SESSION, s.id)
        val pi = PendingIntent.getActivity(
            context, s.id.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val body = if (text.length > 900) text.take(900).substringBeforeLast(' ') + "…" else text
        val n = NotificationCompat.Builder(context, CHANNEL_AGENT)
            .setSmallIcon(R.drawable.ic_stat_harness)
            .setContentTitle(title)
            .setContentText(body.lineSequence().firstOrNull { it.isNotBlank() } ?: body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setSubText(server.name)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(s.id.hashCode(), n) }
    }
}
