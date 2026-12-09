package com.lahav.placereminders

import android.app.Application
import android.content.Context
import com.lahav.placereminders.data.Fire
import com.lahav.placereminders.data.Reminder
import com.lahav.placereminders.data.ReminderLogic
import com.lahav.placereminders.data.ReminderStore
import com.lahav.placereminders.geo.GeofenceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifier.createChannels(this)
        // osmdroid: User-Agent מזהה (מדיניות OSM) ומטמון אריחים בתיקייה פרטית של האפליקציה
        org.osmdroid.config.Configuration.getInstance().apply {
            userAgentValue = packageName
            osmdroidBasePath = java.io.File(cacheDir, "osmdroid")
            osmdroidTileCache = java.io.File(cacheDir, "osmdroid/tiles")
        }
    }
}

/** נקודת כניסה אחת לכל מקורות המיקום. */
object Engine {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile private var storeInstance: ReminderStore? = null

    fun store(context: Context): ReminderStore =
        storeInstance ?: synchronized(this) {
            storeInstance ?: ReminderStore(context.applicationContext).also { storeInstance = it }
        }

    /**
     * תצפית "בפנים/בחוץ" לתזכורת. מגיעה מה-Geofence או משירות ההתקרבות.
     * מכונת המצבים מבטיחה שאותה כניסה לא תקפיץ שתי התראות.
     */
    /**
     * ההתראה מוצגת **לפני** רישום ה-geofences מחדש, כדי שלא תחכה לשום IPC.
     * הפונקציה suspend כדי שה-Receiver ימתין לסיום (goAsync) ולא ייהרג באמצע.
     */
    suspend fun observe(context: Context, id: String, inside: Boolean, source: String = "") {
        var fired: Pair<Reminder, Fire>? = null
        var needsResync = false
        store(context).update { list ->
            list.map { r ->
                if (r.id != id) return@map r
                val (next, fire) = ReminderLogic.observe(r, inside)
                if (fire != null) fired = next to fire
                if (r.inside != next.inside || fire != null) {
                    EventLog.log(context, "\"${r.title}\": " + (if (inside) "בתוך האזור" else "מחוץ לאזור") +
                        (if (source.isNotEmpty()) " ($source)" else "") +
                        when { fire != null -> ". מקפיץ התראה"; !r.enabled -> ". התזכורת כבויה"; else -> "" })
                }
                // חד־פעמית שהופעלה: מוחקים את ה-geofence שלה.
                // מצב מהיר שהשתנה בו "בפנים/בחוץ": טבעות ההתקרבות נרשמות רק כשבחוץ.
                if (r.enabled != next.enabled || (r.usesFastMode && r.inside != next.inside)) needsResync = true
                next
            }
        }
        fired?.let { (r, f) -> Notifier.showReminder(context, r, f) }
        if (needsResync) GeofenceManager.sync(context)
    }
}
