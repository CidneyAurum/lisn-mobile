package com.glass.lisn.player

import com.glass.lisn.model.Song

/**
 * PlaybackService 与应用在同一进程。完整歌曲含插件元数据，跨 MediaSession 只传版本号，
 * 避免大歌单在主线程反复编解码或超出系统 Binder 事务大小。重启仍从持久化文件恢复。
 */
internal class PlaybackQueueTransfer {
    private var nextId = 0L
    private var pending: PlaybackQueueSnapshot? = null
    private var revision = 0L
    private var current: List<Song> = emptyList()

    @Synchronized fun offer(song: Song, queue: List<Song>, index: Int): Long {
        pending = PlaybackQueueSnapshot.select(song, queue.toList(), index)
        return ++nextId
    }

    @Synchronized fun take(id: Long): PlaybackQueueSnapshot? {
        if (id != nextId) return null
        return pending.also { pending = null }
    }

    @Synchronized fun publish(queue: List<Song>): Long {
        if (queue !== current) { current = queue; revision++ }
        return revision
    }

    @Synchronized fun read(id: Long): List<Song>? = current.takeIf { id == revision }

    @Synchronized fun reset() {
        pending = null
        nextId++
        current = emptyList()
        revision++
    }
}

internal val playbackQueues = PlaybackQueueTransfer()
