package com.glass.lisn.engine

import com.glass.lisn.model.Song
import java.net.URI

/** 不覆盖旧歌单，保留同一首曲目各平台的封面顺序。 */
internal fun artworkUrls(song: Song?): List<String> {
    if (song == null || (song.origins.isNotEmpty() && song.origins.all { it.platform == "mg" })) return emptyList()
    val items = linkedSetOf<String>()
    fun append(raw: Any?) {
        val input = (raw as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val link = if (input.startsWith("//")) "https:$input" else input
        val uri = runCatching { URI(link) }.getOrNull() ?: return
        if (uri.userInfo != null) return
        val host = uri.host?.lowercase() ?: return
        if (host == "migu.cn" || host.endsWith(".migu.cn")) return
        if (uri.scheme?.lowercase() in setOf("https","http") || (song.key.startsWith("local:") && uri.scheme == "content")) {
            items += link
        }
    }
    append(song.picUrl)
    for (origin in song.origins) {
        if (origin.platform == "mg") continue
        val data = MusicSubscription.rawItem(origin)
        append(data?.get("artwork"))
        append(data?.get("picUrl"))
        append(origin.extra["artwork"])
        append(origin.extra["picUrl"])
    }
    return items.toList()
}
