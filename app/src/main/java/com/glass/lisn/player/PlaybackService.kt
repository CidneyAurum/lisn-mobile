package com.glass.lisn.player

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.util.AtomicFile
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import com.glass.lisn.engine.ResolveResult
import com.glass.lisn.engine.ResolveError
import android.os.SystemClock
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import com.glass.lisn.BuildConfig
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.flac.FlacExtractor
import androidx.media3.extractor.mp3.Mp3Extractor
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.glass.lisn.R
import com.glass.lisn.EngineHub
import com.glass.lisn.engine.UA
import com.glass.lisn.model.Song
import java.io.File
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.withContext
import kotlin.random.Random

/**
 * 后台播放服务:服务侧持有播放队列,按需解析流地址(播放时才解析,
 * 与桌面端一致),通知栏显示上/下一首自定义按钮,STATE_ENDED 自动切下一曲。
 * 播放模式:loop 列表循环 / one 单曲循环 / shuffle 随机。
 */
class PlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    // MediaSession callbacks, player access and queue mutations share the player looper.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val persistenceUpdates = Channel<PlaybackQueueSnapshot>(Channel.CONFLATED)
    private val queueStorageLock = Any()
    private var queue: List<Song> = emptyList()
    private var queueRevision = 0L
    private var queueIdx: Int = -1
    private var pinnedProviderId: String? = null
    private var playMode: String = "loop"
    private var resolveJob: Job? = null
    private val policy = PlaybackPolicy(SystemClock::elapsedRealtime)
    private var candidate: ResolveResult? = null
    private var candidateStarted = false
    private var preparingPaused = false
    private lateinit var httpFactory: DefaultHttpDataSource.Factory
    private var gatedVolume: Float? = null
    private fun restoreOutput(p: ExoPlayer) {
        gatedVolume?.let {
            if (BuildConfig.DEBUG && localTitle == null) OutputProbe.approvals++
            p.volume = it
        }
        gatedVolume = null
    }
    private var readyTimeout: Job? = null
    private var standbyJob: Job? = null
    private var standby: ResolveResult? = null

    private fun discardStandby() {
        standbyJob?.cancel()
        standbyJob = null
        standby = null
    }
    private var resumePosition = 0L
    private val outputProgress = OutputProgress()
    private var recovering = false
    private var issue: String? = null
    private var recentJob: Job? = null
    private var sleepJob: Job? = null
    private var notificationRemoval: Job? = null
    private var playbackRequest = 0L
    private var requestStart = SystemClock.elapsedRealtime()
    private var resolving = false
    private var playbackError: String? = null
    private var resolveInfo: String? = null
    private var localTitle: String? = null
    private var useLocalExtractors = false
    // MediaStore 的数字 URI 无文件后缀。本地库只索引 MP3 / FLAC，先探测这两种格式。
    private val localMedia by lazy {
        ProgressiveMediaSource.Factory(DefaultDataSource.Factory(this),
            // FLAC 先看文件头。先试 MP3 会在非 MP3 文件里扫描同步帧。
            ExtractorsFactory { arrayOf(FlacExtractor(), Mp3Extractor()) })
    }

    private val player: ExoPlayer?
        get() = mediaSession?.player as? ExoPlayer

    override fun onCreate() {
        super.onCreate()
        playMode = EngineHub.settings.get().playMode
        pinnedProviderId = EngineHub.settings.get().pinnedProviderId
        persistenceScope.launch {
            try {
                for (snapshot in persistenceUpdates) {
                    runCatching {
                        val data = snapshot.encode().toByteArray(Charsets.UTF_8)
                        synchronized(queueStorageLock) {
                            val file = AtomicFile(queueFile())
                            val output = file.startWrite()
                            try {
                                output.write(data)
                                file.finishWrite(output)
                            } catch (e: Throwable) {
                                file.failWrite(output)
                                throw e
                            }
                        }
                    }.onFailure { android.util.Log.w("LisnPlayback", "保存队列失败", it) }
                }
            } finally {
                persistenceScope.cancel()
            }
        }
        restoreQueue()

        httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(UA)
            .setContentTypePredicate { PlaybackPolicy.acceptsMedia(it) }
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(12000)
            .setReadTimeoutMs(20000)

        val p = ExoPlayer.Builder(this, MusicRenderers(this, EngineHub.settings.get().reliablePlayback))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(), true
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(DefaultDataSource.Factory(this, httpFactory))
                    .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(0))
            )
            .build()
        p.addListener(playerListener)
        p.addAnalyticsListener(object : AnalyticsListener {
            override fun onLoadStarted(eventTime: AnalyticsListener.EventTime, loadEventInfo: LoadEventInfo,
                                       mediaLoadData: MediaLoadData) {
                if (!resolving && eventTime.timeline == p.currentTimeline) trace("read", p.currentPosition)
            }

            override fun onAudioDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String,
                                                    initializedTimestampMs: Long, initializationDurationMs: Long) {
                if (!resolving && eventTime.timeline == p.currentTimeline) {
                    trace("decoder-ready", p.currentPosition)
                }
            }

            override fun onAudioPositionAdvancing(eventTime: AnalyticsListener.EventTime, playoutStartSystemTimeMs: Long) {
                // 切歌时，旧音轨最后的回调可能晚于新请求。只记录当前时间线的输出。
                if (resolving || gatedVolume != null || !p.isPlaying || eventTime.timeline != p.currentTimeline) return
                if (BuildConfig.DEBUG) {
                    OutputProbe.advancingSince = SystemClock.elapsedRealtime()
                    OutputProbe.audioStarts++
                }
                trace("audio-advancing", p.currentPosition)
            }

            override fun onAudioUnderrun(eventTime: AnalyticsListener.EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) {
                if (BuildConfig.DEBUG) OutputProbe.underruns++
                trace("underrun-gap-$elapsedSinceLastFeedMs", p.currentPosition)
            }
        })
        applyRepeatMode(p)

        // 桌面歌词:进度循环(300ms 级推送,视图内部插值平滑)
        scope.launch {
            var previousPosition = -1L
            var previousPlaying = false
            while (coroutineContext.isActive) {
                val pl = player
                if (BuildConfig.DEBUG && pl != null && pl.currentMediaItem != null) {
                    OutputProbe.latest = OutputProbe.Sample(pl.currentPosition, SystemClock.elapsedRealtime(),
                        pl.isPlaying, pl.bufferedPosition)
                }
                if (pl != null && candidate != null && candidateStarted && !resolving) {
                    val position = pl.currentPosition.coerceAtLeast(0)
                    val now = SystemClock.elapsedRealtime()
                    val expected = candidateStarted && pl.playWhenReady && pl.playbackState != Player.STATE_ENDED &&
                        pl.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE
                    when (outputProgress.observe(position, now, expected)) {
                        OutputProgress.Change.CORRECTED -> trace("clock-correction-from-${outputProgress.highWater}", position)
                        OutputProgress.Change.STALLED -> failCandidate("timeout", true)
                        else -> Unit
                    }
                    if (pl.isPlaying) {
                        if (policy.progress(position)) {
                            candidate?.let { EngineHub.registry.reportPlayback(it, true) }
                            trace(if (recovering) "recovered" else "progress", position)
                            if (recovering) { recovering = false; broadcast() }
                        }
                    }
                }
                if (pl != null && com.glass.lisn.ui.overlay.DesktopLyricsOverlay.isRunning) {
                    val position = pl.currentPosition.coerceAtLeast(0)
                    val playing = pl.isPlaying
                    if (position != previousPosition || playing != previousPlaying) {
                        com.glass.lisn.ui.overlay.DesktopLyricsOverlay.onPos(position, playing)
                        previousPosition = position
                        previousPlaying = playing
                    }
                } else {
                    previousPosition = -1L
                }
                delay(300)
            }
        }

        val prevButton = CommandButton.Builder()
            .setSessionCommand(SessionCommand(SessionCommands.PREV, Bundle.EMPTY))
            .setDisplayName("上一曲")
            .setIconResId(R.drawable.ic_skip_prev)
            .build()
        val nextButton = CommandButton.Builder()
            .setSessionCommand(SessionCommand(SessionCommands.NEXT, Bundle.EMPTY))
            .setDisplayName("下一曲")
            .setIconResId(R.drawable.ic_skip_next)
            .build()

        val sessionActivity = PendingIntent.getActivity(
            this, 0,
            Intent(this, Class.forName("com.glass.lisn.MainActivity")),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        mediaSession = MediaSession.Builder(this, p)
            .setSessionActivity(sessionActivity)
            .setCallback(sessionCallback)
            .setCustomLayout(ImmutableList.of(prevButton, nextButton))
            .build()
    }

    private fun queueFile(): File = File(filesDir, "last-queue.json")

    /** 应用重启后恢复上次队列(不自动播放,等用户点播放) */
    private fun restoreQueue() {
        val revision = queueRevision
        scope.launch {
            val restored = withContext(Dispatchers.IO) {
                runCatching {
                    synchronized(queueStorageLock) {
                        AtomicFile(queueFile()).openRead().bufferedReader().use {
                            PlaybackQueueSnapshot.decode(it.readText())
                        }
                    }
                }.getOrNull()
            } ?: return@launch
            // A play/clear command arriving during disk IO takes precedence over restoration.
            if (queueRevision != revision) return@launch
            replaceQueue(restored.queue)
            queueIdx = restored.index
            resumePosition = restored.positionMs
            android.util.Log.i("LisnPlayback", "恢复队列: ${queue.size} 首, idx=$queueIdx")
            broadcast()
        }
    }

    private fun replaceQueue(songs: List<Song>) {
        queueRevision++
        if (songs == queue) return
        queue = songs
    }

    private fun persistQueue(position: Long = resumePosition) {
        // One writer preserves ordering; rapid skips only persist the latest pending snapshot.
        persistenceUpdates.trySend(PlaybackQueueSnapshot(queue, queueIdx, position.coerceAtLeast(0L)))
    }

    private fun cancelResolve() {
        discardStandby()
        playbackRequest++
        useLocalExtractors = false
        requestStart = SystemClock.elapsedRealtime()
        if (BuildConfig.DEBUG) OutputProbe.advancingSince = 0
        recentJob?.cancel()
        readyTimeout?.cancel()
        readyTimeout = null
        candidate = null
        candidateStarted = false
        preparingPaused = false
        resolveJob?.cancel()
        resolveJob = null
        resolving = false
    }

    private fun applyRepeatMode(p: ExoPlayer) {
        // 单曲循环交给 ExoPlayer 无缝处理(STATE_ENDED 不再触发)
        p.repeatMode = if (playMode == "one") Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    }

    private fun trace(event: String, at: Long) {
        val route = candidate
        android.util.Log.i("LisnPlayback", "id=$playbackRequest event=$event at=$at elapsedMs=${SystemClock.elapsedRealtime() - requestStart} " +
            "provider=${route?.providerId?.take(48)} quality=${route?.quality}")
    }

    private fun failCandidate(reason: String, transient: Boolean) {
        val p = player ?: return
        val result = candidate ?: return
        val position = if (reason == "notice") resumePosition
            else maxOf(p.currentPosition.coerceAtLeast(0), outputProgress.highWater)
        val request = playbackRequest
        val started = candidateStarted
        if (BuildConfig.DEBUG && reason == "notice") {
            OutputProbe.notices++
            if (p.volume != 0f || candidateStarted) OutputProbe.audibleNotices++
        }
        trace("failure-$reason", position)
        candidate = null
        readyTimeout?.cancel()
        EngineHub.registry.reportPlayback(result, false, reason)
        resumePosition = position
        val retry = EngineHub.settings.get().reliablePlayback && policy.fail(result, position, transient, started, notice = reason == "notice")
        issue = reason
        // 等 ExoPlayer 完成本次错误回调，旧回调不能覆盖后续点歌或暂停。
        scope.launch {
            kotlinx.coroutines.yield()
            if (request != playbackRequest) return@launch
            // 用户在暂停时切换音质仍需验证备用来源，但不得自动启动。
            if (retry && (p.playWhenReady || preparingPaused)) {
                resolveAndPlay(p.playWhenReady, position, retry = true)
            } else {
                failPlayback(if (pinnedProviderId != null) "locked" else reason)
            }
        }
    }

    private fun failPlayback(failure: String) {
        val notice = localTitle == null && policy.rejectedNotice && failure !in listOf("device", "local")
        val reason = if (notice && pinnedProviderId == null) "notice" else failure
        cancelResolve()
        recovering = false
        issue = reason
        playbackError = when (reason) {
            "notice" -> "音源返回了过期提示或不完整音频，请检查音源授权或更换音源"
            "locked" -> if (notice) "锁定音源返回提示或不完整音频，可切回自动选择" else "锁定的音源无法播放，可切回自动选择"
            "local" -> "本地文件不可读，请检查位置、权限和格式"
            "format" -> "音频内容无法解码，请更换音质或音源"
            "network" -> "音频传输中断，请检查网络或更换音源"
            "timeout" -> "连接超时，请稍后重试"
            "device" -> "音频输出失败，请检查设备"
            else -> "没有可用的播放地址，请检查音源"
        }
        player?.pause()
        player?.stop()
        trace("stopped-$reason", resumePosition)
        broadcast()
    }

    private val playerListener = object : Player.Listener {
        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION ||
                reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) {
                outputProgress.reset(newPosition.positionMs, SystemClock.elapsedRealtime())
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            recentJob?.cancel()
            val p = player ?: return
            if (isPlaying && gatedVolume != null) return
            val id = p.currentMediaItem?.mediaId ?: return
            val song = queue.getOrNull(queueIdx)?.takeIf { it.key == id }
                ?: localTitle?.takeIf { id.startsWith("local:") }?.let {
                    Song(id, it, p.mediaMetadata.artist?.toString().orEmpty())
                } ?: return
            if (!isPlaying) {
                if (!p.playWhenReady && !resolving && playbackError == null && queueIdx >= 0 &&
                    p.playbackState != Player.STATE_IDLE) {
                    val pos = p.currentPosition.coerceAtLeast(0)
                    persistQueue(if (p.duration > 0 && pos >= p.duration - 2500) 0L else pos)
                }
                return
            }
            val request = playbackRequest
            recentJob = scope.launch {
                val start = p.currentPosition
                while (request == playbackRequest && p.isPlaying) {
                    delay(600)
                    if (request == playbackRequest && p.isPlaying && p.currentPosition - start >= 1000) {
                        withContext(Dispatchers.IO) {
                            runCatching { EngineHub.history.remember(song) }
                        }
                        break
                    }
                }
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (playWhenReady) preparingPaused = false
            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST &&
                (resolving || (candidate != null && !candidateStarted)) && player?.playbackState == Player.STATE_BUFFERING) {
                trace("pause-resolving", resumePosition)
                cancelResolve()
                recovering = false
                issue = null
                player?.stop()
                player?.clearMediaItems()
                persistQueue()
                broadcast()
                return
            }
            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS && issue == null) {
                playbackError = "音频焦点不可用，请回到应用后继续播放"
                broadcast()
            } else if (playWhenReady && issue == null && playbackError != null) {
                playbackError = null
                broadcast()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            // 系统或用户发出的真正停止命令必须撤销待处理的解析和准备超时。
            // 播放错误也会进入 IDLE，由 onPlayerError 单独处理。
            if (playbackState == Player.STATE_IDLE && (resolving || candidate != null) && player?.playerError == null) {
                if (BuildConfig.DEBUG) OutputProbe.stops++
                if (!resolving) resumePosition = maxOf(player?.currentPosition ?: 0, outputProgress.highWater)
                trace("stop", resumePosition)
                val pending = resolving
                cancelResolve()
                recovering = false
                issue = null
                playbackError = null
                resolveInfo = null
                player?.pause()
                if (pending) player?.clearMediaItems()
                persistQueue()
                broadcast()
            }
            if (playbackState == Player.STATE_READY) {
                readyTimeout?.cancel()
                readyTimeout = null
                if (candidate != null) {
                    val p = player ?: return
                    val expected = queue.getOrNull(queueIdx)?.durationMs
                    if (!candidateStarted && MediaValidation.rejectsDuration(expected, p.duration)) {
                        trace("rejected-duration-${p.duration}", resumePosition)
                        failCandidate("notice", false)
                        return
                    }
                    discardStandby()
                    restoreOutput(p)
                    candidateStarted = true
                    preparingPaused = false
                    if (recovering && !policy.recovering) {
                        recovering = false
                        broadcast()
                    }
                    issue = null
                    outputProgress.reset(player?.currentPosition ?: resumePosition, SystemClock.elapsedRealtime())
                }
            }
            if (playbackState == Player.STATE_ENDED && !resolving && playbackError == null &&
                (localTitle != null || (candidate != null && candidateStarted))) {
                scope.launch { advance(1) }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (resolving) return
            if (localTitle != null) {
                val p = player ?: return
                val item = p.currentMediaItem
                if (useLocalExtractors && item != null &&
                    error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED) {
                    // 旧媒体可能只有扩展名符合。退回默认格式探测一次，不跳曲、不改变暂停状态。
                    useLocalExtractors = false
                    val request = playbackRequest
                    val position = p.currentPosition.coerceAtLeast(0)
                    trace("local-probe-fallback", position)
                    scope.launch {
                        kotlinx.coroutines.yield()
                        if (request != playbackRequest || p.currentMediaItem != item) return@launch
                        p.setMediaItem(item, position)
                        p.prepare()
                    }
                } else failPlayback("local")
                return
            }
            if (candidate == null) return
            val code = error.errorCode
            trace("media3-$code", player?.currentPosition ?: 0)
            when {
                generateSequence<Throwable>(error) { it.cause }.any { it is NoticeResponse } ->
                    failCandidate("notice", false)
                code in 5000..5999 -> failPlayback("device")
                code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> failCandidate("timeout", true)
                code == PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE -> failCandidate("format", false)
                code in 2000..2999 -> failCandidate("network", true)
                else -> failCandidate("format", false)
            }
        }
    }

    private val sessionCallback = object : MediaSession.Callback {
        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            command: SessionCommand,
            args: Bundle
        ): ListenableFuture<SessionResult> = when (command.customAction) {
            SessionCommands.PLAY -> {
                val selection = playbackQueues.take(args.getLong("queueId", -1))
                if (selection != null) {
                    replaceQueue(selection.queue)
                    queueIdx = selection.index
                    localTitle = null
                    resolveAndPlay()
                }
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            SessionCommands.PLAY_LOCAL -> {
                val uri = args.getString("uri")
                if (uri != null) {
                    playLocal(uri, args.getString("title") ?: "本地音乐", args.getString("artist") ?: "")
                }
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            SessionCommands.NEXT -> { scope.launch { advance(1) }; Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS)) }
            SessionCommands.PREV -> { scope.launch { advance(-1) }; Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS)) }
            SessionCommands.SET_PINNED -> {
                pinnedProviderId = args.getString("pinned")?.ifEmpty { null }
                broadcast()
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            SessionCommands.RETRY -> {
                if (queueIdx in queue.indices) resolveAndPlay(true, resumePosition)
                else if (localTitle != null) {
                    playbackError = null; issue = null
                    player?.prepare(); player?.play()
                    broadcast()
                }
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            SessionCommands.QUALITY -> {
                if (queueIdx in queue.indices && (candidate != null || resolving)) {
                    val p = player
                    resolveAndPlay(p?.playWhenReady == true, if (resolving) resumePosition else p?.currentPosition ?: 0)
                }
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            SessionCommands.CLEAR_QUEUE -> {
                cancelResolve()
                replaceQueue(emptyList()); queueIdx = -1; recovering = false; issue = null; resumePosition = 0L
                localTitle = null; playbackError = null; resolveInfo = null
                persistQueue()
                player?.pause()
                player?.clearMediaItems()
                com.glass.lisn.ui.overlay.DesktopLyricsOverlay.onSongChanged(null)
                broadcast()
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            SessionCommands.SLEEP_TIMER -> {
                sleepJob?.cancel()
                val minutes = args.getInt("minutes", 0)
                if (minutes > 0) {
                    sleepJob = scope.launch {
                        delay(minutes * 60_000L)
                        player?.pause()
                        playbackError = "睡眠时间到,已暂停播放"
                        broadcast()
                    }
                }
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            SessionCommands.SET_PLAY_MODE -> {
                val mode = args.getString("mode")
                if (mode == "loop" || mode == "one" || mode == "shuffle") {
                    playMode = mode
                    EngineHub.settings.patch(EngineHub.settings.get().copy(playMode = mode))
                    player?.let { applyRepeatMode(it) }
                    broadcast()
                }
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            else -> Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED))
        }

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo
        ): MediaSession.ConnectionResult {
            val result = super.onConnect(session, controller)
            if (controller.uid != applicationInfo.uid) {
                // 外部媒体控制器使用标准播放命令，不接收本地 URI、来源或完整队列。
                return result
            }
            val sessionCommands = result.availableSessionCommands.buildUpon()
                .add(SessionCommand(SessionCommands.PLAY, Bundle.EMPTY))
                .add(SessionCommand(SessionCommands.PLAY_LOCAL, Bundle.EMPTY))
                .add(SessionCommand(SessionCommands.NEXT, Bundle.EMPTY))
                .add(SessionCommand(SessionCommands.PREV, Bundle.EMPTY))
                .add(SessionCommand(SessionCommands.SET_PINNED, Bundle.EMPTY))
                .add(SessionCommand(SessionCommands.SET_PLAY_MODE, Bundle.EMPTY))
                .add(SessionCommand(SessionCommands.SLEEP_TIMER, Bundle.EMPTY))
                .add(SessionCommand(SessionCommands.CLEAR_QUEUE, Bundle.EMPTY))
                .add(SessionCommand(SessionCommands.RETRY, Bundle.EMPTY))
                .add(SessionCommand(SessionCommands.QUALITY, Bundle.EMPTY))
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(sessionCommands)
                .build()
        }

        override fun onPostConnect(session: MediaSession, controller: MediaSession.ControllerInfo) {
            // onConnect runs before the controller is connected, so its broadcasts can be lost.
            if (controller.uid == applicationInfo.uid)
                session.sendCustomCommand(controller, SessionCommand(SessionCommands.STATE, Bundle.EMPTY), stateArgs())
        }
    }

    private fun playLocal(uri: String, title: String, artist: String, queued: Boolean = false, start: Long = 0L, autoPlay: Boolean = true) {
        val p = player ?: return
        cancelResolve()
        // Keep the online queue available for Next, but display the local item as current.
        queueRevision++
        if (!queued) queueIdx = -1
        recovering = false
        issue = null
        resumePosition = start
        localTitle = title
        playbackError = null
        resolveInfo = null
        com.glass.lisn.ui.overlay.DesktopLyricsOverlay.onSongChanged(
            Song(key = "local:$uri", name = title, artist = artist)
        )
        val local = uri.toUri()
        if (local.scheme !in listOf("content", "file")) { failPlayback("local"); return }
        trace("local-open", start)
        val item = MediaItem.Builder()
            .setMediaId("local:$uri")
            .setUri(local)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist).build())
            .build()
        useLocalExtractors = EngineHub.settings.get().reliablePlayback
        if (useLocalExtractors) p.setMediaSource(localMedia.createMediaSource(item), start)
        else p.setMediaItem(item, start)
        restoreOutput(p)
        p.playWhenReady = autoPlay
        p.prepare()
        if (queued) persistQueue()
        broadcast()
    }

    private fun resolveAndPlay(autoPlay: Boolean = true, position: Long = 0L, retry: Boolean = false) {
        val p = player ?: return
        val song = queue.getOrNull(queueIdx) ?: return
        if (song.key.startsWith("local:")) {
            playLocal(song.key.removePrefix("local:"), song.name, song.artist, true, position, autoPlay)
            return
        }
        val prepared = if (retry) standby else null
        cancelResolve()
        val request = playbackRequest
        val settings = EngineHub.settings.get()
        val pinned = pinnedProviderId
        if (!retry) {
            policy.reset(position)
            issue = null
        }
        resumePosition = position.coerceAtLeast(0)
        outputProgress.reset(resumePosition, SystemClock.elapsedRealtime())
        recovering = retry
        preparingPaused = !autoPlay
        resolving = true
        localTitle = null
        playbackError = null
        resolveInfo = null
        val pendingItem = MediaItem.Builder()
            .setMediaId(song.key)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(song.name)
                    .setArtist(song.artist)
                    .setAlbumTitle(song.album)
                    .setArtworkUri(song.picUrl?.toUri())
                    .build()
            )
            .build()
        p.setMediaSource(ResolvingMediaSource(pendingItem), resumePosition)
        p.playWhenReady = autoPlay
        p.prepare()
        com.glass.lisn.ui.overlay.DesktopLyricsOverlay.onSongChanged(null)
        trace(if (retry) "recover" else "resolve", resumePosition)
        broadcast()
        persistQueue()
        val exclusions = policy.exclusions
        val left = policy.remaining
        if (left == 0L) { failPlayback("timeout"); return }
        resolveJob = scope.launch {
            try {
                val warm = prepared?.takeIf {
                    pinned == null && it.providerId !in exclusions.providers && it.url !in exclusions.files &&
                        com.glass.lisn.engine.Route(it.providerId,it.platform,it.quality) !in exclusions.routes
                }
                if (warm != null) trace("standby-ready", resumePosition)
                val res = warm ?: withContext(Dispatchers.IO) {
                    EngineHub.registry.resolveUrl(song, settings.quality, pinned, exclusions, left, settings.reliablePlayback)
                }
                if (request != playbackRequest) return@launch
                if (policy.remaining == 0L) { failPlayback("timeout"); return@launch }
                val item = pendingItem.buildUpon().setUri(res.url).build()
                candidate = res
                policy.opened(resumePosition)
                outputProgress.reset(resumePosition, SystemClock.elapsedRealtime())
                resolving = false
                resolveInfo = "${res.providerId}/${res.platform}/${res.quality}"
                trace("prepare", resumePosition)
                // 成功取得地址并不代表返回了目标曲目。只关闭本播放器输出，不动设备音量。
                if (gatedVolume == null) gatedVolume = p.volume
                p.volume = 0f
                val source = DefaultMediaSourceFactory(DataSource.Factory {
                    CheckedAudioSource(httpFactory.createDataSource(), res.providerId, song.durationMs)
                }).setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(0)).createMediaSource(item)
                p.setMediaSource(source, resumePosition)
                p.prepare()
                if (res.hasAlternative && pinned == null && settings.reliablePlayback) {
                    // 首包较慢时先取备用地址。当前候选通过后取消，不并行下载音频。
                    standbyJob = scope.launch backup@ {
                        delay(650)
                        if (request != playbackRequest || candidateStarted || candidate !== res || policy.remaining < 850) return@backup
                        val skip = exclusions.copy(files = exclusions.files + res.url, providers = exclusions.providers + res.providerId)
                        trace("standby-start", resumePosition)
                        val other = try {
                            EngineHub.registry.resolveUrl(song, settings.quality, null, skip, policy.remaining, true, standby = true)
                        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (_: Exception) { return@backup }
                        if (request == playbackRequest && !candidateStarted && candidate === res) standby = other
                    }
                }
                readyTimeout = scope.launch {
                    val limit = if (res.hasAlternative) (policy.remaining - 2200L).coerceIn(1500L,4200L) else 5200L
                    delay(minOf(limit, policy.remaining))
                    if (request == playbackRequest && !candidateStarted && candidate != null && (p.playWhenReady || preparingPaused)) {
                        failCandidate("timeout", true)
                    }
                }
                com.glass.lisn.ui.overlay.DesktopLyricsOverlay.onSongChanged(song)
                broadcast()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (request != playbackRequest) return@launch
                val reason = when {
                    pinned != null -> "locked"
                    e is ResolveError && e.code == "timeout" -> "timeout"
                    else -> issue ?: "source"
                }
                failPlayback(reason)
            }
        }
    }

    private suspend fun advance(delta: Int) {
        if (queue.isEmpty()) return
        queueIdx = if (queueIdx < 0) {
            if (delta >= 0) 0 else queue.lastIndex
        } else if (playMode == "shuffle" && queue.size > 1) {
            var next = queueIdx
            while (next == queueIdx) next = Random.nextInt(queue.size)
            next
        } else {
            (queueIdx + delta + queue.size) % queue.size
        }
        resolveAndPlay()
    }

    private fun stateArgs(): Bundle = Bundle().apply {
        putLong("revision", playbackQueues.publish(queue))
        putInt("index", queueIdx)
        putBoolean("loading", resolving)
        putBoolean("recovering", recovering)
        putString("issue", if (playbackError != null) issue else null)
        putString("pinned", pinnedProviderId)
        putString("mode", playMode)
        putString("localTitle", localTitle)
        putString("error", playbackError)
        putString("resolve", resolveInfo)
    }

    private fun broadcast() {
        val session = mediaSession ?: return
        val args = stateArgs()
        session.connectedControllers.filter { it.uid == applicationInfo.uid }.forEach { controller ->
            session.sendCustomCommand(controller, SessionCommand(SessionCommands.STATE, Bundle.EMPTY), args)
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        notificationRemoval?.cancel()
        notificationRemoval = null
        val p = session.player
        // 错误切源、锁定失败后立即重试时会短暂进入 IDLE。只合并通知移除，
        // 不拦截任何媒体按键，也不延后首次进入前台。控制器状态可能落后于播放器。
        if (!startInForegroundRequired && session === mediaSession && queueIdx in queue.indices &&
            (p.playbackState == Player.STATE_IDLE || p.playerError != null || resolving || p.playWhenReady)) {
            notificationRemoval = scope.launch {
                // 停止和暂停指令立刻执行。队列仍在时，为下一次点歌短暂保留通知。
                delay(2500)
                if (session === mediaSession && (!p.playWhenReady ||
                    p.playbackState == Player.STATE_IDLE || p.playbackState == Player.STATE_ENDED)) {
                    super@PlaybackService.onUpdateNotification(session, false)
                }
            }
            return
        }
        // 已经在前台时，等到 READY 再刷新卡片，避免每次切歌多次发布同一条通知。
        if (startInForegroundRequired && isPlaybackOngoing &&
            (resolving || p.playbackState == Player.STATE_BUFFERING)) return
        super.onUpdateNotification(session, startInForegroundRequired)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        val p = player
        if (!resolving && (p == null || !p.playWhenReady || p.mediaItemCount == 0)) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        if (BuildConfig.DEBUG) OutputProbe.latest = null
        cancelResolve()
        com.glass.lisn.ui.overlay.DesktopLyricsOverlay.onSongChanged(null)
        playbackQueues.reset()
        persistenceUpdates.close()
        scope.cancel()
        mediaSession?.run {
            player.release()
            release()
            mediaSession = null
        }
        super.onDestroy()
    }
}
