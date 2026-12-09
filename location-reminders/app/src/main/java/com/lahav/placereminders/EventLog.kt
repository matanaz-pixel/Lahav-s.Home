package com.lahav.placereminders

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * יומן אירועים מקומי (נשאר בטלפון). מאפשר לראות אחרי נסיעת בדיקה איפה בדיוק השרשרת נשברה:
 * רישום אזורים → אירוע מהמערכת → תצפית → התראה.
 */
object EventLog {
    private const val MAX_LINES = 400
    private val lock = Any()
    private val fmt = SimpleDateFormat("dd/MM HH:mm:ss", Locale.US)

    private fun file(context: Context) = File(context.applicationContext.filesDir, "events.log")

    fun log(context: Context, message: String) {
        Log.i("PlaceReminders", message)
        synchronized(lock) {
            runCatching {
                val f = file(context)
                val lines = if (f.exists()) f.readLines() else emptyList()
                val next = (lines + "${fmt.format(Date())}  $message").takeLast(MAX_LINES)
                f.writeText(next.joinToString("\n"))
            }
        }
    }

    /** השורות האחרונות, החדשה ראשונה. */
    fun recent(context: Context, n: Int = 80): List<String> = synchronized(lock) {
        val f = file(context)
        if (!f.exists()) emptyList() else f.readLines().takeLast(n).reversed()
    }

    fun clear(context: Context) = synchronized(lock) { file(context).delete() }
}
