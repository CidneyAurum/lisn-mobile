package com.glass.lisn.engine.lx

import android.content.Context
import com.glass.lisn.data.SafeStorage
import android.util.Log
import com.glass.lisn.engine.SourceProvider
import com.glass.lisn.engine.ScriptAction
import com.glass.lisn.engine.ScriptSlots
import com.glass.lisn.engine.json
import com.glass.lisn.engine.str
import com.glass.lisn.engine.withTimeoutMs
import com.glass.lisn.model.SongOrigin
import com.glass.lisn.model.Song
import com.glass.lisn.engine.SourcePolicy
import com.glass.lisn.engine.jsonToJsonNative
import java.security.MessageDigest
import com.glass.lisn.model.SourceCaps
import com.glass.lisn.model.SourceHealth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File

@Serializable
data class LxSourceEntry(
    val id: String,
    val name: String,
    val rawUrl: String,
    val jsdelivrUrl: String? = null,
    val repo: String? = null,
    val file: String? = null,
    val branch: String? = null,
    val enabled: Boolean,
    val localVersion: String? = null,
    val remoteDate: String? = null,
    val reviewedRevision: String? = null
)

/** 桌面端同款默认 lx 源 */
val DEFAULT_LX_SOURCES = listOf(
    LxSourceEntry("huibq", "Huibq 音源", enabled = true, repo = "Huibq/keep-alive", file = "render_api.js", branch = "master",
        rawUrl = "https://raw.githubusercontent.com/Huibq/keep-alive/master/render_api.js",
        jsdelivrUrl = "https://fastly.jsdelivr.net/gh/Huibq/keep-alive@master/render_api.js"),
    LxSourceEntry("qdy", "全豆要聚合音源", enabled = true, repo = "pdone/lx-music-source", file = "qdy/latest.js", branch = "main",
        rawUrl = "https://raw.githubusercontent.com/pdone/lx-music-source/main/qdy/latest.js",
        jsdelivrUrl = "https://fastly.jsdelivr.net/gh/pdone/lx-music-source@main/qdy/latest.js"),
    LxSourceEntry("changqing", "长青 SVIP 音源", enabled = true, repo = "pdone/lx-music-source", file = "changqing/latest.js", branch = "main",
        rawUrl = "https://raw.githubusercontent.com/pdone/lx-music-source/main/changqing/latest.js",
        jsdelivrUrl = "https://fastly.jsdelivr.net/gh/pdone/lx-music-source@main/changqing/latest.js"),
    LxSourceEntry("huanyin", "幻音音源", enabled = true, repo = "pdone/lx-music-source", file = "huanyin/latest.js", branch = "main",
        rawUrl = "https://raw.githubusercontent.com/pdone/lx-music-source/main/huanyin/latest.js",
        jsdelivrUrl = "https://fastly.jsdelivr.net/gh/pdone/lx-music-source@main/huanyin/latest.js"),
    LxSourceEntry("juhe", "聚合 API 音源", enabled = true, repo = "pdone/lx-music-source", file = "juhe/latest.js", branch = "main",
        rawUrl = "https://raw.githubusercontent.com/pdone/lx-music-source/main/juhe/latest.js",
        jsdelivrUrl = "https://fastly.jsdelivr.net/gh/pdone/lx-music-source@main/juhe/latest.js"),
)

/** lx 源歌曲定位:musicInfo 结构由 origin 组装(kg 用 hash,mg 用 copyrightId) */
fun buildMusicInfo(origin: SongOrigin, song: Song? = null): Map<String, Any?> {
    val raw = origin.extra["__mfItem"]?.let {
        runCatching { jsonToJsonNative(json.parseToJsonElement(it)) as? Map<*, *> }.getOrNull()
    }
    fun field(name: String) = raw?.get(name)?.takeIf { it is String || it is Number }?.toString()?.takeIf { it.isNotBlank() }
    val mid = if (origin.platform == "tx") field("songmid") ?: field("mid") ?: origin.songId else origin.songId
    val mi = mutableMapOf<String, Any?>("songmid" to mid, "source" to origin.platform)
    if (origin.platform == "kg") mi["hash"] = origin.hash ?: field("hash") ?: origin.songId
    if (origin.platform == "mg") mi["copyrightId"] = origin.copyrightId ?: field("copyrightId") ?: origin.songId
    if (song != null) {
        val id = field("id") ?: origin.songId
        mi.putAll(mapOf("name" to song.name, "singer" to song.artist, "albumName" to song.album.orEmpty(),
            "album" to song.album.orEmpty(), "id" to id, "mid" to mid, "songId" to id, "durationMs" to song.durationMs))
        if (origin.platform == "kw") mi["rid"] = mid
        if (origin.platform == "tx") {
            val qq = mapOf("mid" to mid, "songid" to id.takeIf { it.all(Char::isDigit) })
            mi["meta"] = qq + ("qq" to qq)
            mi["strMediaMid"] = field("strMediaMid") ?: field("mediaId") ?: mid
        }
    }
    return mi
}

class LxSourceManager(context: Context) {

    private val dir = File(context.filesDir, "lx-sources").apply { mkdirs() }
    private val configFile = File(dir, "lx-config.json")

    @Serializable
    data class Persist(val entries: List<LxSourceEntry> = emptyList())

    @Volatile var entries: List<LxSourceEntry> = emptyList()
        private set
    private val slots = ScriptSlots<LxScriptHost>(dir)
    private var retained = emptyList<LxSourceEntry>()
    private val presets = ReviewedLx.read(context)

    @Synchronized
    fun init() {
        val loaded = SafeStorage.read(configFile, ::decodeConfig)?.entries
        val list = (loaded?.takeIf { it.isNotEmpty() } ?: DEFAULT_LX_SOURCES).toMutableList()
        for (d in DEFAULT_LX_SOURCES) if (list.none { it.id == d.id }) list += d
        for (row in presets) {
            val i = list.indexOfFirst { it.id == row.id }
            if (i < 0) list.add(row.asEntry()) else list[i] = row.asEntry().copy(enabled = list[i].enabled)
        }
        val (inactive,active) = list.partition { "lx:" + it.id in SourcePolicy.retired || SourcePolicy.blockedUrl(it.rawUrl) }
        retained = inactive
        entries = active
        save()
    }

    private fun decodeConfig(raw: String) = json.decodeFromString(Persist.serializer(), raw)

    @Synchronized
    private fun save() {
        SafeStorage.write(configFile, json.encodeToString(Persist.serializer(), Persist(entries + retained)), ::decodeConfig)
    }


    private suspend fun fetchCode(entry: LxSourceEntry): String = withContext(Dispatchers.IO) {
        var lastErr: Throwable? = null
        for (u in listOfNotNull(entry.rawUrl, entry.jsdelivrUrl)) {
            try {
                val text = com.glass.lisn.engine.httpGetText(u, headers = mapOf("User-Agent" to "LISN-Android/0.1"), timeoutMs = 16000)
                if (text.startsWith("404") || text.length !in 40..2_097_152) throw RuntimeException("内容无效")
                presets.firstOrNull { it.id == entry.id }?.verify(text)
                return@withContext text
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { lastErr = e }
        }
        throw lastErr ?: RuntimeException("下载脚本失败")
    }

    private fun parseMeta(code: String): Pair<String?, String?> {
        val head = code.take(600)
        val name = Regex("@name\\s+([^\\r\\n*]+)").find(head)?.groupValues?.get(1)?.trim()
        val ver = Regex("@version\\s+([^\\r\\n*]+)").find(head)?.groupValues?.get(1)?.trim()
        return name to ver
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
        if (enabled && ("lx:$id" in SourcePolicy.retired ||
                entries.any { it.id == id && SourcePolicy.blockedUrl(it.rawUrl) })) return
        entries = entries.map { if (it.id == id) it.copy(enabled = enabled) else it }
        if (!enabled) slots.disable(id)
        save()
    }

    fun canRollback(id: String) = slots.canRollback(id)
    fun loadFailed(id: String) = slots.failed(id)
    suspend fun upgrade(id: String) = change(id, ScriptAction.UPGRADE)
    suspend fun rollback(id: String) = change(id, ScriptAction.ROLLBACK)
    suspend fun reload(id: String) = change(id, ScriptAction.LOAD)

    private val reviewed = "d078706ccc26956d9141044c6e5195ba8e833958"
    suspend fun refreshReviewedSnapshot(): Boolean = withContext(Dispatchers.IO) {
        val entry = entries.firstOrNull { it.id == "qdy" && it.enabled && it.repo == "pdone/lx-music-source" }
            ?: return@withContext false
        val previous = hostFor("qdy") ?: return@withContext false
        if (entry.reviewedRevision == reviewed) return@withContext false
        val file = File(dir, "scripts/qdy.js")
        fun digest(content: ByteArray) = MessageDigest.getInstance("SHA-256").digest(content)
            .joinToString("") { "%02x".format(it) }
        val old = "213f73232562b528826dd97601e74212b517014e06fd614b28d8d8aa0dda400c"
        try {
            if (!file.isFile || digest(file.readBytes()) != old) return@withContext false
            val code = com.glass.lisn.engine.httpGetText(
                "https://raw.githubusercontent.com/pdone/lx-music-source/$reviewed/qdy/latest.js", timeoutMs = 8000)
            if (digest(code.toByteArray()) != "ee8470a3752be598b1215209b6f4ffd7fd53af67d54a8b458cebe110e5610911" ||
                previous !== hostFor("qdy") || digest(file.readBytes()) != old) return@withContext false
            change("qdy", ScriptAction.UPGRADE, code).first
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (_: Exception) { false }
    }

    private suspend fun change(id: String, action: ScriptAction, verified: String? = null): Pair<Boolean, String> {
        if ("lx:$id" in SourcePolicy.retired) return false to "此来源已归档或下架"
        val entry = entries.find { it.id == id && it.enabled } ?: return false to "请先启用该音源"
        return try {
            var version: String? = null
            if (SourcePolicy.blockedUrl(entry.rawUrl)) return false to "此来源已归档或下架"
            slots.install(id, action, { verified ?: fetchCode(entry) }) { code ->
                presets.firstOrNull { it.id == id }?.verify(code)
                val (name, metaVersion) = parseMeta(code)
                val candidate = LxScriptHost(id, name ?: entry.name, metaVersion)
                version = metaVersion
                try { candidate.run(code); candidate }
                catch (e: Throwable) { candidate.close(); throw e }
            }
            synchronized(this) {
                entries = entries.map {
                    if (it.id == id) it.copy(localVersion = version, reviewedRevision =
                        if (id == "qdy" && (verified != null || action == ScriptAction.ROLLBACK)) reviewed else it.reviewedRevision)
                    else it
                }
                save()
            }
            true to if (action == ScriptAction.ROLLBACK) "已恢复上一版本" else "已加载并验证脚本接口"
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            false to if (slots.host(id) != null) "更新失败，保留当前音源" else "音源未就绪，请检查脚本或回退"
        }
    }

    fun hostFor(id: String): LxScriptHost? = slots.host(id)

    fun providerFor(entry: LxSourceEntry): SourceProvider? {
        val host = slots.host(entry.id) ?: return null
        return LxProvider(entry, host, this)
    }

    class LxProvider(
        private val entry: LxSourceEntry,
        private val host: LxScriptHost,
        private val manager: LxSourceManager
    ) : SourceProvider {
        override val id = "lx:${entry.id}"
        override val name = entry.name
        override val kind = "lx-script"
        override val caps = SourceCaps(
            platforms = host.sources.keys.toList(),
            qualities = host.sources.values.flatMap { it["qualitys"] as? List<*> ?: emptyList() }.mapNotNull { str(it) }.distinct(),
            supportsSearch = false
        )
        override val health = SourceHealth(status = "ok")

        override fun supportsQuality(platform: String, quality: String): Boolean =
            (host.sources[platform]?.get("qualitys") as? List<*>)?.contains(quality) == true

        override suspend fun resolveUrl(origin: SongOrigin, quality: String) = resolve(origin, quality, null)
        override suspend fun resolveSong(origin: SongOrigin, quality: String, song: Song) = resolve(origin, quality, song)
        private suspend fun resolve(origin: SongOrigin, quality: String, song: Song?): String {
            val t0 = System.currentTimeMillis()
            try {
                val url = withTimeoutMs(15000) {
                    manager.slots.withHost(entry.id) { it.resolveMusicUrl(origin.platform, quality, buildMusicInfo(origin, song)) }
                }
                markOk(System.currentTimeMillis() - t0)
                return url
            } catch (e: Throwable) {
                markFail(e); throw e
            }
        }

        override suspend fun test(): Pair<Boolean, String> =
            (host.sources.isNotEmpty()) to "已加载,平台: ${host.sources.keys.joinToString("/")} | 音质: ${caps.qualities.joinToString("/")}"
    }

    suspend fun addCustom(name: String, url: String): Pair<Boolean, String> {
        if (SourcePolicy.blockedUrl(url)) return false to "此脚本已由上游归档或下架"
        if (!url.startsWith("https://", true)) return false to "自定义脚本需使用 HTTPS 地址"
        val id = "custom-" + System.currentTimeMillis().toString(36)
        return try {
            var entry: LxSourceEntry? = null
            slots.install(id, ScriptAction.UPGRADE, { com.glass.lisn.engine.httpGetText(url, timeoutMs = 16000) }) { code ->
                val (metaName, metaVer) = parseMeta(code)
                val title = name.ifEmpty { metaName ?: "自定义音源" }
                val candidate = LxScriptHost(id, title, metaVer)
                entry = LxSourceEntry(id, title, url, enabled = true, localVersion = metaVer)
                try { candidate.run(code); candidate }
                catch (e: Throwable) { candidate.close(); throw e }
            }
            synchronized(this) { entries = entries + requireNotNull(entry); save() }
            true to "已添加并验证脚本接口"
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            slots.disable(id)
            false to "脚本下载或初始化失败"
        }
    }

    suspend fun checkUpdates() {
        for (entry in entries) {
            if (!entry.enabled || "lx:" + entry.id in SourcePolicy.retired || entry.repo.isNullOrEmpty() || entry.file.isNullOrEmpty() || entry.branch.isNullOrEmpty()) continue
            try {
                val u = "https://api.github.com/repos/${entry.repo}/commits?path=" +
                    java.net.URLEncoder.encode(entry.file, "UTF-8") + "&sha=" + entry.branch + "&per_page=1"
                val text = com.glass.lisn.engine.httpGetText(u, headers = mapOf("Accept" to "application/vnd.github+json"), timeoutMs = 10000)
                val arr = com.glass.lisn.engine.jsonToJsonNative(json.parseToJsonElement(text)) as? List<*> ?: continue
                val first = arr.firstOrNull() as? Map<*, *> ?: continue
                val commit = first["commit"] as? Map<*, *> ?: continue
                val date = str(commit["committer"]?.let { (it as? Map<*, *>)?.get("date") })
                    ?: str(commit["author"]?.let { (it as? Map<*, *>)?.get("date") }) ?: continue
                synchronized(this) { entries = entries.map { if (it.id == entry.id) it.copy(remoteDate = date) else it } }
            } catch (_: Throwable) { /* 下次再查 */ }
        }
        save()
    }
}
