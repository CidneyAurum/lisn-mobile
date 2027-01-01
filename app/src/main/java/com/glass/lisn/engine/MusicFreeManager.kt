package com.glass.lisn.engine

import android.content.Context
import com.glass.lisn.data.SafeStorage
import com.glass.lisn.model.MfEntrySnap
import com.glass.lisn.model.Song
import com.glass.lisn.model.SongOrigin
import com.glass.lisn.model.SourceCaps
import com.glass.lisn.model.SourceHealth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File

@Serializable
data class MfSourceEntry(
    val id: String,
    val name: String,
    val platform: String,
    val enabled: Boolean,
    val file: String,
    val repo: String,
    val branch: String,
    val rawUrl: String,
    val jsdelivrUrl: String,
    val version: String? = null,
    val remoteDate: String? = null
)

/** keep-alive 的 MusicFree 插件源(搜索走各平台官方接口,取流走后端) */
val DEFAULT_MF_SOURCES = listOf(
    MfSourceEntry("xiaowo", "小蜗音乐(酷我)", "kw", true, "Music_Free/xiaowo.js", "Huibq/keep-alive", "master",
        "https://raw.githubusercontent.com/Huibq/keep-alive/master/Music_Free/xiaowo.js",
        "https://fastly.jsdelivr.net/gh/Huibq/keep-alive@master/Music_Free/xiaowo.js"),
    MfSourceEntry("xiaogou", "小蜗·狗(酷狗)", "kg", true, "Music_Free/xiaogou.js", "Huibq/keep-alive", "master",
        "https://raw.githubusercontent.com/Huibq/keep-alive/master/Music_Free/xiaogou.js",
        "https://fastly.jsdelivr.net/gh/Huibq/keep-alive@master/Music_Free/xiaogou.js"),
    MfSourceEntry("xiaoqiu", "小秋音乐(QQ音乐)", "tx", true, "Music_Free/xiaoqiu.js", "Huibq/keep-alive", "master",
        "https://raw.githubusercontent.com/Huibq/keep-alive/master/Music_Free/xiaoqiu.js",
        "https://fastly.jsdelivr.net/gh/Huibq/keep-alive@master/Music_Free/xiaoqiu.js"),
    MfSourceEntry("xiaoyun", "小芸音乐(网易云)", "wy", true, "Music_Free/xiaoyun.js", "Huibq/keep-alive", "master",
        "https://raw.githubusercontent.com/Huibq/keep-alive/master/Music_Free/xiaoyun.js",
        "https://fastly.jsdelivr.net/gh/Huibq/keep-alive@master/Music_Free/xiaoyun.js"),
    MfSourceEntry("xiaomi", "小蜜音乐(咪咕)", "mg", false, "Music_Free/xiaomi.js", "Huibq/keep-alive", "master",
        "https://raw.githubusercontent.com/Huibq/keep-alive/master/Music_Free/xiaomi.js",
        "https://fastly.jsdelivr.net/gh/Huibq/keep-alive@master/Music_Free/xiaomi.js")
)

class MusicFreeManager(context: Context) {

    private val dir = File(context.filesDir, "mf-sources").apply { mkdirs() }
    private val configFile = File(dir, "mf-config.json")

    @Volatile var entries: List<MfSourceEntry> = emptyList()
        private set
    private val slots = ScriptSlots<MusicFreeHost>(dir, "mf-")
    private val subscription = context.assets.open("musicfree-subscription.json").bufferedReader().use {
        MusicSubscription.decode(it.readText())
    }

    @Synchronized
    fun init() {
        val loaded = SafeStorage.read(configFile, ::decodeConfig)?.entries
        val list = (loaded?.takeIf { it.isNotEmpty() } ?: DEFAULT_MF_SOURCES).toMutableList()
        for (d in DEFAULT_MF_SOURCES) if (list.none { it.id == d.id }) list += d
        for (preset in subscription.entries()) {
            val i = list.indexOfFirst { it.id == preset.id }
            if (i == -1) list.add(preset) else list[i] = preset.copy(enabled = list[i].enabled)
        }
        entries = list
        save()
    }

    @Serializable
    private data class MfConfig(val entries: List<MfSourceEntry>)

    private fun decodeConfig(raw: String) = json.decodeFromString(MfConfig.serializer(), raw)

    @Synchronized
    private fun save() {
        SafeStorage.write(configFile, json.encodeToString(MfConfig.serializer(), MfConfig(entries)), ::decodeConfig)
    }


    private suspend fun fetchCode(entry: MfSourceEntry): String = withContext(Dispatchers.IO) {
        var lastErr: Throwable? = null
        for (u in listOf(entry.rawUrl, entry.jsdelivrUrl)) {
            try {
                val text = httpGetText(u, headers = mapOf("User-Agent" to "LISN-Android/0.1"), timeoutMs = 16000)
                if (text.length !in 40..2_097_152) throw RuntimeException("内容无效")
                subscription.verify(entry.id,text)
                return@withContext text
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { lastErr = e }
        }
        throw lastErr ?: RuntimeException("下载插件脚本失败")
    }

    suspend fun loadAll(onReady: suspend () -> Unit = {}): Pair<List<String>, List<Pair<String, String>>> {
        val ok = mutableListOf<String>()
        val failed = mutableListOf<Pair<String, String>>()
        for (entry in entries) {
            if (!entry.enabled || slots.host(entry.id) != null) continue
            val (success, message) = reload(entry.id)
            if (success) ok += entry.id else failed += entry.id to message
            onReady()
        }
        return ok to failed
    }

    @Synchronized
    fun setEnabled(id: String, enabled: Boolean) {
        entries = entries.map { if (it.id == id) it.copy(enabled = enabled) else it }
        if (!enabled) slots.disable(id)
        save()
    }

    fun canRollback(id: String) = slots.canRollback(id)
    fun loadFailed(id: String) = slots.failed(id)
    suspend fun upgrade(id: String) = change(id, ScriptAction.UPGRADE)
    suspend fun rollback(id: String) = change(id, ScriptAction.ROLLBACK)
    suspend fun reload(id: String) = change(id, ScriptAction.LOAD)

    private suspend fun change(id: String, action: ScriptAction): Pair<Boolean, String> {
        val entry = entries.find { it.id == id && it.enabled } ?: return false to "请先启用该音源"
        return try {
            val selected = slots.install(id, action, { fetchCode(entry) }) { code ->
                subscription.verify(id,code)
                val candidate = MusicFreeHost(id, entry.name)
                try { candidate.load(code); candidate }
                catch (e: Throwable) { candidate.close(); throw e }
            }
            synchronized(this) {
                entries = entries.map { if (it.id == id) it.copy(version = selected.version) else it }
                save()
            }
            true to if (action == ScriptAction.ROLLBACK) "已恢复上一版本" else "已加载并验证脚本接口"
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            false to if (slots.host(id) != null) "更新失败，保留当前音源" else "音源未就绪，请检查脚本或回退"
        }
    }

    suspend fun checkUpdates() {
        for (entry in entries) {
            if (!entry.enabled || entry.repo.isEmpty()) continue
            try {
                val u = "https://api.github.com/repos/${entry.repo}/commits?path=" +
                    java.net.URLEncoder.encode(entry.file, "UTF-8") + "&per_page=1"
                val text = httpGetText(u, headers = mapOf("Accept" to "application/vnd.github+json"), timeoutMs = 10000)
                val arr = jsonToJsonNative(json.parseToJsonElement(text)) as? List<*> ?: continue
                val first = arr.firstOrNull() as? Map<*, *> ?: continue
                val commit = first["commit"] as? Map<*, *> ?: continue
                val date = str(commit["committer"]?.let { (it as? Map<*, *>)?.get("date") })
                    ?: str(commit["author"]?.let { (it as? Map<*, *>)?.get("date") }) ?: continue
                synchronized(this) { entries = entries.map { if (it.id == entry.id) it.copy(remoteDate = date) else it } }
            } catch (_: Throwable) { /* 下次再查 */ }
        }
        save()
    }

    fun snapEntries(): List<MfEntrySnap> = entries.map {
        MfEntrySnap(
            id = it.id, name = it.name, platform = it.platform, enabled = it.enabled,
            repo = it.repo, version = slots.host(it.id)?.version ?: it.version,
            remoteDate = it.remoteDate, canRollback = slots.canRollback(it.id), loadFailed = slots.failed(it.id)
        )
    }

    /** 生成该插件的 Provider(未加载返回 null) */
    fun providerFor(entry: MfSourceEntry): SourceProvider? {
        val host = slots.host(entry.id) ?: return null
        return MfProvider(entry, host, this)
    }

    class MfProvider(
        private val entry: MfSourceEntry,
        private val host: MusicFreeHost,
        private val manager: MusicFreeManager
    ) : SourceProvider {
        override val id = "mf:${entry.id}"
        override val name = entry.name
        override val kind = "musicfree-plugin"
        override val canMatchLegacy = entry.id.startsWith("sub-") && manager.subscription.plugins.any { it.id == entry.id }
        override val caps = SourceCaps(platforms = listOf(entry.platform), qualities = listOf("320k", "128k"), supportsSearch = true)
        override val health = SourceHealth(status = "ok")

        override suspend fun search(keyword: String, page: Int): List<Song> {
            val t0 = System.currentTimeMillis()
            return try {
                val (isEnd, items) = manager.slots.withHost(entry.id) { it.searchMusic(keyword, page) }
                markOk(System.currentTimeMillis() - t0)
                items.mapNotNull { it0 ->
                    val it = it0
                    val name = str(it["title"]) ?: str(it["name"]) ?: return@mapNotNull null
                    val artist = str(it["artist"]) ?: "未知歌手"
                    val songId = MusicSubscription.trackId(it,entry.platform).takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                    Song(
                        key = (name + "|" + artist.split("/").first()).lowercase(),
                        name = name, artist = artist,
                        album = str(it["album"]),
                        durationMs = (num(it["duration"])?.times(1000))?.toLong(),
                        origins = listOf(SongOrigin(
                            providerId = id, platform = entry.platform, songId = songId,
                            hash = if (entry.platform == "kg") songId else null,
                            copyrightId = if (entry.platform == "mg") songId else null,
                            extra = mapOf("__mfItem" to json.encodeToString(
                                kotlinx.serialization.json.JsonElement.serializer(), anyToJsonElement(it)
                            ))
                        )),
                        picUrl = str(it["artwork"])
                    )
                }
            } catch (e: Throwable) {
                markFail(e)
                android.util.Log.w("LisnResolve", "FAIL ${id} search p=$page ${e.javaClass.simpleName}")
                emptyList()
            }
        }

        override suspend fun resolveUrl(origin: SongOrigin, quality: String) = resolve(origin,quality,null)
        override suspend fun resolveSong(origin: SongOrigin, quality: String, song: Song) = resolve(origin,quality,song)
        private suspend fun resolve(origin: SongOrigin, quality: String, song: Song?): String {
            val native = origin.extra["__mfItem"]?.takeIf { origin.providerId == id }
            val item = if (native != null) {
                jsonToJsonNative(json.parseToJsonElement(native)) as? Map<*,*>
            } else if (canMatchLegacy && song != null && entry.platform == origin.platform) {
                val items = manager.slots.withHost(entry.id) { it.searchMusic(song.name + " " + song.artist,1).second }
                MusicSubscription.match(items,origin,song)
            } else null
            if (item == null) throw RuntimeException("缺少与当前曲目匹配的插件条目")
            // MusicFree quality: low=128k high=320k super=flac
            val q = when (quality) { "flac" -> "super"; "320k" -> "high"; else -> "low" }
            val t0 = System.currentTimeMillis()
            try {
                val url = manager.slots.withHost(entry.id) { it.resolveUrl(item, q) }
                markOk(System.currentTimeMillis() - t0)
                return url
            } catch (e: Throwable) { markFail(e); throw e }
        }

        override suspend fun getLyric(origin: SongOrigin): String? {
            val itemJson = origin.extra["__mfItem"] ?: return null
            val item = jsonToJsonNative(json.parseToJsonElement(itemJson)) as? Map<*, *> ?: return null
            return manager.slots.withHost(entry.id) { it.getLyric(item) }
        }

        override suspend fun test(): Pair<Boolean, String> = try {
            val (isEnd, items) = manager.slots.withHost(entry.id) { it.searchMusic("晴天", 1) }
            (items.isNotEmpty()) to "搜索返回 ${items.size} 条"
        } catch (e: Throwable) {
            false to (e.message ?: e.toString())
        }
    }
}
