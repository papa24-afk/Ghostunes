package com.ghosttunes.mobile.data.repo

import com.ghosttunes.mobile.data.model.Track
import java.util.Calendar
import java.util.TimeZone

/** One play from your history. */
data class Play(val track: Track, val at: Long)

/** Your listening, Spotify-style: totals, top songs and artists, your week, when you listen, streak. */
data class ListeningStats(
    val plays: Int,
    val minutes: Int,
    val artists: Int,
    val topSongs: List<Pair<Track, Int>>,
    val topArtists: List<Pair<String, Int>>,
    /** Plays on each of the last 7 days, oldest first, with the day's short name. */
    val week: List<Pair<String, Int>>,
    /** Share of plays by time of day: Morning, Afternoon, Evening, Night. */
    val dayParts: List<Pair<String, Int>>,
    /** Days in a row (up to today or yesterday) you listened. */
    val streakDays: Int,
) {
    companion object {
        /** Each play counts as the song's length (capped at 10 min; 3 min when unknown). */
        private fun minutesOf(t: Track) = (if (t.durationSeconds > 0) t.durationSeconds.coerceAtMost(600) else 180) / 60.0

        private fun mainArtist(t: Track) = t.artist.split(",", " & ", " x ", " feat", " ft.").first().trim()

        fun compute(all: List<Play>, since: Long, now: Long, zone: TimeZone = TimeZone.getDefault()): ListeningStats {
            val plays = all.filter { it.at in since..now }
            val songs = plays.groupBy { it.track.id }.map { (_, p) -> p.first().track to p.size }.sortedByDescending { it.second }
            val artists = plays.groupBy { mainArtist(it.track).lowercase() }
                .filterKeys { it.isNotBlank() && it != "unknown artist" }
                .map { (_, p) -> mainArtist(p.first().track) to p.size }.sortedByDescending { it.second }

            val cal = Calendar.getInstance(zone)
            fun dayStart(t: Long): Long {
                cal.timeInMillis = t
                cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
                return cal.timeInMillis
            }
            val today = dayStart(now)
            val dayMs = 24 * 3600_000L
            val names = arrayOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")
            val week = (6 downTo 0).map { back ->
                val start = dayStart(today - back * dayMs + 3600_000L) // (an hour in: safe across clock changes)
                val end = start + dayMs
                cal.timeInMillis = start
                names[cal.get(Calendar.DAY_OF_WEEK) - 1] to all.count { it.at in start until end }
            }

            val parts = listOf("Morning" to 5..11, "Afternoon" to 12..16, "Evening" to 17..21)
            val dayParts = (parts.map { it.first } + "Night").map { name ->
                name to plays.count { p ->
                    cal.timeInMillis = p.at
                    val h = cal.get(Calendar.HOUR_OF_DAY)
                    val part = parts.firstOrNull { h in it.second }?.first ?: "Night"
                    part == name
                }
            }

            // Streak: consecutive days with a play, ending today (or yesterday, if nothing yet today).
            val days = all.map { dayStart(it.at) }.toSet()
            var day = if (today in days) today else today - dayMs
            var streak = 0
            while (dayStart(day + 3600_000L) in days) { streak++; day = dayStart(day - dayMs + 3600_000L) }

            return ListeningStats(
                plays = plays.size,
                minutes = plays.sumOf { minutesOf(it.track) }.toInt(),
                artists = artists.size,
                topSongs = songs.take(10),
                topArtists = artists.take(10),
                week = week,
                dayParts = dayParts,
                streakDays = streak,
            )
        }
    }
}
