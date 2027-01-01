package com.glass.lisn.player

import android.content.Context
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import com.glass.lisn.BuildConfig

/** 给连续音乐播放留出调度余量。仅改变解码后的 PCM 缓冲，不增加网络预取量。 */
internal class MusicRenderers(
    context: Context,
    private val reliable: Boolean
) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(
        context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean
    ): AudioSink? {
        if (!reliable) return super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams)
        val bufferSizes = DefaultAudioTrackBufferSizeProvider.Builder()
            .setMinPcmBufferDurationUs(500_000)
            .setMaxPcmBufferDurationUs(1_000_000)
            .build()
        val builder = DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
            .setAudioTrackBufferSizeProvider(bufferSizes)
        if (BuildConfig.DEBUG) {
            OutputProbe.testProcessor?.invoke()?.let { builder.setAudioProcessors(arrayOf(it)) }
        }
        return builder.build()
    }
}
