package com.glass.lisn.data

import android.content.Context
import com.glass.lisn.engine.json
import com.glass.lisn.model.Song
import com.glass.lisn.model.UserPlaylist
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

@Serializable
private data class PlaylistFile(val playlists: List<UserPlaylist>)

class PlaylistStore(context: Context) {
    private val file = java.io.File(context.filesDir, "playlists.json")

    private fun decode(raw: String) = json.decodeFromString(PlaylistFile.serializer(), raw)

    private fun load() = SafeStorage.read(file, ::decode)?.playlists.orEmpty().toMutableList()

    private fun save(list: List<UserPlaylist>) {
        SafeStorage.write(file, json.encodeToString(PlaylistFile.serializer(), PlaylistFile(list)), ::decode)
    }

    @Synchronized
    fun list(): List<UserPlaylist> = load()

    @Synchronized
    fun toggleLike(song: Song): Boolean {
        val list = load()
        val i = list.indexOfFirst { it.id == "lisn-favorites" }
        val current = list.getOrNull(i) ?: UserPlaylist("lisn-favorites", "我的收藏", System.currentTimeMillis())
        val liked = current.songs.none { it.key == song.key }
        val songs = if (liked) listOf(song) + current.songs else current.songs.filterNot { it.key == song.key }
        if (i < 0) list.add(0, current.copy(songs = songs)) else list[i] = current.copy(songs = songs)
        save(list)
        return liked
    }

    @Synchronized
    fun create(name: String, keyword: String? = null, initialSongs: List<Song> = emptyList()): UserPlaylist {
        val list = load()
        val pl = UserPlaylist(
            id = "pl-" + java.lang.Long.toString(System.currentTimeMillis(), 36) + "-" +
                java.lang.Long.toString((0..46655).random().toLong(), 36),
            name = name.trim().ifEmpty { "未命名歌单" },
            createdAt = System.currentTimeMillis(),
            keyword = keyword,
            songs = initialSongs
        )
        list.add(0, pl)
        save(list)
        return pl
    }

    /** 导出歌单为 JSON 文本(跨端迁移) */
    @Synchronized
    fun exportJson(id: String): String? {
        val pl = load().find { it.id == id } ?: return null
        return json.encodeToString(UserPlaylist.serializer(), pl)
    }

    /** 从 JSON 文本导入歌单(新建,歌名冲突自动加后缀) */
    @Synchronized
    fun importJson(text: String): Pair<Boolean, String> {
        return try {
            val pl = PortablePlaylist.decode(text)
            val list = load()
            var name = pl.name.ifEmpty { "导入的歌单" }
            var n = 2
            while (list.any { it.name == name }) { name = "$name (${n++})" }
            val imported = pl.copy(id = "pl-" + java.lang.Long.toString(System.currentTimeMillis(), 36) + "-" +
                java.lang.Long.toString((0..46655).random().toLong(), 36), name = name, createdAt = System.currentTimeMillis())
            list.add(0, imported)
            save(list)
            true to "已导入「$name」(${imported.songs.size} 首)"
        } catch (e: Throwable) {
            false to "导入失败，请检查歌单格式和可用空间"
        }
    }

    @Synchronized
    fun rename(id: String, name: String) {
        val list = load()
        val idx = list.indexOfFirst { it.id == id }
        if (idx >= 0) { list[idx] = list[idx].copy(name = name.trim().ifEmpty { list[idx].name }); save(list) }
    }

    @Synchronized
    fun delete(id: String) = save(load().filter { it.id != id })

    @Synchronized
    fun addSong(id: String, song: Song): Pair<Boolean, String> {
        val list = load()
        val idx = list.indexOfFirst { it.id == id }
        if (idx < 0) return false to "歌单不存在"
        if (list[idx].songs.any { it.key == song.key }) return false to "已在歌单中"
        list[idx] = list[idx].copy(songs = list[idx].songs + song)
        save(list)
        return true to "已加入歌单"
    }

    @Synchronized
    fun removeSong(id: String, songKey: String) {
        val list = load()
        val idx = list.indexOfFirst { it.id == id }
        if (idx >= 0) {
            list[idx] = list[idx].copy(songs = list[idx].songs.filter { it.key != songKey })
            save(list)
        }
    }

    @Synchronized
    fun saveFromSearch(name: String, keyword: String, songs: List<Song>): UserPlaylist {
        return create(name, keyword, songs)
    }

    @Synchronized
    fun replaceSongs(id: String, songs: List<Song>) {
        val list = load()
        val idx = list.indexOfFirst { it.id == id }
        if (idx >= 0) { list[idx] = list[idx].copy(songs = songs); save(list) }
    }
}
