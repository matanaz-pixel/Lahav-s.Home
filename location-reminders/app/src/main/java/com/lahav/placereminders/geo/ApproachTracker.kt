package com.lahav.placereminders.geo

import com.lahav.placereminders.data.Reminder

/**
 * ההחלטות של שירות ההתקרבות, בלי תלות באנדרואיד, כדי שאפשר לבדוק אותן בבדיקות יחידה.
 *
 * מדיניות עצירה (כדי שהשירות לא ירוקן סוללה):
 * - אין אף תזכורת מהירה שמחכה לכניסה בטווח הטבעת הגדולה ⇒ עוצרים.
 * - לא התקרבנו ב-[PROGRESS_M] מטרים במשך [STALL_MS] ⇒ עוצרים (יושבים בבית ליד הסופר).
 * - [MAX_RUN_MS] בסך הכול ⇒ עוצרים. ה-Geofence הרגיל נשאר כגיבוי בכל מקרה.
 */
class ApproachTracker(private val startedAt: Long) {
    private var bestDistance = Double.MAX_VALUE
    private var bestAt = startedAt

    data class Step(
        /** תצפיות בפנים/בחוץ להעביר ל-Engine. */
        val observations: List<Pair<String, Boolean>>,
        /** מרחק הקצה הקרוב ביותר מתזכורת שמחכה לכניסה, או null אם אין. */
        val nearestEdgeM: Double?,
        val stop: Boolean,
    )

    fun step(reminders: List<Reminder>, lat: Double, lng: Double, accuracyM: Float, now: Long): Step {
        val observations = mutableListOf<Pair<String, Boolean>>()
        var nearestEdge: Double? = null
        for (r in reminders) {
            if (!r.enabled) continue
            val d = GeoMath.distanceM(lat, lng, r.lat, r.lng)
            if (d > GeoMath.MAX_APPROACH_RADIUS_M + 500) continue
            GeoMath.classify(d, accuracyM, r.radiusM)?.let { inside ->
                if (inside != r.inside) observations += r.id to inside
            }
            val stillWaiting = r.usesFastMode && !r.inside && observations.none { it.first == r.id && it.second }
            if (stillWaiting) {
                val edge = (d - r.radiusM).coerceAtLeast(0.0)
                nearestEdge = minOf(nearestEdge ?: edge, edge)
            }
        }

        nearestEdge?.let {
            if (it < bestDistance - PROGRESS_M) {
                bestDistance = it
                bestAt = now
            }
        }
        val stop = nearestEdge == null ||
            now - bestAt > STALL_MS ||
            now - startedAt > MAX_RUN_MS
        return Step(observations, nearestEdge, stop)
    }

    companion object {
        const val PROGRESS_M = 100.0
        const val STALL_MS = 6 * 60_000L
        const val MAX_RUN_MS = 45 * 60_000L
    }
}
