package com.glass.lisn.data

import com.glass.lisn.engine.json
import com.glass.lisn.model.UserPlaylist
import kotlinx.serialization.json.*

/** 兼容桌面版的嵌套插件条目与旧手机版的字符串条目。只转换导入副本。 */
internal object PortablePlaylist {
    fun decode(text: String): UserPlaylist {
        val source = json.parseToJsonElement(text.trim()).jsonObject
        val songs = source["songs"]?.jsonArray ?: error("缺少歌曲列表")
        val normalized = songs.map { song ->
            val item = song.jsonObject.toMutableMap()
            val origins = item["origins"]?.jsonArray ?: JsonArray(emptyList())
            item["origins"] = JsonArray(origins.map { origin ->
                val fields = origin.jsonObject.toMutableMap()
                val extras = fields["extra"] as? JsonObject ?: JsonObject(emptyMap())
                val values = linkedMapOf<String, JsonElement>()
                for ((key, value) in extras) {
                    if (value == JsonNull) continue
                    val name = if (key == "mfItem") "__mfItem" else key
                    values[name] = JsonPrimitive(if (value is JsonPrimitive) value.content else value.toString())
                }
                fields["extra"] = JsonObject(values)
                JsonObject(fields)
            })
            (item["durationMs"] as? JsonPrimitive)?.doubleOrNull?.let { item["durationMs"] = JsonPrimitive(it.toLong()) }
            JsonObject(item)
        }
        val data = source.toMutableMap()
        data.putIfAbsent("id", JsonPrimitive("imported"))
        data.putIfAbsent("createdAt", JsonPrimitive(0L))
        data["songs"] = JsonArray(normalized)
        return json.decodeFromJsonElement(UserPlaylist.serializer(), JsonObject(data))
    }
}
