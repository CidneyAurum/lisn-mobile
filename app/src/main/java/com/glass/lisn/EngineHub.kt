package com.glass.lisn

import android.app.Application
import com.glass.lisn.data.DownloadManager
import com.glass.lisn.data.SearchHistoryStore
import com.glass.lisn.data.PlaylistStore
import com.glass.lisn.data.SettingsStore
import com.glass.lisn.data.ListeningHistory
import com.glass.lisn.data.SafeStorage
import com.glass.lisn.engine.HttpSourceConfig
import com.glass.lisn.engine.SourceRegistry
import com.glass.lisn.engine.json
import kotlinx.serialization.Serializable

/** 引擎中枢:全局单例聚合注册表、设置、歌单、下载 */
object EngineHub {
    lateinit var registry: SourceRegistry
        private set
    lateinit var settings: SettingsStore
        private set
    lateinit var playlists: PlaylistStore
        private set
    lateinit var downloads: DownloadManager
        private set
    lateinit var searchHistory: SearchHistoryStore
        private set
    lateinit var history: ListeningHistory
        private set

    private val templatesFile by lazy { java.io.File(registryDir(), "http-templates.json") }

    private fun registryDir(): java.io.File = java.io.File(AppContextHolder.get().filesDir, "engine").apply { mkdirs() }

    @Serializable
    private data class TemplatesFile(val templates: List<HttpSourceConfig>)

    fun loadTemplates(): List<HttpSourceConfig> =
        SafeStorage.read(templatesFile, ::decodeTemplates)?.templates.orEmpty()

    private fun decodeTemplates(text: String) = json.decodeFromString(TemplatesFile.serializer(), text)

    fun saveTemplates(templates: List<HttpSourceConfig>) {
        SafeStorage.write(templatesFile, json.encodeToString(TemplatesFile.serializer(), TemplatesFile(templates)), ::decodeTemplates)
    }

    fun rebuild() {
        registry.rebuild(loadTemplates())
    }

    fun init(app: Application) {
        AppContextHolder.init(app)
        settings = SettingsStore(app)
        playlists = PlaylistStore(app)
        registry = SourceRegistry(app)
        registry.mf.init()
        registry.lx.init()
        registry.mode = settings.get().mode
        downloads = DownloadManager(app) { registry }
        searchHistory = SearchHistoryStore(app)
        history = ListeningHistory(java.io.File(app.filesDir, "recent.json"))
        rebuild()
    }
}

/** 获取全局 Context 的简单容器 */
object AppContextHolder {
    lateinit var app: Application
        private set

    fun init(app: Application) { this.app = app }

    fun get(): Application = app
}
