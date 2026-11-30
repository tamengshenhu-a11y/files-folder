package su.afk.kemonos.creatorProfile.work

import android.app.NotificationChannel
import android.app.PendingIntent
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.core.content.getSystemService
import androidx.work.ForegroundInfo
import su.afk.kemonos.pikpak.api.BULK_QUEUE_FOREGROUND_NOTIFICATION_ID
import su.afk.kemonos.ui.R

/**
 * Уведомление очереди авторов.
 *
 * Без него процесс без активного экрана замораживается, и очередь не переходит
 * к следующему автору: воркеры уже поставленных файлов доработают, а вот
 * запустить обход следующей ленты будет некому.
 */
internal object BulkQueueNotifications {

    private const val CHANNEL_ID = "bulk_download_queue"

    /**
     * @param queued сколько авторов ещё ждёт своей очереди.
     */
    fun foregroundInfo(context: Context, creatorName: String, queued: Int = 0): ForegroundInfo {
        ensureChannel(context)

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle(context.getString(R.string.bulk_queue_notification_title))
            .setContentText(
                if (queued > 0) {
                    context.getString(R.string.bulk_queue_notification_text, creatorName, queued)
                } else {
                    creatorName
                }
            )
            /** Из шторки — сразу к очереди: иначе экран приходится искать. */
            .setContentIntent(openApp(context))
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setSilent(true)
            .build()

        return ForegroundInfo(
            BULK_QUEUE_FOREGROUND_NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
    }

    /**
     * Открывает приложение с того места, где оно было.
     *
     * Новый экран не запускается: загрузка идёт фоном, и пользователю нужен не
     * отдельный экран, а то, что он и так открывал.
     */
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

        /** Создание канала идемпотентно: повторный вызов ничего не ломает. */
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.bulk_queue_notification_channel),
                NotificationManager.IMPORTANCE_LOW,
            )
        )
    }
}
