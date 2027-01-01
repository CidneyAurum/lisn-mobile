@file:OptIn(com.dokar.quickjs.ExperimentalQuickJsApi::class)

package com.glass.lisn.engine

import com.dokar.quickjs.QuickJs
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import java.io.Closeable

/**
 * MusicFree 插件沙箱宿主 —— 基于 QuickJS(quickjs-kt)。
 * 插件脚本以 CommonJS 形式运行,require 由 MfShims 提供。
 */
class MusicFreeHost(private val id: String, private val name: String) : Closeable {

    private val qjs: QuickJs = QuickJs.create(Dispatchers.IO)
    private val timers = ScriptTimers()
    private var pluginPlatform: String? = null
    var version: String? = null
        private set

    suspend fun load(code: String) {
        MfShims.install(qjs)
        timers.install(qjs)
        qjs.evaluate<Any?>(MfShims.PRELUDE, filename = "shims.js")
        val wrapped = "(function(){ var module = { exports: {} }; var exports = module.exports;\n" +
            code + "\n;globalThis.__plugin = module.exports; })()"
        val evaluated = kotlinx.coroutines.withTimeoutOrNull(12_000L) {
            qjs.evaluate<Any?>(wrapped, filename = "musicfree-$id.js")
            true
        }
        check(evaluated == true) { "插件初始化超时" }
        val p = qjs.evaluate<Map<String, Any?>?>("({platform: __plugin.platform, version: __plugin.version})")
            ?: throw RuntimeException("插件导出为空")
        pluginPlatform = str(p["platform"]) ?: throw RuntimeException("插件未导出 platform")
        check(qjs.evaluate<Boolean>("typeof __plugin.search === 'function' && typeof __plugin.getMediaSource === 'function'")) {
            "插件未提供搜索和取流接口"
        }
        version = str(p["version"])
    }

    /** 返回 isEnd 与条目列表 */
    suspend fun searchMusic(keyword: String, page: Int): Pair<Boolean, List<Map<*, *>>> {
        val kw = Json.encodeToString(kotlinx.serialization.json.JsonPrimitive.serializer(), kotlinx.serialization.json.JsonPrimitive(keyword))
        val r = qjs.evaluate<Map<String, Any?>?>(
            "await globalThis.__lisnCall(() => globalThis.__plugin.search($kw, $page, 'music'))"
        ) ?: throw RuntimeException("搜索返回结构异常")
        val data = r["data"] as? List<*> ?: throw RuntimeException("搜索返回 data 非数组")
        val isEnd = r["isEnd"] == true
        return isEnd to data.filterIsInstance<Map<*, *>>()
    }

    suspend fun resolveUrl(musicItem: Map<*, *>, quality: String): String {
        val itemJson = Json.encodeToString(
            kotlinx.serialization.json.JsonElement.serializer(), anyToJsonElement(musicItem)
        )
        val r = qjs.evaluate<Map<String, Any?>?>(
            "await globalThis.__lisnCall(() => globalThis.__plugin.getMediaSource($itemJson, '$quality'))"
        ) ?: throw RuntimeException("插件未返回结果")
        val url = str(r["url"])
        if (url.isNullOrEmpty() || !url.startsWith("http")) throw RuntimeException("插件未返回可用 URL")
        return url
    }

    suspend fun getLyric(musicItem: Map<*, *>): String? = try {
        val itemJson = Json.encodeToString(
            kotlinx.serialization.json.JsonElement.serializer(), anyToJsonElement(musicItem)
        )
        val r = qjs.evaluate<Any?>(
            "await globalThis.__lisnCall(() => globalThis.__plugin.getLyric($itemJson))"
        )
        when (r) {
            is String -> r
            is Map<*, *> -> listOf("rawLrc", "lyric", "lrc", "translation")
                .firstNotNullOfOrNull { (r[it] as? String)?.takeIf(String::isNotBlank) }
            else -> null
        }
    } catch (e: Throwable) {
        android.util.Log.e("LisnMf", "getLyric fail=" + e.javaClass.simpleName)
        null
    }

    override fun close() {
        timers.cancelAll()
        runCatching { qjs.close() }
    }
}

class MusicFreePluginException(message: String) : RuntimeException(message)
