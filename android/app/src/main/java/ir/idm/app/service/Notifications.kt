package ir.idm.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import ir.idm.app.R
import ir.idm.app.ui.FileOpener
import ir.idm.app.ui.MainActivity
import ir.idm.core.DownloadProgress

object Notifications {
    const val CHANNEL_ID = "downloads"
    const val DONE_CHANNEL_ID = "downloads_done"
    const val DONE_SILENT_CHANNEL_ID = "downloads_done_silent"
    const val SUMMARY_ID = 42

    /** One notification per download, so two parallel downloads cannot overwrite each other. */
    fun notificationId(downloadId: Long): Int = 1000 + (downloadId % 100_000).toInt()

    /** Kept in a separate id range so it never collides with the progress notification. */
    fun doneId(downloadId: Long): Int = 500_000 + (downloadId % 100_000).toInt()

    /**
     * A finished download deserves its own notification: the ongoing one is cancelled, and
     * "the file you asked for is ready" is the only news this app has to deliver.
     */
    fun finished(
        context: Context,
        fileName: String,
        fileUri: Uri?,
        mimeType: String?,
        downloadId: Long,
        alert: Boolean,
    ): Notification {
        val openApp = PendingIntent.getActivity(
            context,
            1,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(
            context,
            if (alert) DONE_CHANNEL_ID else DONE_SILENT_CHANNEL_ID,
        )
            .setContentTitle(context.getString(R.string.download_completed))
            .setContentText(fileName)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentIntent(openApp)
            .setAutoCancel(true)
            .setPriority(if (alert) NotificationCompat.PRIORITY_DEFAULT else NotificationCompat.PRIORITY_LOW)

        if (fileUri != null) {
            // Same rules as the in-app button: an APK needs the install gate first, and the
            // action must carry the content-URI grant or the installer reads nothing.
            val opensApk = FileOpener.isApk(mimeType, fileName)
            val intent = when {
                opensApk && !FileOpener.canInstall(context) -> FileOpener.installSettings(context)
                opensApk -> FileOpener.viewIntent(fileUri, FileOpener.APK_MIME)
                else -> FileOpener.viewIntent(fileUri, mimeType ?: "*/*")
            }
            val open = PendingIntent.getActivity(
                context,
                doneId(downloadId),
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            builder.addAction(0, context.getString(R.string.action_open), open)
        }
        return builder.build()
    }

    /** The ongoing notification that keeps the foreground service alive. */
    fun summary(context: Context, running: Int): Notification {
        val openApp = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle(context.getString(R.string.download_in_progress))
            .setContentText("$running download(s)")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = context.getString(R.string.notification_channel_description)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)

        // Two channels, because "silent" is a channel property, not a per-notification one.
        val done = NotificationChannel(
            DONE_CHANNEL_ID,
            context.getString(R.string.channel_done_name),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = context.getString(R.string.channel_done_description)
            enableVibration(true)
        }
        val doneSilent = NotificationChannel(
            DONE_SILENT_CHANNEL_ID,
            context.getString(R.string.channel_done_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = context.getString(R.string.channel_done_description)
            setShowBadge(false)
        }
        manager.createNotificationChannel(done)
        manager.createNotificationChannel(doneSilent)
    }

    fun build(
        context: Context,
        title: String,
        progress: DownloadProgress?,
        cancelId: Long = -1,
    ): Notification {
        val openApp = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle(title)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)

        if (progress != null) {
            val total = progress.totalBytes
            if (total != null && total > 0) {
                builder.setProgress(1000, ((progress.downloadedBytes * 1000) / total).toInt(), false)
                builder.setContentText(
                    "%.1f MB / %.1f MB  %s/s  (%d conns)".format(
                        progress.downloadedBytes / 1e6,
                        total / 1e6,
                        formatSpeed(progress.bytesPerSecond),
                        progress.connections,
                    ),
                )
            } else {
                builder.setProgress(0, 0, true)
                builder.setContentText("%.1f MB  %s/s".format(progress.downloadedBytes / 1e6, formatSpeed(progress.bytesPerSecond)))
            }
        }

        if (cancelId > 0 && progress != null) {
            val pause = PendingIntent.getService(
                context,
                (cancelId + 1000).toInt(),
                Intent(context, DownloadService::class.java).apply {
                    action = DownloadService.ACTION_PAUSE
                    putExtra(DownloadService.EXTRA_ID, cancelId)
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            builder.addAction(0, context.getString(R.string.action_pause), pause)
        }

        if (cancelId > 0) {
            val cancel = PendingIntent.getService(
                context,
                cancelId.toInt(),
                Intent(context, DownloadService::class.java).apply {
                    action = DownloadService.ACTION_CANCEL
                    putExtra(DownloadService.EXTRA_ID, cancelId)
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            builder.addAction(0, context.getString(R.string.action_cancel), cancel)
        }

        return builder.build()
    }

    private fun formatSpeed(bytesPerSecond: Double): String = when {
        bytesPerSecond >= 1024 * 1024 -> "%.1f MB".format(bytesPerSecond / (1024 * 1024))
        bytesPerSecond >= 1024 -> "%.0f KB".format(bytesPerSecond / 1024)
        else -> "%.0f B".format(bytesPerSecond)
    }
}
