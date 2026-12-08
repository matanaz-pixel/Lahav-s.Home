package com.lahav.placereminders.data

import org.json.JSONArray
import org.json.JSONObject

enum class Trigger { ENTER, EXIT, BOTH;
    val onEnter get() = this != EXIT
    val onExit get() = this != ENTER
}

data class Reminder(
    val id: String,
    val title: String,
    val note: String = "",
    val placeName: String = "",
    val lat: Double,
    val lng: Double,
    val radiusM: Int = DEFAULT_RADIUS_M,
    val trigger: Trigger = Trigger.ENTER,
    val enabled: Boolean = true,
    val repeating: Boolean = false,
    /** מצב מהיר: טבעת התקרבות + GPS צפוף. רלוונטי רק להתראת כניסה. */
    val fastMode: Boolean = true,
    /** האם המכשיר בתוך הרדיוס לפי התצפית האחרונה. מונע התראות כפולות ומאפשר "חוזרת". */
    val inside: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
) {
    /** מצב מהיר פעיל בפועל: מוגדר, ויש התראת כניסה שאפשר להקדים. */
    val usesFastMode get() = fastMode && trigger.onEnter

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("title", title).put("note", note).put("placeName", placeName)
        .put("lat", lat).put("lng", lng).put("radiusM", radiusM).put("trigger", trigger.name)
        .put("enabled", enabled).put("repeating", repeating).put("fastMode", fastMode)
        .put("inside", inside).put("createdAt", createdAt)

    companion object {
        const val MIN_RADIUS_M = 100
        const val MAX_RADIUS_M = 1000
        const val DEFAULT_RADIUS_M = 200

        /** אנדרואיד מגביל ל-100 geofences לאפליקציה; תזכורת במצב מהיר צורכת עד 3. */
        const val MAX_ACTIVE = 30

        fun clampRadius(r: Int) = r.coerceIn(MIN_RADIUS_M, MAX_RADIUS_M)

        fun fromJson(o: JSONObject) = Reminder(
            id = o.getString("id"),
            title = o.getString("title"),
            note = o.optString("note"),
            placeName = o.optString("placeName"),
            lat = o.getDouble("lat"),
            lng = o.getDouble("lng"),
            radiusM = clampRadius(o.optInt("radiusM", DEFAULT_RADIUS_M)),
            trigger = runCatching { Trigger.valueOf(o.optString("trigger")) }.getOrDefault(Trigger.ENTER),
            enabled = o.optBoolean("enabled", true),
            repeating = o.optBoolean("repeating", false),
            fastMode = o.optBoolean("fastMode", true),
            inside = o.optBoolean("inside", false),
            createdAt = o.optLong("createdAt", 0L),
        )

        fun listToJson(list: List<Reminder>): String =
            JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()

        /** קובץ פגום לא מפיל את האפליקציה: מדלגים על רשומות לא תקינות. */
        fun listFromJson(text: String): List<Reminder> {
            val arr = runCatching { JSONArray(text) }.getOrNull() ?: return emptyList()
            return (0 until arr.length()).mapNotNull { i ->
                runCatching { fromJson(arr.getJSONObject(i)) }.getOrNull()
            }
        }
    }
}

/** מה קרה כתוצאה מתצפית מיקום. */
enum class Fire { ENTER, EXIT }

object ReminderLogic {
    /**
     * מכונת מצבים יחידה לכל מקורות המיקום (Geofence וגם שירות ההתקרבות),
     * כך שאותה כניסה לא תקפיץ שתי התראות.
     *
     * @return התזכורת המעודכנת, ואיזו התראה להקפיץ (אם בכלל).
     */
    fun observe(r: Reminder, nowInside: Boolean): Pair<Reminder, Fire?> {
        if (!r.enabled || nowInside == r.inside) return r to null
        val fire = when {
            nowInside && r.trigger.onEnter -> Fire.ENTER
            !nowInside && r.trigger.onExit -> Fire.EXIT
            else -> null
        }
        val disable = fire != null && !r.repeating
        return r.copy(inside = nowInside, enabled = r.enabled && !disable) to fire
    }
}
