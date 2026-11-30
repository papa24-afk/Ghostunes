package com.ghosttunes.mobile.data.spotify

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpotifySourceTest {
    @Test fun `track becomes title, all artists and length`() {
        val s = spotifyTrackSource(Json.parseToJsonElement("""{"type":"track","name":"Essence","duration_ms":248000,"artists":[{"name":"Wizkid"},{"name":"Tems"}],"is_local":false}"""))
        assertEquals("Essence", s!!.title)
        assertEquals("Wizkid, Tems", s.artist)
        assertEquals(248, s.durationSeconds)
    }

    @Test fun `episodes, local files and removed tracks are skipped`() {
        assertNull(spotifyTrackSource(Json.parseToJsonElement("""{"type":"episode","name":"Podcast"}""")))
        assertNull(spotifyTrackSource(Json.parseToJsonElement("""{"type":"track","name":"My file","is_local":true}""")))
        assertNull(spotifyTrackSource(null))
    }
}
