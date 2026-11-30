package su.afk.kemonos.pikpak.work

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.core.content.getSystemService
import androidx.work.ForegroundInfo
import su.afk.kemonos.pikpak.R
import su.afk.kemonos.pikpak.api.PIKPAK_FOREGROUND_NOTIFICATION_ID

/**
 * Уведомление о переносе.
 *
 * Без него воркер считается обычной фоновой работой и обязан уложиться в лимит
 * выполнения; видеофайл на медленной сети в него не укладывается, а рестарт
 * начинал бы скачивание заново — Range-докачки у источников нет.
 */
internal object PikPakNotifications {

    private const val CHANNEL_ID = "pikpak_transfers"

    fun foregroundInfo(context: Context, fileName: String): ForegroundInfo {
        ensureChannel(context)

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle(context.getString(R.string.pikpak_notification_title))
            .setContentText(fileName)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setOngoing(true)
            .setSilent(true)
            .build()

        return ForegroundInfo(
            PIKPAK_FOREGROUND_NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
    }

    private fun ensureChannel(context: Context) {
        val manager = context.getSystemService<NotificationManager>() ?: return

        /** Создание канала идемпотентно: повторный вызов ничего не ломает. */
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.pikpak_notification_channel),
                NotificationManager.IMPORTANCE_LOW,
            )
        )
    }
}
