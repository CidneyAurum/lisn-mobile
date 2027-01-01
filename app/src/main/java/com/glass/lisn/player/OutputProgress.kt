package com.glass.lisn.player

/** 系统音轨校时时可能短暂回退。只认向前推进，明确跳转、循环和暂停单独重置基准。 */
internal class OutputProgress(private val stallMs: Long = 8000L) {
    var highWater = 0L
        private set
    private var lastForwardAt = 0L
    private var correctionLogged = false
    enum class Change { NONE, ADVANCED, CORRECTED, STALLED }

    fun reset(position: Long, now: Long) {
        highWater = position.coerceAtLeast(0)
        lastForwardAt = now
        correctionLogged = false
    }

    fun observe(position: Long, now: Long, shouldAdvance: Boolean): Change {
        if (!shouldAdvance) {
            reset(position, now)
            return Change.NONE
        }
        if (position > highWater) {
            reset(position, now)
            return Change.ADVANCED
        }
        if (now - lastForwardAt >= stallMs) return Change.STALLED
        if (position + 200 < highWater && !correctionLogged) {
            correctionLogged = true
            return Change.CORRECTED
        }
        return Change.NONE
    }
}

/** 设备检查独立读取播放器原始位置，避免只凭控制器的推算时间判定。无曲目信息。 */
internal object OutputProbe {
    // 仅显式开启的离线设备测试注入，正式构建没有采样处理器。
    @Volatile var testProcessor: (() -> androidx.media3.common.audio.AudioProcessor)? = null
    data class Sample(val positionMs: Long, val sampledAt: Long, val playing: Boolean, val bufferedMs: Long)
    @Volatile var latest: Sample? = null
    @Volatile var audioStarts: Int = 0
    @Volatile var advancingSince: Long = 0
    @Volatile var stops: Int = 0
    @Volatile var notices: Int = 0
    @Volatile var audibleNotices: Int = 0
    @Volatile var approvals: Int = 0
    @Volatile var underruns: Int = 0
}
