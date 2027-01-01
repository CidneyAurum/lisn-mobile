package com.glass.lisn.engine

import android.content.Context
import com.glass.lisn.model.HttpTemplateSnap
import com.glass.lisn.model.ProviderSnapshot
import com.glass.lisn.model.Song
import com.glass.lisn.model.SongOrigin
import com.glass.lisn.model.SourcesSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

class SourceRegistry(context: Context) {

    val gd = GdProvider()
    val lx = com.glass.lisn.engine.lx.LxSourceManager(context)
    val mf = MusicFreeManager(context)
    @Volatile var providers: List<SourceProvider> = emptyList()
        private set
    @Volatile var mode: String = "auto"
    private var httpTemplates: List<HttpSourceConfig> = emptyList()
    private val picCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val picLimit = Semaphore(4)

    private val resolver = PlaybackResolver()

    @Synchronized
    fun rebuild(templates: List<HttpSourceConfig>) {
        httpTemplates = templates
        val list = mutableListOf<SourceProvider>()
        for (entry in lx.entries) {
            if (!entry.enabled) continue
            lx.providerFor(entry)?.let { list += it }
        }
        for (entry in mf.entries) {
            if (!entry.enabled) continue
            mf.providerFor(entry)?.let { list += it }
        }
        for (t in templates) if (t.enabled != false) list += HttpGenericProvider(t)
        list += gd
        for (p in list) {
            val prev = providers.find { it.id == p.id }?.health ?: continue
            p.health.playbackOk = prev.playbackOk
            p.health.playbackFailures = prev.playbackFailures
            p.health.lastPlaybackFailureKind = prev.lastPlaybackFailureKind
            p.health.lastPlaybackOk = prev.lastPlaybackOk
            p.health.lastPlaybackFailure = prev.lastPlaybackFailure
        }
        providers = list
    }

    fun blacklistCount(): Int = 0

    fun reportPlayback(result: ResolveResult, success: Boolean, reason: String? = null) {
        val h = providers.find { it.id == result.providerId }?.health ?: return
        if (success) {
            h.lastPlaybackOk = System.currentTimeMillis()
            h.playbackOk++
        } else {
            h.lastPlaybackFailure = System.currentTimeMillis()
            h.lastPlaybackFailureKind = reason
            h.playbackFailures++
        }
    }

    fun snapshot(): SourcesSnapshot = SourcesSnapshot(
        providers = providers.map { ProviderSnapshot(it.id, it.name, it.kind, it.caps, it.health) },
        mode = mode,
        blacklistedCount = blacklistCount(),
        lxEntries = lx.entries.map { e ->
            val host = lx.hostFor(e.id)
            com.glass.lisn.model.LxEntrySnap(
                id = e.id, name = e.name, enabled = e.enabled,
                platforms = host?.sources?.keys?.toList() ?: emptyList(),
                qualities = host?.sources?.values
                    ?.flatMap { it["qualitys"] as? List<*> ?: emptyList() }
                    ?.mapNotNull { com.glass.lisn.engine.str(it) }?.distinct() ?: emptyList(),
                remoteDate = e.remoteDate, localVersion = e.localVersion,
                canRollback = lx.canRollback(e.id), loadFailed = lx.loadFailed(e.id)
            )
        },
        mfEntries = mf.snapEntries(),
        templates = httpTemplates.map { HttpTemplateSnap(it.id, it.name, it.urlTemplate, it.enabled) }
    )

    /** Return one merged page; each UI search owns its accumulated pages. */
    suspend fun search(keyword: String, page: Int): com.glass.lisn.model.SearchPage =
        searchProviders(providers, keyword, page) { provider, error ->
            android.util.Log.w("LisnResolve", "FAIL ${provider.id} search p=$page ${error.javaClass.simpleName}")
        }

    suspend fun resolveUrl(
        song: Song, quality: String, pinnedProviderId: String? = null,
        exclude: RouteExclusions = RouteExclusions(), remainingMs: Long = 12_000, reliable: Boolean = true,
        standby: Boolean = false
    ): ResolveResult = withContext(Dispatchers.IO) {
        resolver.resolve(providers, song, quality, pinnedProviderId, exclude, remainingMs, reliable, standby)
    }

    suspend fun getPic(song: Song): String? = withContext(Dispatchers.IO) {
        picLimit.withPermit {
            picCache[song.key]?.let { return@withPermit it }
            for (o in song.origins) {
                // The first registered lx resolver usually has no cover support. Try the
                // origin's provider first, then the other compatible providers.
                val candidates = providers.filter {
                    it.health.status != "disabled" && it.caps.platforms.contains(o.platform) &&
                        (it.kind != "musicfree-plugin" || it.id == o.providerId)
                }.sortedBy { if (it.id == o.providerId) 0 else 1 }
                for (p in candidates) {
                    try {
                        val url = withTimeoutMs(8000) { p.getPic(o) }
                        if (!url.isNullOrEmpty()) {
                            picCache[song.key] = url
                            return@withPermit url
                        }
                    } catch (e: Exception) {
                        currentCoroutineContext().ensureActive()
                    }
                }
            }
            null
        }
    }

    /** 歌词质量门:歌名非现场版但歌词首行标注 现场/Live → 视为错版,换源 */
    private fun lyricMatchesSong(raw: String, song: Song): Boolean {
        val n = song.name
        if (n.contains("现场") || n.contains("Live", true) || n.contains("演唱会")) return true
        val head = raw.lineSequence().take(6).joinToString("\n")
        return !(head.contains("现场") || head.contains("演唱会") ||
            Regex("\\bLive\\b", RegexOption.IGNORE_CASE).containsMatchIn(head))
    }

    suspend fun getLyric(song: Song): String? = withContext(Dispatchers.IO) {
        // 同一平台的所有 provider 依次尝试(lx 源多无歌词能力,须轮到 GD/HTTP 等)
        for (o in song.origins) {
            for (p in providers) {
                if (p.health.status == "disabled") continue
                if (!p.caps.platforms.contains(o.platform)) continue
                try {
                    val lrc = withTimeoutMs(8000) { p.getLyric(o) }
                    android.util.Log.i("LisnLyric", "provider=${p.id} platform=${o.platform} len=${lrc?.length ?: -1}")
                    if (!lrc.isNullOrEmpty() && lyricMatchesSong(lrc, song) && LrcParser.hasTimeline(lrc)) return@withContext lrc
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    android.util.Log.w("LisnLyric", "provider=${p.id} platform=${o.platform} fail=${e.javaClass.simpleName}")
                }
            }
        }
        // 跨平台兜底:播放平台无歌词能力(tx 等)时,按「歌名+歌手」在 GD 搜同名曲取词
        try {
            val lrc = withTimeoutMs(12000) { gdLyricFallback(song) }
            android.util.Log.i("LisnLyric", "gdFallback len=" + (lrc?.length ?: -1))
            if (!lrc.isNullOrEmpty()) return@withContext lrc
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            android.util.Log.w("LisnLyric", "gdFallback fail=" + e.javaClass.simpleName)
        }
        null
    }

    private suspend fun gdLyricFallback(song: Song): String? {
        val gd = providers.firstOrNull { it.id == "gd" } ?: return null
        val hits = gd.search(song.name.trim() + " " + song.artist.trim(), 1)
        val hit = hits.firstOrNull { h -> h.name.contains(song.name.trim()) } ?: return null
        val o = hit.origins.firstOrNull() ?: return null
        val lrc = gd.getLyric(o)
        if (lrc.isNullOrEmpty() || !lyricMatchesSong(lrc, song) || !LrcParser.hasTimeline(lrc)) return null
        return lrc
    }
}
