package com.glass.lisn.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.glass.lisn.EngineHub
import com.glass.lisn.data.DownloadManager
import com.glass.lisn.engine.HttpSourceConfig
import com.glass.lisn.engine.SearchResults
import com.glass.lisn.engine.dailyKeywords
import com.glass.lisn.model.LibraryFile
import com.glass.lisn.model.Settings
import com.glass.lisn.model.Song
import com.glass.lisn.model.SourcesSnapshot
import com.glass.lisn.model.UserPlaylist
import com.glass.lisn.player.PlayerClient
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class View(val label: String) {
    DISCOVER("首页"), SEARCH("搜索"), LIBRARY("音乐库"), MINE("我的"),
    PLAYLISTS("歌单"), DOWNLOADS("下载管理"), LOCAL("本地音乐"), RECENT("最近播放"),
    FAVORITES("我的收藏"), SOURCES("音源中心"), SETTINGS("设置");

    fun tab() = when (this) {
        LOCAL, DOWNLOADS, PLAYLISTS, RECENT, FAVORITES -> LIBRARY
        SOURCES, SETTINGS -> MINE
        else -> this
    }
}

/** 全局应用状态(对应桌面端 zustand store) */
class AppViewModel(app: Application) : AndroidViewModel(app) {

    val player = PlayerClient(app)

    private var screen by mutableStateOf(View.DISCOVER)
    private var returnTo = View.DISCOVER
    var activePlaylist by mutableStateOf<String?>(null)
    var view: View
        get() = screen
        set(value) {
            if (screen == value) return
            if (screen == View.PLAYLISTS) activePlaylist = null
            returnTo = if (value.tab() != value) screen.tab() else View.DISCOVER
            screen = value
            if (value == View.LIBRARY || value == View.LOCAL) refreshLibrary()
            if (value == View.SOURCES || value == View.MINE) refreshSources()
        }

    fun back() {
        if (nowPlayingOpen) nowPlayingOpen = false
        else if (view == View.PLAYLISTS && activePlaylist != null) activePlaylist = null
        else view = returnTo
    }

    fun openPlaylist(id: String) {
        view = View.PLAYLISTS
        activePlaylist = id
    }
    val history get() = EngineHub.history.recent
    val favorites get() = playlists.firstOrNull { it.id == "lisn-favorites" }?.songs.orEmpty()
    val customPlaylists get() = playlists.filterNot { it.id == "lisn-favorites" }
    var toast by mutableStateOf<String?>(null)
    var nowPlayingOpen by mutableStateOf(false)
    private var toastJob: Job? = null
    private val playlistLock = Mutex()

    // 搜索
    var keyword by mutableStateOf("")
    var results by mutableStateOf<List<Song>>(emptyList())
    var searching by mutableStateOf(false)
    var loadingMore by mutableStateOf(false)
    var hasMore by mutableStateOf(false)
    var page by mutableStateOf(1)
    var searched by mutableStateOf(false)
    var searchError by mutableStateOf<String?>(null)
    private val picPending = mutableSetOf<String>()
    private val picRequests = linkedMapOf<String, Song>()
    private var picJob: Job? = null
    private var searchJob: Job? = null
    private var searchVersion = 0L
    private var searchedKeyword = ""

    // 播放联动:UI 通过 player.playback / isPlaying 等 StateFlow collectAsState 观察

    // 音源 / 设置 / 歌单 / 下载 / 本地库
    var sources by mutableStateOf<SourcesSnapshot?>(null)
    var settings by mutableStateOf(EngineHub.settings.get())
    var playlists by mutableStateOf<List<UserPlaylist>>(emptyList())
    var library by mutableStateOf<List<LibraryFile>>(emptyList())
    var searchHistory by mutableStateOf(EngineHub.searchHistory.items)
    /** 下载队列流(UI 用 collectAsState 订阅) */
    val downloads get() = EngineHub.downloads.queue

    init {
        // 在后台初始化连接池和 TLS 环境，不在第一次点歌时占用解析预算；这里不会发送请求。
        viewModelScope.launch(Dispatchers.IO) { com.glass.lisn.engine.http.connectionPool }
        viewModelScope.launch(Dispatchers.IO) { EngineHub.history.load() }
        // 下载完成后自动刷新本地音乐列表
        viewModelScope.launch {
            var lastCompleted = -1
            EngineHub.downloads.queue.collect { list ->
                val done = list.count { it.status == com.glass.lisn.model.DownloadStatus.COMPLETED }
                if (done != lastCompleted) {
                    lastCompleted = done
                    library = DownloadManager.scanLibrary(getApplication())
                }
            }
        }
        player.connect()
        if (EngineHub.settings.retiredPin != null) showToast("原锁定音源当前不可用，已恢复自动选择")
        // 桌面歌词:上次开启且已有悬浮窗权限则自动恢复
        val s0 = EngineHub.settings.get()
        if (s0.desktopLyrics && com.glass.lisn.ui.overlay.DesktopLyricsOverlay.canOverlay(getApplication())) {
            com.glass.lisn.ui.overlay.DesktopLyricsOverlay.start(getApplication())
        }
        refreshSources()
        refreshPlaylists()
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val ready: suspend () -> Unit = {
                    EngineHub.rebuild()
                    withContext(Dispatchers.Main) { refreshSources() }
                }
                coroutineScope {
                    launch { EngineHub.registry.mf.loadAll(ready) }
                    launch {
                        EngineHub.registry.lx.loadAll(ready)
                    }
                }
                EngineHub.rebuild()
            }
            refreshSources()
        }
        if (settings.autoCheckUpdates) viewModelScope.launch {
            withContext(Dispatchers.IO) {
                runCatching { EngineHub.registry.mf.checkUpdates() }
                runCatching { EngineHub.registry.lx.checkUpdates() }
                EngineHub.rebuild()
            }
            refreshSources()
        }
    }

    fun showToast(msg: String) {
        toastJob?.cancel()
        toast = msg
        toastJob = viewModelScope.launch {
            delay(3200)
            if (toast == msg) toast = null
        }
    }

    // ---------- 搜索 ----------

    fun doSearch(kw: String? = null) {
        val k = (kw ?: keyword).trim()
        if (k.isEmpty()) return
        startSearch(k)
    }

    private fun startSearch(k: String, playFirst: Boolean = false) {
        val version = ++searchVersion
        searchJob?.cancel()
        picJob?.cancel()
        picJob = null
        picRequests.clear()
        picPending.clear()
        keyword = k
        searchedKeyword = k
        searching = true
        loadingMore = false
        searched = true
        searchError = null
        results = emptyList()
        page = 1
        hasMore = false
        searchJob = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { EngineHub.searchHistory.record(k) }
                if (version != searchVersion) return@launch
                searchHistory = EngineHub.searchHistory.items
                val r = EngineHub.registry.search(k, 1)
                ensureActive()
                if (version != searchVersion) return@launch
                results = r.songs
                hasMore = r.hasMore
                ensurePics(r.songs)
                if (playFirst) {
                    view = View.SEARCH
                    if (r.songs.isEmpty()) showToast("「$k」无结果")
                    else play(r.songs.first(), r.songs)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (version == searchVersion) {
                    searchError = e.message ?: e.toString()
                    if (playFirst) showToast("播放失败:$searchError")
                }
            } finally {
                if (version == searchVersion) searching = false
            }
        }
    }

    fun loadMore() {
        if (searchedKeyword.isEmpty() || searching || loadingMore || !hasMore) return
        val version = searchVersion
        val k = searchedKeyword
        val nextPage = page + 1
        loadingMore = true
        searchJob = viewModelScope.launch {
            try {
                val r = EngineHub.registry.search(k, nextPage)
                ensureActive()
                if (version != searchVersion) return@launch
                // Use the current list after the request, preserving covers loaded meanwhile.
                results = SearchResults.merge(results, r.songs)
                hasMore = r.hasMore
                page = r.page
                ensurePics(results)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                if (version == searchVersion) hasMore = false
            } finally {
                if (version == searchVersion) loadingMore = false
            }
        }
    }

    /** Keep at most four cover requests active; publish one result-list update per batch. */
    private fun ensurePics(songs: List<Song>) {
        for (s in songs.take(60)) {
            if (!s.key.startsWith("local:") && s.picUrl.isNullOrEmpty() && picPending.add(s.key)) picRequests[s.key] = s
        }
        if (picJob?.isActive == true || picRequests.isEmpty()) return
        val version = searchVersion
        picJob = viewModelScope.launch {
            while (picRequests.isNotEmpty()) {
                val batch = picRequests.values.take(4)
                batch.forEach { picRequests.remove(it.key) }
                val covers = coroutineScope {
                    batch.map { song ->
                        async {
                            try {
                                EngineHub.registry.getPic(song)?.let { song.key to it }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                null
                            }
                        }
                    }.awaitAll().filterNotNull().toMap()
                }
                ensureActive()
                if (version != searchVersion) return@launch
                results = SearchResults.withCovers(results, covers)
                batch.forEach { picPending.remove(it.key) }
            }
        }
    }

    // ---------- 播放 ----------

    fun play(song: Song, list: List<Song> = results) {
        player.play(song, list.ifEmpty { listOf(song) })
        ensurePics(listOf(song))
    }

    fun playLocal(f: LibraryFile) {
        val items = library.map { it.localSong() }
        val song = f.localSong()
        player.play(song, items.ifEmpty { listOf(song) })
    }

    private fun LibraryFile.localSong() = Song("local:$uri", name, artist, album = if (isFlac) "FLAC" else "MP3")

    fun toggleLike(song: Song) = playlistOperation({ EngineHub.playlists.toggleLike(song) }) {
        showToast(if (it) "已加入我的收藏" else "已取消收藏")
    }

    fun clearRecent() {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { EngineHub.history.clear() }.isSuccess }
            showToast(if (ok) "已清空最近播放" else "未能清空播放记录")
        }
    }

    // ---------- 音源 ----------

    fun refreshSources() {
        sources = EngineHub.registry.snapshot()
    }

    private fun sourceChange(
        operation: suspend () -> Pair<Boolean, String>,
        onDone: (Boolean, String) -> Unit = { _, text -> if (text.isNotBlank()) showToast(text) }
    ) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    val result = operation()
                    EngineHub.rebuild()
                    result
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { false to "保存音源设置失败，请检查本地存储" }
            }
            refreshSources()
            onDone(result.first, result.second)
        }
    }

    fun enableLxPack(done: (String) -> Unit) = sourceChange({
        val manager = EngineHub.registry.lx
        val selected = manager.entries.filter { it.id.startsWith("pack-") }
        var count = 0
        for (entry in selected) {
            if (manager.providerFor(entry) != null) { count++; continue }
            manager.setEnabled(entry.id,true)
            if (manager.reload(entry.id).first) count++
        }
        (count > 0) to "LX 扩展已加载 $count / ${selected.size}，播放需实际验证"
    }, {_,message -> done(message)})

    fun enableSubscription(done: (String) -> Unit) = sourceChange({
        val manager = EngineHub.registry.mf
        val selected = manager.entries.filter { it.id.startsWith("sub-") }
        var count = 0
        for (entry in selected) {
            if (manager.providerFor(entry) != null) { count++; continue }
            manager.setEnabled(entry.id,true)
            if (manager.reload(entry.id).first) count++
        }
        (count > 0) to "检索插件已加载 $count / ${selected.size}，播放需实际验证"
    }, {_,message -> done(message)})

    fun setMfEnabled(id: String, enabled: Boolean) = sourceChange({
        EngineHub.registry.mf.setEnabled(id, enabled)
        if (enabled) EngineHub.registry.mf.reload(id) else true to "已停用插件"
    })

    fun setLxEnabled(id: String, enabled: Boolean) = sourceChange({
        EngineHub.registry.lx.setEnabled(id, enabled)
        if (enabled) EngineHub.registry.lx.reload(id) else true to "已停用脚本"
    })

    fun addLxScript(name: String, url: String, onDone: (String) -> Unit) =
        sourceChange({ EngineHub.registry.lx.addCustom(name, url) }) { _, detail -> onDone(detail) }

    fun upgradeLx(id: String, onDone: (Boolean, String) -> Unit) =
        sourceChange({ EngineHub.registry.lx.upgrade(id) }, onDone)

    fun upgradeMf(id: String, onDone: (Boolean, String) -> Unit) =
        sourceChange({ EngineHub.registry.mf.upgrade(id) }, onDone)

    fun rollbackLx(id: String) = sourceChange({ EngineHub.registry.lx.rollback(id) })
    fun rollbackMf(id: String) = sourceChange({ EngineHub.registry.mf.rollback(id) })

    fun checkUpdates(onDone: () -> Unit) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                try {
                    EngineHub.registry.mf.checkUpdates()
                    EngineHub.registry.lx.checkUpdates()
                }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* Keep cached sources if the update server is unavailable. */ }
                EngineHub.rebuild()
            }
            refreshSources()
            onDone()
        }
    }

    fun setMode(mode: String) {
        if (mode == "manual" && settings.pinnedProviderId == null) {
            view = View.SOURCES
            showToast("请选择要锁定的音源")
            return
        }
        pinSource(if (mode == "manual") settings.pinnedProviderId else null)
    }

    fun pinSource(id: String?) {
        if (id != null && com.glass.lisn.engine.SourcePolicy.invalidPin(id)) {
            showToast("仅支持锁定播放源")
            return
        }
        settings = EngineHub.settings.patch(EngineHub.settings.get().copy(
            mode = if (id == null) "auto" else "manual", pinnedProviderId = id
        ))
        EngineHub.registry.mode = settings.mode
        player.setPinned(id)
        refreshSources()
        showToast(if (id == null) "已恢复自动选择" else "已锁定音源")
    }

    fun setHttpEnabled(id: String, enabled: Boolean) {
        val tpls = EngineHub.loadTemplates().map {
            if (it.id == id) it.copy(enabled = enabled) else it
        }
        EngineHub.saveTemplates(tpls)
        EngineHub.rebuild()
        refreshSources()
    }

    fun addHttpTemplate(name: String, urlTemplate: String, onDone: (String) -> Unit) {
        if (name.isBlank() || !urlTemplate.contains("{source}") || !urlTemplate.contains("{songId}")) {
            onDone("模板需包含 {source} 与 {songId} 占位符")
            return
        }
        val tpls = EngineHub.loadTemplates() + HttpSourceConfig(
            id = "http-" + System.currentTimeMillis().toString(36),
            name = name.trim(),
            urlTemplate = urlTemplate.trim(),
            platforms = listOf("kw", "kg", "tx", "wy"),
            qualities = listOf("320k", "128k")
        )
        EngineHub.saveTemplates(tpls)
        EngineHub.rebuild()
        refreshSources()
        onDone("已添加 HTTP 音源模板")
    }

    fun testSource(id: String, onDone: (Boolean, String) -> Unit) {
        viewModelScope.launch {
            val p = EngineHub.registry.providers.find { it.id == id }
            if (p == null) { onDone(false, "未找到音源"); return@launch }
            try {
                val (ok, detail) = withContext(Dispatchers.IO) { p.test() }
                onDone(ok, detail)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                onDone(false, e.message ?: e.toString())
            }
            refreshSources()
        }
    }

    // ---------- 设置 ----------

    fun patchSettings(p: Settings) {
        val changed = p.quality != settings.quality
        settings = EngineHub.settings.patch(p)
        EngineHub.registry.mode = settings.mode
        if (changed) player.qualityChanged()
    }

    // ---------- 歌单 ----------

    private fun <T> playlistOperation(
        operation: () -> T,
        failed: (String) -> Unit = { showToast(it) },
        done: (T) -> Unit = {}
    ) {
        viewModelScope.launch {
            playlistLock.withLock {
                try {
                    val (result, next) = withContext(Dispatchers.IO) {
                        operation() to EngineHub.playlists.list()
                    }
                    playlists = next
                    done(result)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { failed("歌单操作失败，请检查文件与可用空间") }
            }
        }
    }

    fun refreshPlaylists() = playlistOperation({ Unit })

    fun createPlaylist(name: String, onDone: (UserPlaylist) -> Unit) =
        playlistOperation({ EngineHub.playlists.create(name) }, done = onDone)

    fun createPlaylistWithSong(name: String, song: Song) =
        playlistOperation({ EngineHub.playlists.create(name, initialSongs = listOf(song)) }) { showToast("已加入歌单") }

    fun exportPlaylistJson(id: String, onDone: (String) -> Unit) =
        playlistOperation({ EngineHub.playlists.exportJson(id) }) { text ->
            if (text == null) showToast("导出失败") else onDone(text)
        }

    fun importPlaylistJson(text: String, onResult: (String?) -> Unit) =
        playlistOperation({ EngineHub.playlists.importJson(text) }, failed = onResult) { (ok, message) ->
            if (ok) showToast(message)
            onResult(if (ok) null else message)
        }

    fun renamePlaylist(id: String, name: String) = playlistOperation({ EngineHub.playlists.rename(id, name) })
    fun deletePlaylist(id: String) = playlistOperation({ EngineHub.playlists.delete(id) })

    fun addSongToPlaylist(id: String, song: Song) =
        playlistOperation({ EngineHub.playlists.addSong(id, song) }) { showToast(it.second) }

    fun removeSongFromPlaylist(id: String, songKey: String) =
        playlistOperation({ EngineHub.playlists.removeSong(id, songKey) })

    fun saveSearchToPlaylist(name: String, list: List<Song> = results) {
        if (list.isEmpty()) return
        val query = keyword
        playlistOperation({ EngineHub.playlists.saveFromSearch(name, query, list) }) {
            showToast("已保存「$name」(${list.size} 首)")
        }
    }

    // ---------- 下载 ----------

    fun enqueueDownload(song: Song) {
        if (song.key.startsWith("local:")) { showToast("歌曲已在本机"); return }
        EngineHub.downloads.enqueue(song, settings.quality)
        showToast("已加入下载队列(${settings.quality})")
    }

    fun cancelDownload(id: String) = EngineHub.downloads.cancel(id)
    fun retryDownload(id: String) = EngineHub.downloads.retry(id)
    fun removeDownload(id: String) = EngineHub.downloads.remove(id)
    fun clearFinishedDownloads() = EngineHub.downloads.clearFinished()

    // ---------- 本地库 ----------

    /** 每日推荐一键播放:搜索关键词并直接播放首曲(入队整页结果) */
    fun playKeyword(kw: String) {
        val k = kw.trim()
        if (k.isNotEmpty()) startSearch(k, playFirst = true)
    }

    fun removeSearchHistory(kw: String) {
        EngineHub.searchHistory.remove(kw)
        searchHistory = EngineHub.searchHistory.items
    }

    fun clearSearchHistory() {
        EngineHub.searchHistory.clear()
        searchHistory = emptyList()
    }

    fun refreshLibrary() {
        viewModelScope.launch {
            library = DownloadManager.scanLibrary(getApplication())
        }
    }

    override fun onCleared() {
        player.close()
        super.onCleared()
    }
}
