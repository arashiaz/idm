package ir.idm.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import ir.idm.app.R
import ir.idm.app.ui.MainActivity
import ir.idm.core.DownloadProgress

object Notifications {
    const val CHANNEL_ID = "downloads"
    const val SUMMARY_ID = 42

    /** One notification per download, so two parallel downloads cannot overwrite each other. */
    fun notificationId(downloadId: Long): Int = 1000 + (downloadId % 100_000).toInt()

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
