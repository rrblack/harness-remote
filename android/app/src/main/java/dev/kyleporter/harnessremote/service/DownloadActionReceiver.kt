package dev.kyleporter.harnessremote.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.kyleporter.harnessremote.net.DownloadManager

/**
 * The Pause, Resume and Cancel buttons on a download notification (see DownloadManager). Registered in the
 * manifest, not exported; each call only flips the download's state and aborts or relaunches its transfer, so it
 * is done well within a receiver's time limit.
 */
class DownloadActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val path = intent.getStringExtra(DownloadManager.EXTRA_PATH) ?: return
        when (intent.action) {
            DownloadManager.ACTION_PAUSE -> DownloadManager.pause(context, path)
            DownloadManager.ACTION_RESUME -> DownloadManager.resume(context, path)
            DownloadManager.ACTION_CANCEL -> DownloadManager.cancel(context, path, intent.getStringExtra(DownloadManager.EXTRA_NAME))
        }
    }
}
