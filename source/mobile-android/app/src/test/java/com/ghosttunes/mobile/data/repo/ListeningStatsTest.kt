package com.ghosttunes.mobile.data.repo

import com.ghosttunes.mobile.data.model.Track
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class ListeningStatsTest {
    private val zone = TimeZone.getTimeZone("Africa/Accra")
    private fun at(day: Int, hour: Int): Long = Calendar.getInstance(zone).apply {
        clear(); set(2026, Calendar.NOVEMBER, day, hour, 15)
    }.timeInMillis

    private val essence = Track("e", "Essence", "Wizkid, Tems", durationSeconds = 240)
    private val calm = Track("c", "Calm Down", "Rema & Selena Gomez", durationSeconds = 239)
    private val loyal = Track("l", "Loyal", "Chris Brown", durationSeconds = 0) // length unknown: 3 min

    private val plays = listOf(
        Play(essence, at(24, 9)), Play(essence, at(24, 14)), Play(calm, at(24, 20)), // today (Tue 24th)
        Play(essence, at(23, 23)), Play(loyal, at(23, 2)), // yesterday
        Play(calm, at(22, 10)), // Sunday
        Play(loyal, at(19, 18)), // Thursday (streak broken on 20th/21st)
        Play(essence, at(1, 12)), // weeks ago
    )
    private val now = at(24, 22)

    @Test fun `all time totals, top songs and artists`() {
        val s = ListeningStats.compute(plays, 0, now, zone)
        assertEquals(8, s.plays)
        assertEquals(listOf("Essence" to 4, "Calm Down" to 2, "Loyal" to 2), s.topSongs.map { it.first.title to it.second })
        assertEquals(listOf("Wizkid" to 4, "Rema" to 2, "Chris Brown" to 2), s.topArtists)
        assertEquals(3, s.artists)
        assertEquals((4 * 240 + 2 * 239 + 2 * 180) / 60, s.minutes) // 1798 s of plays
    }

    @Test fun `this week only counts recent plays`() {
        val s = ListeningStats.compute(plays, now - 7 * 24 * 3600_000L, now, zone)
        assertEquals(7, s.plays)
    }

    @Test fun `your week, time of day and streak`() {
        val s = ListeningStats.compute(plays, 0, now, zone)
        assertEquals(listOf("Wed" to 0, "Thu" to 1, "Fri" to 0, "Sat" to 0, "Sun" to 1, "Mon" to 2, "Tue" to 3), s.week)
        assertEquals(listOf("Morning" to 2, "Afternoon" to 2, "Evening" to 2, "Night" to 2), s.dayParts)
        assertEquals(3, s.streakDays) // Sun, Mon, Tue
    }
}
