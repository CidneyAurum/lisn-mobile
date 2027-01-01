package com.glass.lisn.engine

internal object SourcePolicy {
    val retired = mapOf(
        "lx:ikun" to "已归档，服务不可用",
        "lx:sixyin" to "已归档，官网失效",
        "lx:lx" to "上游安全下架",
        // 测试版中出现过的预设不允许由旧缓存重新进入 Android 候选。
        "lx:pack-fish" to "当前安卓宿主不兼容",
        "lx:pack-doubao" to "当前安卓宿主不兼容"
    )
    private val legacy = setOf("gd","lx:huibq","lx:qdy","lx:changqing","lx:huanyin","lx:flower",
        "lx:grass","lx:juhe","mf:xiaowo","mf:xiaogou","mf:xiaoqiu","mf:xiaoyun","mf:xiaomi")
    fun excluded(id: String) = id in retired || id in legacy ||
        (id.startsWith("lx:pack-") && id != "lx:pack-xinglan") ||
        (id.startsWith("mf:sub-") && id != "mf:sub-wy" && id != "mf:sub-tx") ||
        id.startsWith("mf:extra-")
    fun invalidPin(id: String) = excluded(id) || id.startsWith("mf:sub-")

    private val retiredPath = Regex("""pdone/lx-music-source(?:@[^/]+)?/(?:[^/]+/)?(?:archive/)?(?:lx|ikun|sixin|sixyin)/""", RegexOption.IGNORE_CASE)
    fun blockedUrl(value: String) = retiredPath.containsMatchIn(value)
    private val shared = setOf("lx:huibq","mf:xiaowo","mf:xiaogou","mf:xiaoqiu","mf:xiaoyun","mf:xiaomi")
    fun backend(id: String) = if (id in shared) "huibq" else id
}
