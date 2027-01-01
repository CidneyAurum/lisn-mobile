package com.glass.lisn

import androidx.media3.common.C
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/** 只在 QA 模拟器上测量自制单频音。统计 200 ms 的第一声道，不保存采样。 */
internal class ToneProbe : TeeAudioProcessor.AudioBufferSink {
    data class Reading(val hz: Double, val rms: Double, val frames: Int)
    @Volatile var reading: Reading? = null
        private set
    @Volatile private var measuring = false
    private var rate = 0
    private var channels = 0
    private var frames = 0
    private var rising = 0
    private var negative = false
    private var squares = 0.0

    @Synchronized fun begin() {
        reset()
        reading = null
        measuring = true
    }

    private fun reset() {
        frames = 0
        rising = 0
        negative = false
        squares = 0.0
    }

    @Synchronized override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        rate = if (encoding == C.ENCODING_PCM_16BIT) sampleRateHz else 0
        channels = channelCount
        reset()
    }

    override fun handleBuffer(buffer: ByteBuffer) {
        if (!measuring || channels <= 0 || rate <= 0) return
        synchronized(this) {
            if (!measuring) return
            val view = buffer.duplicate().order(ByteOrder.nativeOrder())
            val step = channels * 2
            var pos = view.position()
            while (pos + step <= view.limit()) {
                val x = view.getShort(pos) / 32768.0
                squares += x * x
                if (x < -0.001) negative = true
                if (x > 0.001 && negative) { rising++; negative = false }
                frames++
                if (frames >= rate / 5) {
                    reading = Reading(rising * rate.toDouble() / frames, sqrt(squares / frames), frames)
                    measuring = false
                    break
                }
                pos += step
            }
        }
    }
}
