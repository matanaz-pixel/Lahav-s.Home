package com.lahav.placereminders

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.lahav.placereminders.data.Fire
import com.lahav.placereminders.data.Reminder

object Notifier {
    const val CH_ALERTS = "alerts"
    const val CH_TRACKING = "tracking"
    const val TRACKING_ID = 1

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_ALERTS, context.getString(R.string.channel_alerts), NotificationManager.IMPORTANCE_HIGH).apply {
                enableVibration(true)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_TRACKING, context.getString(R.string.channel_tracking), NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
            }
        )
    }

    fun notificationId(reminderId: String) = 1000 + (reminderId.hashCode() and 0x7fffffff) % 1_000_000

    /** null אם אפשר להציג; אחרת הסיבה שההתראה תיחסם. */
    fun blockedReason(context: Context): String? {
        val nm = NotificationManagerCompat.from(context)
        return when {
            android.os.Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED -> "אין הרשאת התראות"
            !nm.areNotificationsEnabled() -> "ההתראות של האפליקציה כבויות בהגדרות"
            nm.getNotificationChannel(CH_ALERTS)?.importance == NotificationManager.IMPORTANCE_NONE -> "ערוץ 'תזכורות' כבוי בהגדרות"
            else -> null
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    fun showReminder(context: Context, r: Reminder, fire: Fire) {
        blockedReason(context)?.let {
            EventLog.log(context, "התראה \"${r.title}\" נחסמה: $it")
            return
        }
        EventLog.log(context, "התראה הוצגה: \"${r.title}\"")
        val nid = notificationId(r.id)
        val place = r.placeName.ifBlank { context.getString(R.string.the_place) }
        val text = buildString {
            append(context.getString(if (fire == Fire.ENTER) R.string.arrived_at else R.string.left_from, place))
            if (r.note.isNotBlank()) append("\n").append(r.note)
        }
        val open = PendingIntent.getActivity(
            context, nid,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(context, CH_ALERTS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(r.title)
            .setContentText(text.lineSequence().first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(Notification.DEFAULT_ALL)
            .setAutoCancel(true)
            .setContentIntent(open)
            .addAction(0, context.getString(R.string.action_done), action(context, r.id, fire, ACTION_DONE, 0))
            .addAction(0, context.getString(R.string.action_snooze_15), action(context, r.id, fire, ACTION_SNOOZE, 15))
            .addAction(0, context.getString(R.string.action_snooze_60), action(context, r.id, fire, ACTION_SNOOZE, 60))
            .build()
        try {
            NotificationManagerCompat.from(context).notify(nid, n) // ההרשאה נבדקה ב-blockedReason
        } catch (e: SecurityException) {
            EventLog.log(context, "התראה \"${r.title}\" נחסמה: ${e.message}")
        }
    }

    fun trackingNotification(context: Context, text: String): Notification =
        NotificationCompat.Builder(context, CH_TRACKING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.tracking_title))
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(
                PendingIntent.getActivity(
                    context, 0, Intent(context, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE,
                )
            )
            .build()

    private fun action(context: Context, id: String, fire: Fire, action: String, minutes: Int): PendingIntent {
        val i = Intent(context, NotificationActionReceiver::class.java)
            .setAction(action)
            .putExtra(EXTRA_ID, id)
            .putExtra(EXTRA_FIRE, fire.name)
            .putExtra(EXTRA_MINUTES, minutes)
        return PendingIntent.getBroadcast(
            context, (id + action + minutes).hashCode(), i,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    const val ACTION_DONE = "com.lahav.placereminders.DONE"
    const val ACTION_SNOOZE = "com.lahav.placereminders.SNOOZE"
    const val ACTION_SNOOZE_FIRE = "com.lahav.placereminders.SNOOZE_FIRE"
    const val EXTRA_ID = "id"
    const val EXTRA_FIRE = "fire"
    const val EXTRA_MINUTES = "minutes"
}

class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(Notifier.EXTRA_ID) ?: return
        val fire = runCatching { Fire.valueOf(intent.getStringExtra(Notifier.EXTRA_FIRE)!!) }.getOrDefault(Fire.ENTER)
        val nm = NotificationManagerCompat.from(context)
        when (intent.action) {
            Notifier.ACTION_DONE -> nm.cancel(Notifier.notificationId(id))
            Notifier.ACTION_SNOOZE -> {
                nm.cancel(Notifier.notificationId(id))
                val minutes = intent.getIntExtra(Notifier.EXTRA_MINUTES, 15)
                val pi = PendingIntent.getBroadcast(
                    context, id.hashCode(),
                    Intent(context, NotificationActionReceiver::class.java)
                        .setAction(Notifier.ACTION_SNOOZE_FIRE)
                        .putExtra(Notifier.EXTRA_ID, id)
                        .putExtra(Notifier.EXTRA_FIRE, fire.name),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                // לא-מדויק אבל עובד גם במצב Doze, ולא דורש הרשאת "התראות מדויקות"
                context.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + minutes * 60_000L,
                    pi,
                )
            }
            Notifier.ACTION_SNOOZE_FIRE -> {
                // אם התזכורת נמחקה בינתיים, לא מזכירים
                val r = Engine.store(context).get(id) ?: return
                Notifier.showReminder(context, r, fire)
            }
        }
    }
}
