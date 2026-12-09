package com.lahav.placereminders.geo

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import com.lahav.placereminders.Engine
import com.lahav.placereminders.EventLog
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.location.GeofenceStatusCodes
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await

/**
 * רישום geofences לפי מצב המאגר. פונקציה אחת, אידמפוטנטית: מוחקת הכול ורושמת מחדש.
 * נקראת בפתיחת האפליקציה, אחרי כל שינוי, אחרי אתחול/עדכון, וכל 6 שעות כרשת ביטחון
 * (geofences נמחקים כשמכבים מיקום או מנקים את Play Services, בלי שום אירוע שמודיע לנו).
 */
object GeofenceManager {
    private const val MAX_GEOFENCES = 100
    private val mutex = Mutex()

    const val PREFIX_INNER = "i|"
    const val PREFIX_OUTER = "o|"

    fun hasPermissions(context: Context): Boolean {
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val bg = Build.VERSION.SDK_INT < 29 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
        return fine && bg
    }

    private fun pendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(context, GeofenceReceiver::class.java),
        // MUTABLE חובה: Play Services ממלא את פרטי האירוע בתוך ה-Intent
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    )

    @SuppressLint("MissingPermission")
    suspend fun sync(context: Context): Result<Int> = mutex.withLock {
        val app = context.applicationContext
        scheduleSafetyNet(app)
        if (!hasPermissions(app)) {
            EventLog.log(app, "רישום אזורים: דילוג, חסרה הרשאת מיקום (מדויק/תמיד)")
            return@withLock Result.failure(SecurityException("no location permission"))
        }

        val fences = mutableListOf<Geofence>()
        for (r in Engine.store(app).items.value.filter { it.enabled }.sortedBy { it.createdAt }) {
            if (fences.size >= MAX_GEOFENCES) break
            fences += Geofence.Builder()
                .setRequestId(PREFIX_INNER + r.id)
                .setCircularRegion(r.lat, r.lng, r.radiusM.toFloat())
                .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_ENTER or Geofence.GEOFENCE_TRANSITION_EXIT)
                .setExpirationDuration(Geofence.NEVER_EXPIRE)
                .setNotificationResponsiveness(0) // הכי מהר שהמערכת מסכימה
                .build()
            if (r.usesFastMode && !r.inside) {
                for (radius in GeoMath.approachRadii(r.radiusM)) {
                    if (fences.size >= MAX_GEOFENCES) break
                    fences += Geofence.Builder()
                        .setRequestId("$PREFIX_OUTER$radius|${r.id}")
                        .setCircularRegion(r.lat, r.lng, radius.toFloat())
                        .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_ENTER)
                        .setExpirationDuration(Geofence.NEVER_EXPIRE)
                        .setNotificationResponsiveness(0)
                        .build()
                }
            }
        }

        val client = LocationServices.getGeofencingClient(app)
        val pi = pendingIntent(app)
        runCatching {
            client.removeGeofences(pi).await()
            if (fences.isNotEmpty()) {
                // טבעות ההתקרבות בלי initialTrigger: אחרת כל רישום מחדש בבית היה מפעיל GPS.
                // הפנימי עם ENTER|EXIT ראשוני כדי לתקן מצב "בפנים/בחוץ" ישן.
                // מכונת המצבים ב-Engine מונעת התראה כפולה.
                val inner = fences.filter { it.requestId.startsWith(PREFIX_INNER) }
                val outer = fences - inner.toSet()
                client.addGeofences(
                    GeofencingRequest.Builder()
                        .setInitialTrigger(GeofencingRequest.INITIAL_TRIGGER_ENTER or GeofencingRequest.INITIAL_TRIGGER_EXIT)
                        .addGeofences(inner).build(),
                    pi,
                ).await()
                if (outer.isNotEmpty()) {
                    client.addGeofences(
                        GeofencingRequest.Builder().setInitialTrigger(0).addGeofences(outer).build(),
                        pi,
                    ).await()
                }
            }
            setUnavailable(app, false)
            val inner = fences.count { it.requestId.startsWith(PREFIX_INNER) }
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
                putInt(KEY_COUNT, fences.size)
                putLong(KEY_SYNCED_AT, System.currentTimeMillis())
            }
            EventLog.log(app, "רישום אזורים: הצליח. $inner תזכורות, ${fences.size - inner} טבעות התקרבות")
            fences.size
        }.onFailure { e ->
            setUnavailable(app, true)
            val code = (e as? ApiException)?.statusCode
            EventLog.log(app, "רישום אזורים: נכשל. " + when (code) {
                GeofenceStatusCodes.GEOFENCE_NOT_AVAILABLE -> "המערכת סירבה (1000). כמעט תמיד: 'דיוק מיקום של Google' כבוי"
                GeofenceStatusCodes.GEOFENCE_TOO_MANY_GEOFENCES -> "יותר מדי אזורים (1001)"
                GeofenceStatusCodes.GEOFENCE_INSUFFICIENT_LOCATION_PERMISSION -> "אין הרשאת מיקום 'תמיד' (1004)"
                null -> e.javaClass.simpleName + ": " + e.message
                else -> "קוד $code"
            })
        }
    }

    /** רשת ביטחון: רישום מחדש כל ~6 שעות. לא מדויק בכוונה, כדי לא לבזבז סוללה. */
    private fun scheduleSafetyNet(context: Context) {
        val pi = PendingIntent.getBroadcast(
            context, 1,
            Intent(context, RestoreReceiver::class.java).setAction(RestoreReceiver.ACTION_PERIODIC),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        context.getSystemService(AlarmManager::class.java).setInexactRepeating(
            AlarmManager.ELAPSED_REALTIME,
            SystemClock.elapsedRealtime() + AlarmManager.INTERVAL_HOUR * 6,
            AlarmManager.INTERVAL_HOUR * 6,
            pi,
        )
    }

    private const val PREFS = "geo"
    private const val KEY_UNAVAILABLE = "unavailable"
    private const val KEY_COUNT = "count"
    private const val KEY_SYNCED_AT = "syncedAt"

    /** כמה אזורים רשומים כרגע במערכת, ומתי נרשמו לאחרונה בהצלחה. */
    fun lastSync(context: Context): Pair<Int, Long> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).let { it.getInt(KEY_COUNT, 0) to it.getLong(KEY_SYNCED_AT, 0L) }

    fun setUnavailable(context: Context, value: Boolean) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putBoolean(KEY_UNAVAILABLE, value) }

    fun isUnavailable(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_UNAVAILABLE, false)
}
