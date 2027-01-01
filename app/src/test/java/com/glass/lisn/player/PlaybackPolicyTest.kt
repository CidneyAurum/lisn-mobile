package com.glass.lisn.player

import com.glass.lisn.engine.ResolveResult
import com.glass.lisn.engine.route
import com.glass.lisn.model.Song
import org.junit.Assert.*
import org.junit.Test

class PlaybackPolicyTest {
    @Test fun noticeBlocksProviderAndFileForThisSongOnly() {
        policy.reset()
        assertTrue(policy.fail(bad, 0, false, false, notice = true))
        assertTrue(policy.rejectedNotice)
        assertFalse(policy.recovering)
        policy.opened(0)
        assertTrue(policy.progress(1050))
        assertTrue(bad.providerId in policy.exclusions.providers)
        assertTrue(bad.url in policy.exclusions.files)
        policy.reset()
        assertTrue(policy.exclusions.providers.isEmpty())
        assertFalse(policy.rejectedNotice)
    }

    @Test fun shortDurationAloneIsNotASufficientSignal() {
        assertTrue(MediaValidation.rejectsResponse("lx:qdy",null,"audio/mpeg",101_273,"/opaque"))
        assertFalse(MediaValidation.rejectsResponse("lx:qdy",6_000,"audio/mpeg",101_273,"/opaque"))
        assertFalse(MediaValidation.rejectsResponse("normal",null,"audio/mpeg",101_273,"/opaque"))
        assertTrue(MediaValidation.rejectsResponse("normal",null,"audio/mpeg",99_900,"/account-expired.mp3"))
        assertFalse(MediaValidation.rejectsDuration(6000,6034))
        assertFalse(MediaValidation.rejectsDuration(null,6034))
        assertFalse(MediaValidation.rejectsDuration(186000,-1))
        assertTrue(MediaValidation.rejectsDuration(186000,6034))
        assertFalse(MediaValidation.rejectsDuration(186000,185700))
    }

    @Test fun rejectErrorResponsesBeforeDecodingWithoutBlockingUnknownAudio() {
        for (type in listOf("text/html; charset=utf-8", " Text/HTML ", "application/json",
            "application/problem+json", "text/xml", "application/xhtml+xml")) {
            assertFalse(type, PlaybackPolicy.acceptsMedia(type))
        }
        for (type in listOf(null, "", "application/octet-stream", "audio/mpeg", "audio/flac", "audio/mp4")) {
            assertTrue(type, PlaybackPolicy.acceptsMedia(type))
        }
    }

    @Test fun clockReversalCannotResetStallDeadlineButExplicitSeekCan() {
        val progress = OutputProgress()
        progress.reset(72756, 0)
        assertEquals(OutputProgress.Change.CORRECTED, progress.observe(71967, 5000, true))
        assertEquals(72756L, progress.highWater)
        assertEquals(OutputProgress.Change.STALLED, progress.observe(72167, 8000, true))
        progress.reset(5100, 8100)
        assertEquals(OutputProgress.Change.ADVANCED, progress.observe(5400, 8400, true))
        assertEquals(OutputProgress.Change.NONE, progress.observe(5400, 90000, false))
        assertEquals(OutputProgress.Change.NONE, progress.observe(5400, 90001, true))
        progress.reset(0, 90005)
        assertEquals(OutputProgress.Change.ADVANCED, progress.observe(10, 90015, true))
    }
    @Test fun legacyQueueDefaultsToZeroAndNewQueueKeepsPausePoint() {
        val old = PlaybackQueueSnapshot.decode("""{"queue":[],"index":-1}""")
        assertEquals(0L, old.positionMs)
        val saved = PlaybackQueueSnapshot(listOf(Song("key","测试","LISN")), 0, 45_600L)
        assertEquals(saved, PlaybackQueueSnapshot.decode(saved.encode()))
    }
    private var clock = 0L
    private val policy = PlaybackPolicy { clock }
    private val bad = ResolveResult("http://localhost/file", "p1", "kw", "320k")

    @Test fun largeQueuesTravelByRevisionAndLateCommandsAreIgnored() {
        val bridge = PlaybackQueueTransfer()
        val songs = List(1200) { Song("s$it", "测试 $it", "LISN") }
        val first = bridge.offer(songs.first(), songs, 0)
        val next = bridge.offer(songs.last(), songs, -1)
        assertNull(bridge.take(first))
        val selected = bridge.take(next)!!
        assertEquals(1199, selected.index)
        assertNull(bridge.take(next))
        val revision = bridge.publish(selected.queue)
        assertSame(selected.queue, bridge.read(revision))
        bridge.publish(emptyList())
        assertNull(bridge.read(revision))
    }

    @Test fun formatFailureRemovesResourceAndRouteUntilSustainedProgress() {
        policy.reset()
        clock = 145_600
        assertTrue(policy.fail(bad, clock, transient = false, started = true))
        assertTrue(bad.url in policy.exclusions.files)
        assertTrue(bad.route in policy.exclusions.routes)
        policy.opened(clock)
        repeat(29) { assertFalse(policy.progress(clock + (it + 1) * 1000L)) }
        assertTrue(policy.progress(clock + 30_000))
        assertFalse(policy.recovering)
        assertTrue(policy.exclusions.files.isEmpty())
    }

    @Test fun cannotClaimRecoveryBySeekingAcrossBrokenSection() {
        policy.reset()
        policy.fail(bad, 145_600, false, true)
        policy.opened(144_500)
        assertFalse(policy.progress(180_000))
        repeat(30) { assertFalse(policy.progress(144_500)) }
        assertTrue(policy.recovering)
    }

    @Test fun onlyOneNetworkRefreshAndNoPlaybackLoop() {
        policy.reset()
        assertTrue(policy.fail(bad, 1000, true, true))
        assertTrue(policy.exclusions.files.isEmpty())
        assertTrue(policy.fail(bad, 1000, true, true))
        assertTrue(bad.url in policy.exclusions.files)
        assertTrue(policy.fail(bad, 1000, true, true))
        assertFalse(policy.fail(bad, 1000, true, true))
        policy.reset()
        assertTrue(policy.exclusions.routes.isEmpty())
    }

    @Test fun attemptsShareDeadline() {
        policy.reset()
        clock = 11_100
        assertTrue(policy.fail(bad, 0, false, false))
        assertEquals(900, policy.remaining)
        clock = 12_100
        assertFalse(policy.fail(bad, 0, false, false))
    }
}
