package com.ghosttunes.mobile.data.spotify

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Web player (pathfinder) answers, trimmed but real-shaped → profile, playlists, songs. */
class SpotifyPathfinderTest {
    private fun j(s: String) = Json.parseToJsonElement(s)

    @Test fun profile() {
        val p = SpotifyPathfinder.profile(j("""{"data":{"me":{"profile":{"avatar":{"sources":[{"url":"https://i.scdn.co/a.jpg","width":64}]},"name":"Papa","username":"papa24"}}}}"""))
        assertEquals(SpotifyAccountInfo("Papa", "https://i.scdn.co/a.jpg"), p)
    }

    @Test fun `library playlists inside folders, liked songs and artists left out`() {
        val lib = j("""{"data":{"me":{"libraryV3":{"__typename":"LibraryPage","totalCount":4,"items":[
          {"item":{"_uri":"spotify:collection:tracks","data":{"__typename":"PseudoPlaylist","name":"Liked Songs","count":120}}},
          {"item":{"_uri":"spotify:playlist:abc","data":{"__typename":"Playlist","uri":"spotify:playlist:abc","name":"Gym",
             "images":{"items":[{"sources":[{"url":"https://mosaic.scdn.co/640/x","width":640}]}]},
             "ownerV2":{"data":{"__typename":"User","name":"Papa","avatar":null}}}}},
          {"item":{"_uri":"spotify:user:x:folder:1","data":{"__typename":"Folder","name":"Vibes","items":[
             {"item":{"data":{"__typename":"Playlist","uri":"spotify:playlist:def","name":"Afro","images":{"items":[]}}}}]}}},
          {"item":{"data":{"__typename":"Artist","uri":"spotify:artist:zz","profile":{"name":"Rema"}}}}
        ]}}}}""")
        val p = SpotifyPathfinder.playlists(lib)
        assertEquals(listOf("abc" to "Gym", "def" to "Afro"), p.map { it.id to it.title })
        assertEquals("https://mosaic.scdn.co/640/x", p[0].thumbnail)
        assertEquals("Playlist · Papa", p[0].subtitle)
        assertEquals(4L, SpotifyPathfinder.total(lib))
    }

    @Test fun `playlist songs, unavailable and episodes skipped`() {
        val pl = j("""{"data":{"playlistV2":{"__typename":"Playlist","name":"Top","content":{"totalCount":3,"items":[
          {"itemV2":{"__typename":"TrackResponseWrapper","data":{"__typename":"Track","uri":"spotify:track:1","name":"Essence",
             "trackDuration":{"totalMilliseconds":248000},
             "artists":{"items":[{"uri":"spotify:artist:a","profile":{"name":"Wizkid"}},{"uri":"spotify:artist:b","profile":{"name":"Tems"}}]},
             "albumOfTrack":{"__typename":"Album","name":"Made in Lagos","artists":{"items":[{"profile":{"name":"Wizkid"}}]}}}}},
          {"itemV2":{"data":{"__typename":"RestrictedContent"}}},
          {"itemV2":{"data":{"__typename":"Episode","uri":"spotify:episode:9","name":"Podcast"}}}
        ]}}}}""")
        val t = SpotifyPathfinder.tracks(pl)
        assertEquals(1, t.size)
        assertEquals(Triple("Essence", "Wizkid, Tems", 248), Triple(t[0].title, t[0].artist, t[0].durationSeconds))
        assertEquals(3L, SpotifyPathfinder.total(pl))
    }

    @Test fun `liked songs page`() {
        val liked = j("""{"data":{"me":{"library":{"tracks":{"__typename":"UserLibraryTrackPage","totalCount":2,"items":[
          {"addedAt":{"isoString":"2025"},"track":{"_uri":"spotify:track:1","data":{"__typename":"Track","name":"Calm Down",
             "duration":{"totalMilliseconds":239000},"artists":{"items":[{"profile":{"name":"Rema"}}]},"albumOfTrack":{"name":"Rave"}}}}
        ]}}}}}""")
        val t = SpotifyPathfinder.tracks(liked)
        assertEquals(listOf(Triple("Calm Down", "Rema", 239)), t.map { Triple(it.title, it.artist, it.durationSeconds) })
    }

    @Test fun errors() {
        assertEquals("PersistedQueryNotFound", SpotifyPathfinder.errors(j("""{"errors":[{"message":"PersistedQueryNotFound"}]}""")))
        assertNull(SpotifyPathfinder.errors(j("""{"data":{}}""")))
    }

    @Test fun `home shelves of playlists, podcasts skipped`() {
        val home = j("""{"data":{"home":{"sectionContainer":{"sections":{"items":[
          {"data":{"__typename":"HomeGenericSectionData","title":{"text":"Popular radio"}},"sectionItems":{"items":[
            {"content":{"data":{"__typename":"Playlist","uri":"spotify:playlist:r1","name":"Drake Radio","description":"Drake, Kendrick Lamar &amp; <a href=\"x\">Chris Brown</a>","images":{"items":[{"sources":[{"url":"https://i.scdn.co/r1"}]}]}}}}]}},
          {"data":{"title":{"text":"Podcasts"}},"sectionItems":{"items":[{"content":{"data":{"__typename":"Podcast","uri":"spotify:show:1","name":"Show"}}}]}}
        ]}}}}}""")
        val s = SpotifyPathfinder.homeSections(home)
        assertEquals(listOf("Popular radio"), s.map { it.first })
        assertEquals(SpotifyPlaylist("r1", "Drake Radio", "Drake, Kendrick Lamar & Chris Brown", "https://i.scdn.co/r1"), s[0].second.single())
    }
}
