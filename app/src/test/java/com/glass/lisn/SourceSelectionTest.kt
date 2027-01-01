package com.glass.lisn

import com.glass.lisn.engine.MusicSubscription
import com.glass.lisn.engine.PlaybackResolver
import com.glass.lisn.engine.SourcePolicy
import com.glass.lisn.engine.SourceProvider
import com.glass.lisn.engine.artworkUrls
import com.glass.lisn.engine.lx.buildMusicInfo
import com.glass.lisn.model.Song
import com.glass.lisn.model.SongOrigin
import com.glass.lisn.model.SourceCaps
import com.glass.lisn.model.SourceHealth
import com.glass.lisn.player.MediaValidation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SourceSelectionTest {
    @Test fun oldCatalogIsFilteredWithoutBlockingImportedEntries() {
        listOf("gd","lx:pack-xinghai","mf:xiaowo","mf:sub-mg","lx:qdy","lx:pack-feichangdao")
            .forEach { assertTrue(SourcePolicy.excluded(it)) }
        assertFalse(SourcePolicy.excluded("mf:sub-wy"))
        assertTrue(SourcePolicy.invalidPin("mf:sub-wy"))
        assertTrue(SourcePolicy.invalidPin("mf:sub-tx"))
        assertFalse(SourcePolicy.invalidPin("lx:pack-xinglan"))
        assertFalse(SourcePolicy.invalidPin("lx:custom-local"))
    }

    @Test fun nativeIdsAndLyricsUseOnlyTheRightPlatform() {
        val wy = SongOrigin("legacy","wy","netease_123456")
        assertEquals("123456", MusicSubscription.platformId(wy))
        assertEquals("123456", buildMusicInfo(wy)["songmid"])
        assertEquals("https://music.163.com/#/song?id=123456",MusicSubscription.officialSong(wy))
        val tx = SongOrigin("old","tx","1234",extra=mapOf("__mfItem" to
            """{"_src":{"qq":{"mid":"000ABC1234","mediaMid":"MEDIA5678"}}}"""))
        val info = buildMusicInfo(tx,Song("qa","Test","LISN"))
        assertEquals("000ABC1234",info["songmid"])
        assertEquals("MEDIA5678",info["strMediaMid"])
        assertEquals("https://y.qq.com/n/ryqq/songDetail/000ABC1234",MusicSubscription.officialSong(tx))
        assertNull(MusicSubscription.officialSong(wy.copy(songId="1&url=other")))
        assertNull(MusicSubscription.officialSong(tx.copy(platform="mg")))
    }

    @Test fun fallbackUsesOnlyTheSameSongsSafeImages() {
        val track = Song("qa","Test","LISN",origins=listOf(
            SongOrigin("legacy","kw","1",extra=mapOf("artwork" to "https://safe.invalid/first")),
            SongOrigin("legacy","tx","2",extra=mapOf("__mfItem" to """{"artwork":"//safe.invalid/second"}""")),
            SongOrigin("bad","kg","3",extra=mapOf("artwork" to "file:///private")),
            SongOrigin("removed","mg","4",extra=mapOf("artwork" to "https://invalid.invalid/removed"))
        ),picUrl="https://safe.invalid/first")
        assertEquals(listOf("https://safe.invalid/first","https://safe.invalid/second"), artworkUrls(track))
        assertTrue(artworkUrls(track.copy(origins=listOf(track.origins.last()))).isEmpty())
    }

    @Test fun searchOrRemovedPlatformsCannotPlay() = runBlocking {
        val offers = mutableListOf<String>()
        fun provider(name: String,search: Boolean) = object : SourceProvider {
            override val id = name
            override val name = id
            override val kind = "test"
            override val caps = SourceCaps(listOf("mg","kw"),listOf("128k"),true,metadataOnly=search)
            override val health = SourceHealth("ok")
            override suspend fun resolveUrl(origin: SongOrigin,quality: String): String {
                offers += id + "/" + origin.platform
                return "https://example.invalid/test"
            }
        }
        val track = Song("qa","Test","LISN",origins=listOf(SongOrigin("test","mg","1"), SongOrigin("test","kw","2")))
        val result = PlaybackResolver().resolve(listOf(provider("metadata",true),provider("audio",false)),track,"128k")
        assertEquals("kw",result.platform)
        assertEquals(listOf("audio/kw"),offers)
        assertEquals(2,track.origins.size)
    }

    @Test fun identifiedWarningAndRealShortTrackRemainDistinct() {
        assertTrue(MediaValidation.rejectsResponse("lx:pack-feichangdao",null,"audio/mpeg",101273L,"/test"))
        assertFalse(MediaValidation.rejectsResponse("lx:pack-feichangdao",6100L,"audio/mpeg",101273L,"/test"))
    }
}