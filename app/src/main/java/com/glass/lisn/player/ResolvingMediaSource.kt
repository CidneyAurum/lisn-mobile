package com.glass.lisn.player

import androidx.media3.common.MediaItem
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.source.BaseMediaSource
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.Allocator

/**
 * 地址解析期间把新曲留在同一会话的 BUFFERING 状态。先 stop 再 prepare 会让系统
 * 移除旧媒体通知，稍后抵达的 STOP 可能打断新曲。这里不打开网络，也不生成静音。
 *
 * 不发布时间线，Media3 的 MaskingMediaSource 会等待准备完成。服务在得到地址后
 * 直接替换为真实媒体，超时、切歌、清空或用户停止时丢弃本项。
 */
internal class ResolvingMediaSource(private val item: MediaItem) : BaseMediaSource() {
    override fun getMediaItem() = item
    override fun prepareSourceInternal(mediaTransferListener: TransferListener?) = Unit
    override fun maybeThrowSourceInfoRefreshError() = Unit
    override fun releaseSourceInternal() = Unit
    override fun createPeriod(id: MediaSource.MediaPeriodId, allocator: Allocator, startPositionUs: Long): MediaPeriod =
        error("解析中的媒体没有可读取的时间线")
    override fun releasePeriod(mediaPeriod: MediaPeriod) = Unit
}
