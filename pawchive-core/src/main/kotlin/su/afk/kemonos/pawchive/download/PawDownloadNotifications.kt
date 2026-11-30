package su.afk.kemonos.pawchive.download

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.core.content.getSystemService
import androidx.work.ForegroundInfo
import su.afk.kemonos.pawchive.R

/**
 * Уведомление обхода ленты.
 *
 * Сами файлы качает системный загрузчик и показывает их прогресс сам. Здесь
 * видно другое: что обход ещё идёт и сколько файлов уже отдано в очередь.
 * Без переднего плана система замораживает процесс, едва пользователь ушёл
 * с экрана, и оставшиеся посты никто не поставит.
 */
internal object PawDownloadNotifications {

    private const val CHANNEL_ID = "pawchive_downloads"

    fun foregroundInfo(context: Context, title: String, text: String, notificationId: Int): ForegroundInfo {
        ensureChannel(context)

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openApp(context))
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()

        return ForegroundInfo(
            notificationId,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
    }

    fun showFinished(context: Context, title: String, text: String, notificationId: Int) {
        ensureChannel(context)
        val manager = context.getSystemService<NotificationManager>() ?: return

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openApp(context))
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setAutoCancel(true)
            .build()

        manager.notify(notificationId, notification)
    }

    fun idFor(key: String): Int = 50_000 + (key.hashCode() and 0x0FFF)

    private fun openApp(context: Context): PendingIntent? {
        val intent = context.packageManager
            .getLaunchIntentForPackage(context.packageName)
            ?.apply { flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP }
            ?: return null

        return PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun ensureChannel(context: Context) {
        val manager = context.getSystemService<NotificationManager>() ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.paw_download_channel),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = context.getString(R.string.paw_download_channel_desc)
            },
        )
    }
}
