package com.lahav.placereminders.geo

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.lahav.placereminders.Engine
import com.lahav.placereminders.EventLog
import com.lahav.placereminders.Notifier
import com.lahav.placereminders.R
import kotlinx.coroutines.launch

/**
 * "מצב מהיר": מתעורר כשנכנסים לטבעת התקרבות, דוגם GPS בתדירות שעולה ככל שמתקרבים,
 * ומתריע תוך שניות מהכניסה לרדיוס, במקום ~2 דקות של Geofence ברקע.
 * נעצר מעצמו כשאין למה לחכות (ראה [ApproachTracker]).
 */
class ApproachService : Service() {
    private val client by lazy { LocationServices.getFusedLocationProviderClient(this) }
    private var tracker: ApproachTracker? = null
    private var currentInterval = 0L
    private var lastFixAt = 0L
    private val handler = Handler(Looper.getMainLooper())

    /** כלב שמירה: אם ה-GPS לא מחזיר תשובות (מרתף, חניון), לא נשארים דלוקים לנצח. */
    private val watchdog = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            val started = startedAt
            if (now - lastFixAt > ApproachTracker.STALL_MS || now - started > ApproachTracker.MAX_RUN_MS) {
                EventLog.log(this@ApproachService, "GPS מהיר: נעצר (אין קליטת GPS או עבר הזמן המרבי)")
                stopSelf()
            } else {
                handler.postDelayed(this, 60_000)
            }
        }
    }
    private var startedAt = 0L

    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            result.lastLocation?.let(::onLocation)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // חובה לקרוא ל-startForeground מיד (תוך 5 שניות) אחרת המערכת קורסת את האפליקציה
        val ok = runCatching {
            ServiceCompat.startForeground(
                this, Notifier.TRACKING_ID,
                Notifier.trackingNotification(this, getString(R.string.tracking_text)),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0,
            )
        }.onFailure {
            Log.w(TAG, "startForeground refused", it)
            EventLog.log(this, "GPS מהיר: המערכת סירבה להפעיל (${it.javaClass.simpleName}). נשען על Geofence רגיל")
        }.isSuccess
        if (!ok || !GeofenceManager.hasPermissions(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (tracker == null) {
            startedAt = System.currentTimeMillis()
            lastFixAt = startedAt
            tracker = ApproachTracker(startedAt)
            EventLog.log(this, "GPS מהיר: התחיל")
            request(5_000)
            handler.postDelayed(watchdog, 60_000)
        }
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun request(intervalMs: Long) {
        if (intervalMs == currentInterval) return
        currentInterval = intervalMs
        val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, intervalMs)
            .setMinUpdateIntervalMillis(intervalMs / 2)
            .setWaitForAccurateLocation(false)
            .build()
        client.removeLocationUpdates(callback)
        client.requestLocationUpdates(req, callback, Looper.getMainLooper())
    }

    private fun onLocation(loc: Location) {
        val t = tracker ?: return
        lastFixAt = System.currentTimeMillis()
        val store = Engine.store(this)
        val step = t.step(store.items.value, loc.latitude, loc.longitude, loc.accuracy, lastFixAt)
        if (step.observations.isNotEmpty()) {
            val app = applicationContext
            Engine.scope.launch { for ((id, inside) in step.observations) Engine.observe(app, id, inside, source = "GPS מהיר") }
        }
        if (step.stop) {
            EventLog.log(this, "GPS מהיר: נעצר. " + when {
                step.nearestEdgeM == null -> "אין תזכורת שמחכה בקרבת מקום"
                else -> "לא מתקרבים (${step.nearestEdgeM.toInt()} מ' מהאזור)"
            })
            stopSelf()
            return
        }
        step.nearestEdgeM?.let { request(GeoMath.intervalMsForDistance(it)) }
    }

    override fun onDestroy() {
        handler.removeCallbacks(watchdog)
        client.removeLocationUpdates(callback)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "ApproachService"

        fun start(context: Context) {
            // בלי הרשאת רקע אנדרואיד 14+ זורק SecurityException; עדיף לא לנסות בכלל
            if (!GeofenceManager.hasPermissions(context)) {
                EventLog.log(context, "GPS מהיר: לא הופעל, חסרה הרשאת מיקום 'תמיד'")
                return
            }
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, ApproachService::class.java))
            }.onFailure {
                EventLog.log(context, "GPS מהיר: לא הופעל (${it.javaClass.simpleName})")
                // לא אמור לקרות (אירוע Geofence הוא חריג מותר), אבל אם יצרן חוסם,
                // ה-Geofence הרגיל עדיין יתריע, רק לאט יותר.
                Log.w(TAG, "could not start approach service", it)
            }
        }
    }
}
