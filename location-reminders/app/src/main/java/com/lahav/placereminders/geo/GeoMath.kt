package com.lahav.placereminders.geo

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

object GeoMath {
    private const val EARTH_R = 6_371_000.0

    fun distanceM(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val a = sin(dLat / 2).pow(2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLng / 2).pow(2)
        return 2 * EARTH_R * asin(sqrt(a))
    }

    /**
     * טבעות ההתקרבות שמעירות את שירות ה-GPS.
     * - 3 ק"מ: ה-Geofence ברקע מגיב רק כל ~2 דקות; בנהיגה של 80 קמ"ש זה ~2.7 ק"מ,
     *   אז הטבעת הזו מבטיחה שהשירות יתעורר לפני ההגעה גם בנסיעה מהירה.
     * - 800 מ': אם גרים בתוך 3 ק"מ מהמקום (סופר שכונתי), לעולם לא "נכנסים" לטבעת
     *   הגדולה. הטבעת הקטנה מכסה הליכה ונסיעה בשכונה.
     * טבעת שלא גדולה פי 2 לפחות מהרדיוס הפנימי לא מוסיפה כלום, ולכן מושמטת.
     */
    fun approachRadii(innerRadiusM: Int): List<Int> =
        APPROACH_RADII.filter { it >= innerRadiusM * 2 }

    val APPROACH_RADII = listOf(3000, 800)
    const val MAX_APPROACH_RADIUS_M = 3000

    /** כמה geofences תזכורת צורכת: פנימי + טבעות במצב מהיר. */
    fun geofenceCost(innerRadiusM: Int, fast: Boolean): Int =
        1 + if (fast) approachRadii(innerRadiusM).size else 0

    /** ביציאה מהרדיוס נדרש מרווח נוסף, כדי שרעש GPS על הגבול לא יקפיץ התראות. */
    const val EXIT_HYSTERESIS_M = 50

    /**
     * דגימה אדפטיבית: רחוק = נדיר (חוסך סוללה), קרוב = צפוף (מהירות התראה).
     * הזמן נבחר כך שבנהיגה עירונית (~15 מ'/ש') לא "מדלגים" על רדיוס של 100 מ'.
     */
    fun intervalMsForDistance(distanceToEdgeM: Double): Long = when {
        distanceToEdgeM > 1500 -> 15_000
        distanceToEdgeM > 500 -> 5_000
        else -> 2_000
    }

    /**
     * החלטה אם תצפית GPS נמצאת בפנים, בחוץ, או לא ודאית (null).
     * דיוק גרוע מדי ביחס לרדיוס לא מכריע, כדי לא להתריע בטעות.
     */
    fun classify(distanceM: Double, accuracyM: Float, radiusM: Int): Boolean? {
        val maxAcc = max(35f, min(radiusM / 2f, 150f))
        if (accuracyM > maxAcc) return null
        return when {
            distanceM <= radiusM -> true
            distanceM > radiusM + EXIT_HYSTERESIS_M -> false
            else -> null
        }
    }
}
