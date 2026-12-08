package com.lahav.placereminders

import com.lahav.placereminders.data.Fire
import com.lahav.placereminders.data.PlaceSearch
import com.lahav.placereminders.data.Reminder
import com.lahav.placereminders.data.ReminderLogic
import com.lahav.placereminders.data.Trigger
import com.lahav.placereminders.geo.ApproachTracker
import com.lahav.placereminders.geo.GeoMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReminderLogicTest {
    private val base = Reminder(id = "a", title = "חלב", lat = 32.0, lng = 34.8)

    @Test fun enterFiresOnceAndDisablesOneShot() {
        val (r1, f1) = ReminderLogic.observe(base, nowInside = true)
        assertEquals(Fire.ENTER, f1)
        assertFalse(r1.enabled)
        assertTrue(r1.inside)
        // אותה כניסה ממקור שני (Geofence אחרי השירות) לא מקפיצה שוב
        assertNull(ReminderLogic.observe(r1, nowInside = true).second)
    }

    @Test fun duplicateEnterFromSecondSourceIsIgnored() {
        val rep = base.copy(repeating = true)
        val (r1, f1) = ReminderLogic.observe(rep, true)
        assertEquals(Fire.ENTER, f1)
        assertNull(ReminderLogic.observe(r1, true).second)
    }

    @Test fun repeatingRearmsAfterExit() {
        val rep = base.copy(repeating = true)
        val (r1, _) = ReminderLogic.observe(rep, true)
        val (r2, f2) = ReminderLogic.observe(r1, false)
        assertNull(f2) // טריגר כניסה בלבד, יציאה לא מתריעה
        assertTrue(r2.enabled)
        assertEquals(Fire.ENTER, ReminderLogic.observe(r2, true).second)
    }

    @Test fun exitTrigger() {
        val r = base.copy(trigger = Trigger.EXIT, inside = true)
        val (r1, f) = ReminderLogic.observe(r, false)
        assertEquals(Fire.EXIT, f)
        assertFalse(r1.enabled)
        // כניסה לא מתריעה בתזכורת יציאה
        assertNull(ReminderLogic.observe(base.copy(trigger = Trigger.EXIT), true).second)
    }

    @Test fun bothTriggersFireOnRepeating() {
        val r = base.copy(trigger = Trigger.BOTH, repeating = true)
        val (r1, f1) = ReminderLogic.observe(r, true)
        val (_, f2) = ReminderLogic.observe(r1, false)
        assertEquals(Fire.ENTER, f1)
        assertEquals(Fire.EXIT, f2)
    }

    @Test fun disabledNeverFires() {
        assertNull(ReminderLogic.observe(base.copy(enabled = false), true).second)
    }

    @Test fun fastModeOnlyForEnter() {
        assertTrue(base.usesFastMode)
        assertFalse(base.copy(trigger = Trigger.EXIT).usesFastMode)
        assertFalse(base.copy(fastMode = false).usesFastMode)
    }
}

class StorageTest {
    @Test fun jsonRoundTrip() {
        val list = listOf(
            Reminder(id = "1", title = "לקנות לחם", note = "ופיתות", placeName = "הסופר", lat = 31.77, lng = 35.21,
                radiusM = 250, trigger = Trigger.BOTH, repeating = true, fastMode = false, inside = true, createdAt = 5),
        )
        assertEquals(list, Reminder.listFromJson(Reminder.listToJson(list)))
    }

    @Test fun corruptFileDoesNotCrash() {
        assertEquals(emptyList<Reminder>(), Reminder.listFromJson("not json"))
        val partial = """[{"id":"1","title":"x","lat":1.0,"lng":2.0},{"broken":true}]"""
        assertEquals(1, Reminder.listFromJson(partial).size)
    }

    @Test fun radiusClamped() {
        assertEquals(100, Reminder.clampRadius(10))
        assertEquals(1000, Reminder.clampRadius(5000))
        val r = Reminder.listFromJson("""[{"id":"1","title":"x","lat":1.0,"lng":2.0,"radiusM":20}]""").single()
        assertEquals(100, r.radiusM)
    }
}

class GeoMathTest {
    @Test fun distanceTelAvivJerusalem() {
        val d = GeoMath.distanceM(32.0853, 34.7818, 31.7683, 35.2137)
        assertTrue("got $d", d in 52_000.0..55_000.0)
    }

    @Test fun approachRings() {
        assertEquals(listOf(3000, 800), GeoMath.approachRadii(200))
        assertEquals(listOf(3000), GeoMath.approachRadii(500)) // 800 < 2*500
        assertEquals(3, GeoMath.geofenceCost(200, fast = true))
        assertEquals(1, GeoMath.geofenceCost(200, fast = false))
        // המגבלה מבטיחה שלעולם לא נעבור 100 geofences של אנדרואיד
        assertTrue(Reminder.MAX_ACTIVE * GeoMath.geofenceCost(100, true) <= 100)
    }

    @Test fun adaptiveInterval() {
        assertEquals(15_000L, GeoMath.intervalMsForDistance(2500.0))
        assertEquals(5_000L, GeoMath.intervalMsForDistance(800.0))
        assertEquals(2_000L, GeoMath.intervalMsForDistance(100.0))
    }

    @Test fun classifyWithAccuracyAndHysteresis() {
        assertEquals(true, GeoMath.classify(150.0, 20f, 200))
        assertNull(GeoMath.classify(150.0, 400f, 200)) // דיוק גרוע: לא מכריעים
        assertNull(GeoMath.classify(230.0, 20f, 200)) // בתוך אזור ההיסטרזיס
        assertEquals(false, GeoMath.classify(260.0, 20f, 200))
    }
}

class ApproachTrackerTest {
    private val target = Reminder(id = "s", title = "סופר", lat = 32.0, lng = 34.8, radiusM = 150)
    // ~111 מ' לכל 0.001 מעלות רוחב
    private fun at(metersNorth: Double) = 32.0 + metersNorth / 111_195.0

    @Test fun firesWhenCrossingRadius() {
        val t = ApproachTracker(0)
        val s1 = t.step(listOf(target), at(1000.0), 34.8, 10f, 0)
        assertTrue(s1.observations.isEmpty())
        assertFalse(s1.stop)
        val s2 = t.step(listOf(target), at(100.0), 34.8, 10f, 60_000)
        assertEquals(listOf("s" to true), s2.observations)
        // אחרי הכניסה אין יותר למה לחכות: השירות נעצר
        assertTrue(s2.stop)
    }

    @Test fun stopsWhenNotApproaching() {
        val t = ApproachTracker(0)
        t.step(listOf(target), at(1500.0), 34.8, 10f, 0)
        val s = t.step(listOf(target), at(1480.0), 34.8, 10f, ApproachTracker.STALL_MS + 1)
        assertTrue(s.stop)
    }

    @Test fun stopsWhenFarFromEverything() {
        val s = ApproachTracker(0).step(listOf(target), at(10_000.0), 34.8, 10f, 0)
        assertTrue(s.stop)
    }

    @Test fun ignoresNonFastReminders() {
        val s = ApproachTracker(0).step(listOf(target.copy(fastMode = false)), at(1000.0), 34.8, 10f, 0)
        assertTrue(s.stop)
    }

    @Test fun maxRunTime() {
        val t = ApproachTracker(0)
        var now = 0L
        var d = 2900.0
        var s: ApproachTracker.Step
        do {
            s = t.step(listOf(target), at(d), 34.8, 10f, now)
            now += 60_000; d -= 30 // מתקדמים לאט מאוד: 30 מ' בדקה
        } while (!s.stop && now < 2 * ApproachTracker.MAX_RUN_MS)
        assertTrue(now <= ApproachTracker.MAX_RUN_MS + 120_000)
    }
}

class PlaceSearchTest {
    @Test fun parsesNominatim() {
        val json = """[{"lat":"32.0853","lon":"34.7818","display_name":"תל אביב-יפו, מחוז תל אביב, ישראל"},{"lat":"bad"}]"""
        val places = PlaceSearch.parse(json)
        assertEquals(1, places.size)
        assertEquals(32.0853, places[0].lat, 1e-9)
        assertTrue(places[0].name.startsWith("תל אביב"))
    }

    @Test fun garbageIsEmpty() {
        assertEquals(0, PlaceSearch.parse("<html>").size)
    }
}
