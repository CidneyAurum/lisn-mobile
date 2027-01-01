package com.glass.lisn

import com.glass.lisn.engine.*
import com.glass.lisn.model.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class PlaybackResolverTest {
    @Test fun subscriptionMustMatchSourceAndTitleWithoutGuessing() {
        val item = mapOf("title" to "Test", "artist" to "LISN", "duration" to 186, "id" to "42",
            "_src" to mapOf("id" to 42), "songmid" to "MID", "copyrightId" to "COPY")
        val origin = SongOrigin("old","kw","42")
        val song = Song("k","Test","LISN",durationMs=186000)
        val match = com.glass.lisn.engine.MusicSubscription
        assertEquals("COPY", match.trackId(item,"mg"))
        assertEquals("MID", match.trackId(item,"tx"))
        assertEquals(item,match.match(listOf(item),origin,song))
        assertNull(match.match(listOf(item),origin,song.copy(artist="Other")))
        assertNull(match.match(listOf(item),origin,song.copy(durationMs=320000)))
        assertNull(match.match(listOf(item,item),origin.copy(songId="none"),song))
    }

    @Test fun inactiveOfficialSourceIsExcludedButOthersRemainSelectable() = runBlocking {
        assertTrue(SourcePolicy.blockedUrl("https://raw.githubusercontent.com/pdone/lx-music-source/main/lx/latest.js"))
        assertTrue(SourcePolicy.blockedUrl("https://cdn.jsdelivr.net/gh/pdone/lx-music-source@main/ikun/latest.js"))
        assertFalse(SourcePolicy.blockedUrl("https://raw.githubusercontent.com/pdone/lx-music-source/main/qdy/latest.js"))
        assertTrue("lx:pack-fish" in SourcePolicy.retired)
        assertTrue("lx:pack-doubao" in SourcePolicy.retired)
        val retired = TestSource("lx:ikun") { error("退役源不应调用") }
        val replacement = TestSource("working") { "http://localhost/full" }
        assertEquals("working", resolver.resolve(listOf(retired,replacement),first,"128k").providerId)
        assertEquals(SourcePolicy.backend("lx:huibq"),SourcePolicy.backend("mf:xiaowo"))
        assertNotEquals(SourcePolicy.backend("lx:huibq"),SourcePolicy.backend("gd"))
    }
    @Test fun lxGetsOnlyPlaybackFields() {
        val origin = SongOrigin("mf:xiaoqiu","tx","42",extra=mapOf(
            "__mfItem" to """{"id":42,"songmid":"TESTMID","strMediaMid":"MEDIA","hidden":"not-shared"}"""))
        val fields = com.glass.lisn.engine.lx.buildMusicInfo(origin,first.copy(album="Album"))
        assertEquals("TESTMID",fields["songmid"])
        assertEquals(first.name,fields["name"])
        assertEquals(first.artist,fields["singer"])
        assertEquals("Album",fields["albumName"])
        assertEquals("MEDIA",fields["strMediaMid"])
        assertFalse(fields.toString().contains("not-shared"))
    }

    private val resolver = PlaybackResolver(hedgeMs = 10, perAttemptMs = 500)
    private val first = Song("A", "测试一", "测试", origins = listOf(SongOrigin("p", "kw", "1")))
    private val second = Song("B", "测试二", "测试", origins = listOf(SongOrigin("p", "kw", "2")))
    private class TestSource(override val id: String, private val work: suspend (SongOrigin) -> String) : SourceProvider {
        override val name = id
        override val kind = "http-api"
        override val caps = SourceCaps(listOf("kw"), listOf("128k"), false)
        override val health = SourceHealth("ok")
        override suspend fun resolveUrl(origin: SongOrigin, quality: String) = work(origin)
    }

    @Test fun knownNoticeCannotRetryThroughOtherQualities() = runBlocking {
        val calls = mutableListOf<String>()
        val sources = listOf(
            TestSource("bad") { calls.add("bad"); "http://localhost/expired" },
            TestSource("good") { calls.add("good"); "http://localhost/full" }
        )
        val choice = resolver.resolve(sources, first, "flac", exclude = RouteExclusions(providers = setOf("bad")))
        assertEquals("good",choice.providerId)
        assertEquals(listOf("good"),calls)
        sources[0].health.lastPlaybackFailure = System.currentTimeMillis()
        sources[0].health.lastPlaybackFailureKind = "notice"
        assertEquals("good", resolver.resolve(sources, second, "128k").providerId)
    }

    @Test fun singleFailureDoesNotBlockNextSong() = runBlocking {
        val providers = listOf(TestSource("p") { if (it.songId == "1") error("bad") else "http://localhost/good" })
        val error = runCatching { resolver.resolve(providers, first, "128k") }.exceptionOrNull()
        assertTrue(error is ResolveError)
        assertEquals("http://localhost/good", resolver.resolve(providers, second, "128k").url)
    }

    @Test fun excludePreviouslyFailedFileEvenWhenAnotherSourceReturnsIt() = runBlocking {
        val providers = listOf(TestSource("p") { "http://localhost/same" }, TestSource("q") { "http://localhost/different" })
        val result = resolver.resolve(providers, first, "128k", exclude = RouteExclusions(files = setOf("http://localhost/same")))
        assertEquals("q", result.providerId)
    }

    @Test fun manualLockNeverFallsThrough() = runBlocking {
        var calls = 0
        val providers = listOf(TestSource("a") { error("bad") }, TestSource("b") { calls++; "http://localhost/b" })
        val error = runCatching { resolver.resolve(providers, first, "128k", "a") }.exceptionOrNull()
        assertEquals("manual-blocked", (error as ResolveError).code)
        assertEquals(0, calls)
    }

    @Test fun priorFormatFailureRanksAfterTransientTimeoutButRemainsAvailable() = runBlocking {
        val sources = listOf(TestSource("bad") { "http://localhost/bad" }, TestSource("slow") { "http://localhost/ok" })
        sources.forEach { it.health.lastPlaybackFailure = System.currentTimeMillis() }
        sources[0].health.lastPlaybackFailureKind = "format"
        sources[1].health.lastPlaybackFailureKind = "timeout"
        assertEquals("slow", resolver.resolve(sources, first, "128k").providerId)
        assertEquals("bad", resolver.resolve(sources, first, "128k", "bad").providerId)
    }

    @Test fun hedgeCancelsSlowSource() = runBlocking {
        var cancelled = false
        val providers = listOf(TestSource("a") { try { delay(3000); "http://localhost/a" } finally { cancelled = true } },
            TestSource("b") { "http://localhost/b" })
        assertEquals("b", resolver.resolve(providers, first, "128k").providerId)
        assertTrue(cancelled)
    }

    @Test fun slowSourceCannotExtendBudget() = runBlocking {
        val providers = listOf(TestSource("slow") { delay(2000); "http://localhost/a" })
        val error = runCatching { resolver.resolve(providers, first, "128k", remainingMs = 40) }.exceptionOrNull()
        assertEquals("timeout", (error as ResolveError).code)
    }

    @Test fun cancelledPlayIsNotAnError() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val providers = listOf(TestSource("slow") { entered.complete(Unit); awaitCancellation() })
        val job = async { resolver.resolve(providers, first, "128k") }
        entered.await()
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
    }

    @Test fun coldFirstAttemptHasOneRetryInsideOriginalDeadline() = runBlocking {
        val resolver = PlaybackResolver(perAttemptMs = 25L)
        var count = 0
        val providers = listOf(TestSource("cold") {
            if (++count == 1) delay(500)
            "http://localhost/ok"
        })
        assertEquals("cold", resolver.resolve(providers, first, "128k", remainingMs = 500).providerId)
        assertEquals(2, count)
        count = 0
        val timeout = runCatching {
            resolver.resolve(listOf(TestSource("slow") { count++; delay(500); "http://localhost/s" }), first, "128k")
        }.exceptionOrNull()
        assertEquals("timeout", (timeout as ResolveError).code)
        assertEquals(2, count)
    }
}
