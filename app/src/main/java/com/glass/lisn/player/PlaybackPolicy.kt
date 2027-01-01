package com.glass.lisn.player

import com.glass.lisn.engine.ResolveResult
import com.glass.lisn.engine.Route
import com.glass.lisn.engine.RouteExclusions
import com.glass.lisn.engine.route

/** 每首歌独立。失败资源仅驻留本轮，不写入歌单、诊断或下一首的状态。 */
internal class PlaybackPolicy(private val now: () -> Long) {
    companion object {
        const val BUDGET = 12_000L
        const val MAX_OPENS = 4
        const val STABLE = 30_000L

        /** 先拒绝明确的错误页。无类型、二进制或未知媒体仍交给解封装器识别。 */
        fun acceptsMedia(contentType: String?): Boolean {
            val type = contentType.orEmpty().substringBefore(';').trim().lowercase()
            return type != "text/html" && type != "text/xml" && type != "text/json" &&
                type != "application/xml" && type != "application/json" &&
                !type.endsWith("+json") && !type.endsWith("+xml")
        }
    }

    private var end = 0L
    private var troubleAt: Long? = null
    private var retries = 0
    private var reconnectUsed = false
    private val blocked = mutableSetOf<Route>()
    private val files = mutableSetOf<String>()
    private val rejectedProviders = mutableSetOf<String>()
    private val slowProviders = mutableSetOf<String>()
    val rejectedNotice get() = rejectedProviders.isNotEmpty()
    private var stable = 0L
    private var previous = 0L
    private var reported = false
    val exclusions get() = RouteExclusions(blocked.toSet(), files.toSet(), rejectedProviders + slowProviders)
    val remaining get() = (end - now()).coerceAtLeast(0)
    val recovering get() = troubleAt != null

    fun reset(position: Long = 0) {
        end = now() + BUDGET
        troubleAt = null
        retries = 0
        reconnectUsed = false
        blocked.clear()
        files.clear()
        rejectedProviders.clear()
        slowProviders.clear()
        opened(position)
    }

    fun opened(position: Long) {
        previous = position
        stable = 0
        reported = false
    }

    /** 首次网络中断允许刷新一次同路地址。解码错误直接改走其他候选。 */
    fun fail(result: ResolveResult, position: Long, transient: Boolean, started: Boolean, notice: Boolean = false): Boolean {
        if (notice) rejectedProviders += result.providerId
        val skipStartup = transient && !started && result.hasAlternative
        if (skipStartup) slowProviders += result.providerId
        if (troubleAt == null && started) end = now() + BUDGET
        // 首次起播尚未成功时没有中断点。只有已经开始播放的媒体才需要越过故障点。
        if (started || troubleAt != null) troubleAt = maxOf(troubleAt ?: 0L, position)
        if (!notice && !skipStartup && transient && !reconnectUsed) reconnectUsed = true
        else {
            blocked += result.route
            files += result.url
        }
        retries++
        return retries < MAX_OPENS && remaining > 0
    }

    /** 切换成功以持续推进确认；暂停、跳转不能冒充连续播放。 */
    fun progress(position: Long): Boolean {
        val delta = position - previous
        previous = position
        stable = if (delta in 1..2_000L) stable + delta else 0L
        if (reported) return false
        if (recovering) {
            if (stable < STABLE || position <= (troubleAt ?: 0)) return false
            reset(position)
        } else if (stable < 1_000L) return false
        reported = true
        return true
    }
}
