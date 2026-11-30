package com.ghosttunes.mobile.data.direct

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Song → its official music video (not the cover-only art track), from YouTube Music's video search. */
class MusicVideoTest {
    private fun item(id: String, title: String, sub: String, type: String) =
        """{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"$id"},"overlay":{"x":{"watchEndpoint":{"videoId":"$id","watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"$type"}}}}},
           "flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$title"}]}}},{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$sub"}]}}}]}}"""

    private val search = Json.parseToJsonElement("""{"contents":{"a":[
        ${item("nAuiHB6azV0", "The Weeknd, Madonna, Playboi Carti - Popular (Lyrics)", "7clouds • 16M views", "MUSIC_VIDEO_TYPE_UGC")},
        ${item("JXRN_LkCa_o", "Loyal (feat. Lil Wayne & Tyga)", "Chris Brown • 1.6B views • 4:31", "MUSIC_VIDEO_TYPE_OMV")},
        ${item("fYD7YsSRHOY", "RATHER LIE", "The Weeknd & Playboi Carti • 27M views", "MUSIC_VIDEO_TYPE_OMV")}
    ]}}""")

    @Test fun `official video with same title and artist`() {
        val r = MusicVideo.results(search)
        assertEquals(listOf("nAuiHB6azV0", "JXRN_LkCa_o", "fYD7YsSRHOY"), r.map { it.id })
        assertEquals("JXRN_LkCa_o", MusicVideo.pick(r, "Loyal (feat. Lil Wayne & Tyga)", "Chris Brown"))
        assertEquals("fYD7YsSRHOY", MusicVideo.pick(r, "RATHER LIE", "Playboi Carti, The Weeknd"))
    }

    @Test fun `no match means no video swap`() {
        val r = MusicVideo.results(search)
        assertNull(MusicVideo.pick(r, "Popular", "The Weeknd")) // only a lyrics upload
        assertNull(MusicVideo.pick(r, "Loyal", "Drake")) // wrong artist
    }

    @Test fun `lyric videos and visualizers are skipped, official video preferred`() {
        val r = MusicVideo.results(Json.parseToJsonElement("""{"c":[
            ${item("LYRICxxxxxx", "Omo Ope (Lyric Video)", "Asake • 2M views", "MUSIC_VIDEO_TYPE_OMV")},
            ${item("VISUALxxxxx", "Omo Ope (Official Visualizer)", "Asake", "MUSIC_VIDEO_TYPE_OMV")},
            ${item("REALVIDEOxx", "Asake - Omo Ope (feat. Olamide) [Official Video]", "Asake • 30M views", "MUSIC_VIDEO_TYPE_OMV")}
        ]}"""))
        assertEquals("REALVIDEOxx", MusicVideo.pick(r, "Omo Ope (feat. Olamide)", "Asake"))
        assertNull(MusicVideo.pick(r.take(2), "Omo Ope (feat. Olamide)", "Asake"))
    }
}
