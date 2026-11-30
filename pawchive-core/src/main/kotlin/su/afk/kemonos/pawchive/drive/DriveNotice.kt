package su.afk.kemonos.pawchive.drive

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.content.getSystemService
import su.afk.kemonos.pawchive.R

/**
 * Уведомление «ссылкам Drive нужна учётная запись».
 *
 * Очередь идёт в фоне и спросить сама не может. Нажатие открывает
 * приложение с [EXTRA_DRIVE_PROMPT]: оно и показывает вопрос.
 */
object DriveNotice {

    /** Открыть вопрос про учётные записи Google сразу после запуска. */
    const val EXTRA_DRIVE_PROMPT = "su.afk.kemonos.pawchive.extra.DRIVE_PROMPT"

    private const val CHANNEL_ID = "pawchive_drive_accounts"
    private const val NOTIFICATION_ID = 49_321

    fun showWaiting(context: Context, count: Int) {
        if (count <= 0) return cancel(context)
        val manager = context.getSystemService<NotificationManager>() ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.paw_drive_channel),
                NotificationManager.IMPORTANCE_DEFAULT,
            ),
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle(context.getString(R.string.paw_drive_waiting_title))
            .setContentText(context.getString(R.string.paw_drive_waiting_text, count))
            .setStyle(NotificationCompat.BigTextStyle().bigText(context.getString(R.string.paw_drive_waiting_text, count)))
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentIntent(openPrompt(context))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()
        runCatching { manager.notify(NOTIFICATION_ID, notification) }
    }

    fun cancel(context: Context) {
        context.getSystemService<NotificationManager>()?.cancel(NOTIFICATION_ID)
    }

    private fun openPrompt(context: Context): PendingIntent? {
        val intent = context.packageManager
            .getLaunchIntentForPackage(context.packageName)
            ?.apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(EXTRA_DRIVE_PROMPT, true)
            }
            ?: return null
        return PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
