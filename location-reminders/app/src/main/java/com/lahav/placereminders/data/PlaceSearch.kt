package com.lahav.placereminders.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class Place(val name: String, val lat: Double, val lng: Double)

/**
 * חיפוש כתובות ב-Nominatim (OpenStreetMap).
 * מדיניות השימוש שלהם: עד בקשה אחת בשנייה, User-Agent מזהה, ו**אסור השלמה אוטומטית**.
 * לכן החיפוש רץ רק כשלוחצים "חיפוש", לא תוך כדי הקלדה.
 * לשרת נשלח רק טקסט החיפוש. לא המיקום שלך ולא שום מזהה.
 */
object PlaceSearch {
    private const val USER_AGENT = "PlaceReminders-Android/1.0 (personal use)"
    private val mutex = Mutex()
    private var lastCallAt = 0L

    sealed interface Result {
        data class Ok(val places: List<Place>) : Result
        data object NoResults : Result
        data object NetworkError : Result
    }

    suspend fun search(query: String, onlyIsrael: Boolean = true): Result {
        val q = query.trim()
        if (q.length < 2) return Result.NoResults
        return mutex.withLock {
            val wait = 1100 - (System.currentTimeMillis() - lastCallAt)
            if (wait > 0) delay(wait)
            lastCallAt = System.currentTimeMillis()
            withContext(Dispatchers.IO) {
                runCatching {
                    val url = buildString {
                        append("https://nominatim.openstreetmap.org/search?format=jsonv2&limit=6")
                        append("&accept-language=he")
                        if (onlyIsrael) append("&countrycodes=il")
                        append("&q=").append(URLEncoder.encode(q, "UTF-8"))
                    }
                    val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 8000
                        readTimeout = 8000
                        setRequestProperty("User-Agent", USER_AGENT)
                    }
                    try {
                        if (conn.responseCode != 200) return@runCatching Result.NetworkError
                        val places = parse(conn.inputStream.bufferedReader().use { it.readText() })
                        if (places.isEmpty()) Result.NoResults else Result.Ok(places)
                    } finally {
                        conn.disconnect()
                    }
                }.getOrElse { Result.NetworkError }
            }
        }
    }

    fun parse(json: String): List<Place> {
        val arr = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val lat = o.optString("lat").toDoubleOrNull() ?: return@mapNotNull null
            val lng = o.optString("lon").toDoubleOrNull() ?: return@mapNotNull null
            Place(o.optString("display_name").ifBlank { o.optString("name") }, lat, lng)
        }
    }
}
