package com.glass.lisn.engine

import com.glass.lisn.model.Song
import com.glass.lisn.model.SongOrigin
import java.net.URI
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class Route(val provider: String, val platform: String, val quality: String)
data class RouteExclusions(
    val routes: Set<Route> = emptySet(), val files: Set<String> = emptySet(),
    val providers: Set<String> = emptySet()
)
val ResolveResult.route get() = Route(providerId, platform, quality)
private data class Attempt(val provider: SourceProvider, val origin: SongOrigin, val quality: String)

/** 只对正在播放的歌曲排除失败候选。用户主动重试会得到新的候选集合。 */
internal class PlaybackResolver(private val hedgeMs: Long = 650L, private val perAttemptMs: Long = 3200L) {
    suspend fun resolve(
        providers: List<SourceProvider>, song: Song, quality: String, pinned: String? = null,
        exclude: RouteExclusions = RouteExclusions(), remainingMs: Long = 12_000, reliable: Boolean = true,
        standby: Boolean = false
    ): ResolveResult {
        val chain = QUALITY_CHAIN[quality] ?: listOf("320k", "128k")
        val now = System.currentTimeMillis()
        val ordered = providers.filter {
            !it.caps.metadataOnly && it.health.status != "disabled" && it.id !in SourcePolicy.retired && it.id !in exclude.providers && (pinned == null || it.id == pinned)
        }
            .sortedBy { p ->
                val h = p.health
                when {
                    !reliable || pinned != null -> 0
                    h.lastPlaybackFailureKind == "notice" && h.lastPlaybackFailure >= h.lastPlaybackOk &&
                        now - h.lastPlaybackFailure < 300_000 -> 3
                    h.lastPlaybackFailure > h.lastPlaybackOk && now - h.lastPlaybackFailure < 60_000 ->
                        if (h.lastPlaybackFailureKind == "format") 2 else 1
                    h.lastPlaybackOk > 0 && now - h.lastPlaybackOk < 600_000 -> -2
                    p.canMatchLegacy && song.origins.any { it.providerId == p.id && "__mfItem" in it.extra } -> -1
                    else -> 0
                }
            }
        val groups = ConcurrentLinkedQueue<List<Attempt>>()
        val seen = mutableSetOf<String>()
        val shared = mutableListOf<List<Attempt>>()
        for (provider in ordered) {
            val ranked = if (provider.canMatchLegacy) song.origins.sortedByDescending { it.providerId == provider.id }
                else song.origins
            val origins = ranked.filter { origin ->
                origin.platform != "mg" && origin.platform in provider.caps.platforms &&
                    (provider.kind != "musicfree-plugin" || provider.canMatchLegacy ||
                        (provider.id == origin.providerId && origin.extra.containsKey("__mfItem")))
            }.distinctBy { it.platform to it.songId }
            val group = chain.filter { it in provider.caps.qualities }.flatMap { q ->
                origins.filter { provider.supportsQuality(it.platform, q) && Route(provider.id, it.platform, q) !in exclude.routes }
                    .map { Attempt(provider, it, q) }
            }
            if (group.isEmpty()) continue
            if (reliable && pinned == null && !seen.add(SourcePolicy.backend(provider.id))) shared += group
            else groups.add(group)
        }
        groups.addAll(shared)
        if (groups.isEmpty()) unavailable(pinned)
        val hasAlternative = reliable && pinned == null && groups.size > 1
        val timeout = AtomicReference<Attempt?>()
        val result = withTimeoutOrNull(remainingMs.coerceIn(1, 12_000)) {
            coroutineScope {
                val count = if (hasAlternative && !standby) 2 else 1
                val replies = Channel<ResolveResult?>(count)
                val jobs = List(count) { index ->
                    launch {
                        if (index != 0) delay(hedgeMs)
                        var winner: ResolveResult? = null
                        while (winner == null) {
                            val group = groups.poll() ?: break
                            for ((p, origin, q) in group) {
                                currentCoroutineContext().ensureActive()
                                val url = try {
                                    withTimeoutOrNull(perAttemptMs) { p.resolveSong(origin, q, song) }
                                } catch (e: Exception) {
                                    currentCoroutineContext().ensureActive()
                                    if (e is java.io.InterruptedIOException) timeout.compareAndSet(null, Attempt(p, origin, q))
                                    continue
                                }
                                if (url == null) {
                                    timeout.compareAndSet(null, Attempt(p, origin, q))
                                    if (groups.isNotEmpty()) break
                                    continue
                                }
                                if (!validFile(url, exclude)) continue
                                winner = ResolveResult(url, p.id, origin.platform, q, hasAlternative)
                                break
                            }
                        }
                        replies.send(winner)
                    }
                }
                try {
                    repeat(count) {
                        val resolved = replies.receive()
                        if (resolved != null) return@coroutineScope resolved
                    }
                    // 只有所有候选都失败，才在同一个总预算内重试一次最早超时的候选。
                    val last = timeout.get()
                    if (last != null) {
                        if (reliable && !standby) {
                            val (provider, origin, q) = last
                            val url = try {
                                withTimeoutOrNull(perAttemptMs) { provider.resolveSong(origin, q, song) }
                            } catch (_: Exception) { currentCoroutineContext().ensureActive(); null }
                            if (url != null && validFile(url, exclude)) {
                                return@coroutineScope ResolveResult(url, provider.id, origin.platform, q)
                            }
                        }
                        throw ResolveError("解析超时", "timeout")
                    }
                    unavailable(pinned)
                } finally {
                    jobs.forEach { it.cancel() }
                    replies.cancel()
                }
            }
        }
        return result ?: throw ResolveError("解析超时", "timeout")
    }

    private fun validFile(url: String, exclude: RouteExclusions): Boolean {
        if (url in exclude.files) return false
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        return uri.scheme in listOf("http", "https") && !uri.host.isNullOrBlank() && uri.userInfo == null
    }

    private fun unavailable(pinned: String?): Nothing {
        if (pinned != null) throw ResolveError("锁定的音源无法播放，可切回自动选择", "manual-blocked")
        throw ResolveError("没有可用的播放地址，请检查音源")
    }
}
