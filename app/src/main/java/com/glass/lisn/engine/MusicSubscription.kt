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
        fun rawItem(origin: SongOrigin): Map<*,*>? = origin.extra["__mfItem"]?.let {
            runCatching { jsonToJsonNative(json.parseToJsonElement(it)) as? Map<*, *> }.getOrNull()
        }

        private val wyNumber = Regex("""(?:netease_)?([1-9]\d{0,18})""")
        private val qqId = Regex("[A-Za-z0-9]{8,32}")

        fun trackId(raw: Map<*,*>, platform: String, fallback: String = ""): String {
            val src = raw["_src"] as? Map<*, *>
            val id = text(raw["id"]).ifEmpty { fallback }
            when (platform) {
                "wy" -> {
                    val native = (src?.get("netease") as? Map<*, *>)?.get("id")
                    return listOf(text(native), fallback, id).firstNotNullOfOrNull {
                        wyNumber.matchEntire(it)?.groupValues?.get(1)
                    } ?: id
                }
                "tx" -> {
                    val mid = (src?.get("qq") as? Map<*, *>)?.get("mid")
                    return listOf(raw["songmid"],raw["mid"],mid,fallback,id).map(::text)
                        .firstOrNull { it.isNotBlank() }.orEmpty().removePrefix("qq_")
                }
                "kg" -> return text(raw["hash"]).ifEmpty { id }
                "mg" -> return text(raw["copyrightId"]).ifEmpty { id }
            }
            return id.ifEmpty { text(raw["rid"]) }
        }

        fun platformId(origin: SongOrigin, raw: Map<*,*>? = rawItem(origin)): String =
            if (origin.platform in setOf("tx","wy")) trackId(raw ?: emptyMap<String,Any>(), origin.platform, origin.songId)
            else origin.songId

        fun localItem(origin: SongOrigin): Map<String,Any>? {
            val id = platformId(origin)
            if (origin.platform == "wy" && id.matches(Regex("[1-9][0-9]{0,18}")))
                return mapOf("id" to "netease_$id", "_src" to mapOf("netease" to mapOf("id" to id)))
            if (origin.platform == "tx" && qqId.matches(id) && id.any { it.isLetter() })
                return mapOf("id" to "qq_$id","songmid" to id, "_src" to mapOf("qq" to mapOf("mid" to id)))
            return null
        }

        fun officialSong(origin: SongOrigin): String? {
            if (localItem(origin) == null) return null
            val id = platformId(origin)
            return when (origin.platform) {
                "wy" -> "https://music.163.com/#/song?id=$id"
                "tx" -> "https://y.qq.com/n/ryqq/songDetail/$id"
                else -> null
            }
        }

        private fun norm(v:Any?) = Normalizer.normalize(text(v),Normalizer.Form.NFKC).lowercase()
            .replace(Regex("\\s+"),"")

        fun match(rows: List<Map<*, *>>, origin: SongOrigin, song: Song): Map<*,*>? {
            if (song.artist.isBlank() || song.artist == "未知歌手") return null
            val ids = listOfNotNull(origin.songId, platformId(origin), origin.hash, origin.copyrightId).filter { it.isNotBlank() }
            fun duration(row: Map<*,*>) = ((num(row["duration"]) ?: 0.0) * 1000).toLong()
            val same = rows.filter {
                norm(it["title"] ?: it["name"]) == norm(song.name) && norm(it["artist"]) == norm(song.artist) &&
                    (song.durationMs == null || duration(it) <= 0 || kotlin.math.abs(duration(it)-song.durationMs) <= 4000)
            }
            return same.firstOrNull { trackId(it,origin.platform) in ids || text(it["id"]) in ids }
                ?: same.singleOrNull()?.takeIf {
                    ((song.durationMs ?: 0) > 0 && duration(it) > 0) ||
                        (!song.album.isNullOrBlank() && norm(it["album"]) == norm(song.album))
                }
        }
    }
}
