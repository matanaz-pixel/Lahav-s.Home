package com.lahav.placereminders.geo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofenceStatusCodes
import com.google.android.gms.location.GeofencingEvent
import com.lahav.placereminders.Engine
import com.lahav.placereminders.EventLog
import kotlinx.coroutines.launch

/** אירועי Geofence מ-Play Services. */
class GeofenceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val event = GeofencingEvent.fromIntent(intent) ?: return
        if (event.hasError()) {
            EventLog.log(context, "אירוע מהמערכת: שגיאה ${event.errorCode}" +
                if (event.errorCode == GeofenceStatusCodes.GEOFENCE_NOT_AVAILABLE) " (המיקום כובה או 'דיוק מיקום' כבוי; האזורים נמחקו)" else "")
            // GEOFENCE_NOT_AVAILABLE: המיקום כובה. המערכת מחקה את כל ה-geofences.
            // מסך "בריאות" יציג אזהרה; הרשת של 6 שעות + פתיחת האפליקציה ירשמו מחדש.
            if (event.errorCode == GeofenceStatusCodes.GEOFENCE_NOT_AVAILABLE) {
                GeofenceManager.setUnavailable(context, true)
            }
            return
        }
        val transition = event.geofenceTransition
        val fences = event.triggeringGeofences.orEmpty()
        // הפעלת שירות ההתקרבות מיד, בתוך onReceive: החריג שמתיר Foreground Service
        // מהרקע (Android 12+) תקף רק בזמן הטיפול באירוע ה-Geofence.
        if (transition == Geofence.GEOFENCE_TRANSITION_ENTER &&
            fences.any { it.requestId.startsWith(GeofenceManager.PREFIX_OUTER) }
        ) {
            val radius = fences.first { it.requestId.startsWith(GeofenceManager.PREFIX_OUTER) }.requestId.split('|').getOrNull(1)
            EventLog.log(context, "אירוע מהמערכת: נכנסת לטבעת התקרבות של $radius מ'. מפעיל GPS מהיר")
            ApproachService.start(context)
        }

        val inner = fences.map { it.requestId }.filter { it.startsWith(GeofenceManager.PREFIX_INNER) }
        if (inner.isEmpty()) return
        val pending = goAsync() // לא לתת לתהליך למות לפני שההתראה הוצגה
        Engine.scope.launch {
            try {
                for (rid in inner) {
                    val id = rid.removePrefix(GeofenceManager.PREFIX_INNER)
                    when (transition) {
                        Geofence.GEOFENCE_TRANSITION_ENTER -> Engine.observe(context, id, inside = true, source = "Geofence")
                        Geofence.GEOFENCE_TRANSITION_EXIT -> Engine.observe(context, id, inside = false, source = "Geofence")
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }
}

/** רישום מחדש אחרי אתחול, עדכון אפליקציה, וכרשת ביטחון תקופתית. */
class RestoreReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, ACTION_PERIODIC -> {
                if (intent.action != ACTION_PERIODIC) EventLog.log(context, "רישום מחדש אחרי " + if (intent.action == Intent.ACTION_BOOT_COMPLETED) "אתחול" else "עדכון אפליקציה")
                val pending = goAsync()
                Engine.scope.launch {
                    try {
                        GeofenceManager.sync(context)
                    } finally {
                        pending.finish()
                    }
                }
            }
        }
    }

    companion object {
        const val ACTION_PERIODIC = "com.lahav.placereminders.RESYNC"
    }
}
