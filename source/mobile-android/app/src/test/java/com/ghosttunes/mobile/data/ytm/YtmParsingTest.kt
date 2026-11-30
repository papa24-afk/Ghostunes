package com.ghosttunes.mobile.data.ytm

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Signed-in YouTube Music responses (trimmed, real-shaped) → playlists, songs, paging, account. */
class YtmParsingTest {
    private fun artist(name: String) = """{"text":"$name","navigationEndpoint":{"browseEndpoint":{"browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_ARTIST"}}}}}"""
    private fun album(name: String) = """{"text":"$name","navigationEndpoint":{"browseEndpoint":{"browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_ALBUM"}}}}}"""

    @Test fun `library playlists, albums ignored`() {
        val json = Json.parseToJsonElement("""{"contents":{"gridRenderer":{"items":[
          {"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"Liked Music"}]},"subtitle":{"runs":[{"text":"Auto playlist"}]},"navigationEndpoint":{"browseEndpoint":{"browseId":"VLLM"}},"thumbnailRenderer":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"a"},{"url":"big"}]}}}}},
          {"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"rap"}]},"navigationEndpoint":{"browseEndpoint":{"browseId":"VLPL123"}}}},
          {"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"An album"}]},"navigationEndpoint":{"browseEndpoint":{"browseId":"MPREb_x"}}}}
        ]}}}""")
        val p = parsePlaylists(json)
        assertEquals(listOf("LM" to "Liked Music", "PL123" to "rap"), p.map { it.id to it.title })
        assertEquals("big", p[0].thumbnail)
    }

    @Test fun `playlist songs with artists, album, duration and paging`() {
        val json = Json.parseToJsonElement("""{"contents":{"musicPlaylistShelfRenderer":{"contents":[
          {"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"abcdefghijk"},
            "flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"WNBA"}]}}},
                           {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[${artist("Drake")},{"text":" & "},${artist("PARTYNEXTDOOR")},{"text":" • "},${album("Some Sexy Songs 4 U")}]}}}],
            "fixedColumns":[{"musicResponsiveListItemFixedColumnRenderer":{"text":{"runs":[{"text":"2:58"}]}}}]}},
          {"musicResponsiveListItemRenderer":{"overlay":{"a":{"watchEndpoint":{"videoId":"zyxwvutsrqp"}}},
            "flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Essence"}]}}},{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Wizkid"}]}}}]}}
        ],"continuations":[{"nextContinuationData":{"continuation":"TOKEN1"}}]}}}""")
        val t = parseTracks(json)
        assertEquals(2, t.size)
        assertEquals(listOf("abcdefghijk", "WNBA", "Drake, PARTYNEXTDOOR", "Some Sexy Songs 4 U"), listOf(t[0].id, t[0].title, t[0].artist, t[0].album))
        assertEquals(178, t[0].durationSeconds)
        assertEquals("zyxwvutsrqp" to "Wizkid", t[1].id to t[1].artist)
        assertEquals("TOKEN1", parseContinuation(json))
        assertEquals("T2", parseContinuation(Json.parseToJsonElement("""{"x":{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"T2"}}}}}""")))
        assertNull(parseContinuation(Json.parseToJsonElement("""{"x":1}""")))
    }

    @Test fun `account name and photo`() {
        val a = parseAccount(Json.parseToJsonElement("""{"actions":[{"popup":{"header":{"activeAccountHeaderRenderer":{"accountName":{"runs":[{"text":"Papa"}]},"accountPhoto":{"thumbnails":[{"url":"p1"},{"url":"p2"}]}}}}}]}"""))
        assertEquals(YtmAccountInfo("Papa", "p2"), a)
    }

    @Test fun `signed request headers`() {
        val h = YtmClient.signedHeaders(YtmSession("a=1; SAPISID=secret123; b=2", "V", "", "1"), 1_700_000_000)
        assertTrue(h["Authorization"]!!.matches(Regex("""SAPISIDHASH 1700000000_[0-9a-f]{40}""")))
        assertEquals("1", h["X-Goog-AuthUser"])
        assertEquals("secret123", YtmClient.sapisid("x=1; __Secure-3PAPISID=secret123"))
        assertEquals(null, YtmClient.onBehalfOf("abc||"))
        assertEquals("brand", YtmClient.onBehalfOf("brand||user"))
    }

    @Test fun `home shelves with songs, playlists, albums and artists`() {
        val json = Json.parseToJsonElement("""{"contents":{"s":[
          {"musicCarouselShelfRenderer":{"header":{"musicCarouselShelfBasicHeaderRenderer":{"title":{"runs":[{"text":"Quick picks"}]}}},"contents":[
            {"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"abcdefghijk"},"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Essence"}]}}},{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Wizkid"}]}}}]}}]}},
          {"musicCarouselShelfRenderer":{"header":{"musicCarouselShelfBasicHeaderRenderer":{"title":{"runs":[{"text":"Mixed for you"}]}}},"contents":[
            {"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"My Supermix"}]},"navigationEndpoint":{"browseEndpoint":{"browseId":"VLRDTMAK5uy_x"}}}},
            {"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"Made in Lagos"}]},"navigationEndpoint":{"browseEndpoint":{"browseId":"MPREb_abc"}}}},
            {"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"Rema"}]},"navigationEndpoint":{"browseEndpoint":{"browseId":"UCxyz"}}}}]}}
        ]}}""")
        val secs = parseHome(json)
        assertEquals(listOf("Quick picks" to listOf("song:abcdefghijk"), "Mixed for you" to listOf("playlist:RDTMAK5uy_x", "album:MPREb_abc", "artist:UCxyz")),
            secs.map { s -> s.title to s.items.map { "${it.kind}:${it.id}" } })
        assertEquals("Wizkid", secs[0].items[0].track!!.artist)
    }

    @Test fun `album songs get the album's artist, title and cover (rows don't list the artist)`() {
        val json = Json.parseToJsonElement("""{"header":{"musicResponsiveHeaderRenderer":{"title":{"runs":[{"text":"Graduation"}]},
            "straplineTextOne":{"runs":[${artist("Kanye West")}]},"subtitle":{"runs":[{"text":"Album"},{"text":" • "},{"text":"2007"}]},
            "thumbnail":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"small"},{"url":"https://yt3.googleusercontent.com/cover"}]}}}}},
          "contents":{"musicShelfRenderer":{"contents":[
            {"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"abcdefghijk"},
              "flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Good Morning"}]}}},{"musicResponsiveListItemFlexColumnRenderer":{"text":{}}},{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"162M plays"}]}}}],
              "fixedColumns":[{"musicResponsiveListItemFixedColumnRenderer":{"text":{"runs":[{"text":"3:15"}]}}}]}}]}}}""")
        val header = parseAlbumHeader(json)
        assertEquals(YtmAlbumHeader("Graduation", "Kanye West", "https://yt3.googleusercontent.com/cover"), header)
        val t = withAlbumHeader(parseTracks(json), header).single()
        assertEquals(listOf("Good Morning", "Kanye West", "Graduation", "https://yt3.googleusercontent.com/cover"), listOf(t.title, t.artist, t.album, t.thumbnail))
        assertEquals(195, t.durationSeconds)
    }

    @Test fun `home rows keep their More link, and a More page lists all its items`() {
        val home = Json.parseToJsonElement("""{"s":[{"musicCarouselShelfRenderer":{
            "header":{"musicCarouselShelfBasicHeaderRenderer":{"title":{"runs":[{"text":"Listen again"}]},
              "moreContentButton":{"buttonRenderer":{"navigationEndpoint":{"browseEndpoint":{"browseId":"FEmusic_listen_again","params":"P1"}}}}}},
            "contents":[{"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"Essence"}]},"subtitle":{"runs":[{"text":"Song • Wizkid"}]},"navigationEndpoint":{"watchEndpoint":{"videoId":"abcdefghijk"}}}}]}}]}""")
        val sec = parseHome(home).single()
        assertEquals(Triple("Listen again", "FEmusic_listen_again", "P1"), Triple(sec.title, sec.moreId, sec.moreParams))
        val more = Json.parseToJsonElement("""{"grid":{"items":[
            {"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"Essence"}]},"subtitle":{"runs":[{"text":"Song • Wizkid"}]},"navigationEndpoint":{"watchEndpoint":{"videoId":"abcdefghijk"}}}},
            {"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"Calm Down"}]},"subtitle":{"runs":[{"text":"Song • Rema"}]},"navigationEndpoint":{"watchEndpoint":{"videoId":"bbbbbbbbbbb"}}}},
            {"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"Made in Lagos"}]},"navigationEndpoint":{"browseEndpoint":{"browseId":"MPREb_x"}}}}
        ]}}""")
        assertEquals(listOf("song:abcdefghijk", "song:bbbbbbbbbbb", "album:MPREb_x"), parseItems(more).map { "${it.kind}:${it.id}" })
    }
}
