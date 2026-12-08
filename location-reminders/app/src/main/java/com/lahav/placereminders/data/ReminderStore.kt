package com.lahav.placereminders.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * אחסון מקומי בקובץ JSON. עשרות רשומות לכל היותר, אז אין צורך ב-Room.
 * כל הקריאות (UI, Receivers, Service) רצות באותו תהליך ועוברות דרך נעילה אחת.
 */
class ReminderStore(context: Context) {
    private val file = File(context.filesDir, "reminders.json")
    private val lock = Any()
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<Reminder>> = _items

    private fun load(): List<Reminder> =
        if (file.exists()) Reminder.listFromJson(file.readText()) else emptyList()

    fun get(id: String): Reminder? = _items.value.firstOrNull { it.id == id }

    /** עדכון אטומי: הפונקציה מקבלת את הרשימה הנוכחית ומחזירה חדשה. */
    fun update(transform: (List<Reminder>) -> List<Reminder>): List<Reminder> = synchronized(lock) {
        val next = transform(_items.value)
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(Reminder.listToJson(next))
        // כתיבה לקובץ זמני והחלפה, כדי שקריסה באמצע לא תשאיר קובץ שבור
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        _items.value = next
        next
    }

    fun upsert(r: Reminder) = update { list ->
        if (list.any { it.id == r.id }) list.map { if (it.id == r.id) r else it } else list + r
    }

    fun delete(id: String) = update { list -> list.filterNot { it.id == id } }

    fun activeCount() = _items.value.count { it.enabled }
}
