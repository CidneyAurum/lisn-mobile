package com.glass.lisn.data

import com.glass.lisn.engine.json
import com.glass.lisn.model.Song
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer

/** 收藏随歌单备份，最近播放只存在本机，清空时不创建历史副本。 */
class ListeningHistory(private val file: File) {
    private val codec = ListSerializer(Song.serializer())
    private val state = MutableStateFlow<List<Song>>(emptyList())
    val recent = state.asStateFlow()
    private var loaded = false

    @Synchronized fun load() {
        if (loaded) return
        state.value = runCatching { json.decodeFromString(codec, file.readText()).take(30) }.getOrDefault(emptyList())
        loaded = true
    }
    @Synchronized fun remember(song: Song) {
        load()
        if (state.value.firstOrNull() == song) return
        val changed = listOf(song) + state.value.filterNot { it.key == song.key }.take(29)
        SafeStorage.replace(file, json.encodeToString(codec, changed))
        state.value = changed
    }
    @Synchronized fun clear() {
        SafeStorage.replace(file, "[]")
        state.value = emptyList()
        loaded = true
    }
}
