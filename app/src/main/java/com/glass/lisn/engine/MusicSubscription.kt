package com.glass.lisn.engine

import com.glass.lisn.model.Song
import com.glass.lisn.model.SongOrigin
import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

@Serializable
internal data class MusicSubscription(val repo: String, val revision: String, val plugins: List<Entry>) {
    @Serializable
    data class Entry(val id: String, val name: String, val platform: String, val file: String, val version: String,
                     val sha256: String, val entry: String)

    fun entries() = plugins.map { p -> MfSourceEntry(
        p.id, p.name + " · 社区", p.platform, false, p.file, repo, revision,
        "https://raw.githubusercontent.com/$repo/$revision/${p.file}", p.entry, p.version
    ) }

    fun verify(id: String, body: String) {
        val row = plugins.firstOrNull { it.id == id } ?: return
        val sum = MessageDigest.getInstance("SHA-256").digest(body.toByteArray())
            .joinToString("") { "%02x".format(Locale.ROOT, it) }
        check(sum == row.sha256) { "插件校验不一致" }
    }

    companion object {
        fun decode(raw: String) = json.decodeFromString(serializer(), raw)
        private fun text(v: Any?) = if (v is String || v is Number) v.toString().trim() else ""
        fun trackId(raw: Map<*,*>, platform: String): String {
            val fields = when (platform) {
                "mg" -> listOf("copyrightId","id")
                "tx" -> listOf("songmid","mid","id")
                "kg" -> listOf("hash","id")
                else -> listOf("id","rid")
            }
            return fields.firstNotNullOfOrNull { key -> text(raw[key]).takeIf(String::isNotEmpty) }.orEmpty()
        }

        private fun norm(v:Any?) = Normalizer.normalize(text(v),Normalizer.Form.NFKC).lowercase()
            .replace(Regex("\\s+"),"")

        fun match(rows: List<Map<*, *>>, origin: SongOrigin, song: Song): Map<*,*>? {
            if (song.artist.isBlank() || song.artist == "未知歌手") return null
            val ids = listOfNotNull(origin.songId, origin.hash, origin.copyrightId).filter { it.isNotBlank() }
            fun duration(row: Map<*,*>) = ((num(row["duration"]) ?: 0.0) * 1000).toLong()
            val same = rows.filter {
                norm(it["title"] ?: it["name"]) == norm(song.name) && norm(it["artist"]) == norm(song.artist) &&
                    (song.durationMs == null || duration(it) <= 0 || kotlin.math.abs(duration(it)-song.durationMs) <= 4000)
            }
            return same.firstOrNull { trackId(it,origin.platform) in ids || text(it["id"]) in ids }
                ?: same.singleOrNull()?.takeIf { (song.durationMs ?: 0) > 0 && duration(it) > 0 }
        }
    }
}
