package com.glass.lisn

import android.content.Intent
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import android.os.SystemClock
import android.util.Log
import androidx.core.net.toUri
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.glass.lisn.data.DownloadManager
import com.glass.lisn.data.PlaylistStore
import com.glass.lisn.data.PortablePlaylist
import com.glass.lisn.engine.HttpSourceConfig
import com.glass.lisn.model.Song
import com.glass.lisn.model.SongOrigin
import com.glass.lisn.player.PlayerClient
import com.glass.lisn.player.OutputProbe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** 只在显式选择的独立测试模拟器运行。音频来自测试目录，不向外部服务发送请求。 */
@RunWith(AndroidJUnit4::class)
class PlaybackDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private val context = inst.targetContext
    private lateinit var client: PlayerClient

    private suspend fun until(label: String, ms: Long = 10_000L, condition: () -> Boolean) {
        val start = SystemClock.elapsedRealtime()
        var nextTraceAt = 1_500L
        while (!condition()) {
            if (SystemClock.elapsedRealtime() - start >= nextTraceAt) {
                val raw = OutputProbe.latest
                Log.i("LisnQA", "pending-$label waited=${SystemClock.elapsedRealtime() - start} " +
                    "raw=${raw?.positionMs} buffered=${raw?.bufferedMs} advancing=${raw?.playing} " +
                    "controller=${client.isPlaying.value} buffering=${client.isBuffering.value} resolving=${client.playback.value.loading}")
                nextTraceAt += 1_500L
            }
            if (SystemClock.elapsedRealtime() - start > ms) {
                error("$label 超时，${client.playback.value.issue} ${client.playback.value.error} at=${client.positionMs.value}")
            }
            delay(70)
        }
        Log.i("LisnQA", "$label elapsed=${SystemClock.elapsedRealtime() - start} position=${client.positionMs.value}")
    }

    private fun item(key: String) = Song(key, key, "LISN", origins = listOf(SongOrigin("fixture", "qa", key)))

    private suspend fun checkNoticePlayback(
        mp3: com.glass.lisn.model.LibraryFile, byteCount: Int, noticeLookups: AtomicInteger, delayed: AtomicInteger
    ) {
        fun fixtureSong(id: String, platform: String, ms: Long? = 186_000) = Song(
            id, id, "LISN", durationMs = ms, origins = listOf(SongOrigin("fixture", platform, id))
        )
        val approvalsBefore = OutputProbe.approvals
        val warningsBefore = OutputProbe.notices
        val account = fixtureSong("account", "qa-account", null)
        withContext(Dispatchers.Main) { client.play(account, listOf(account, item("keep"))) }
        until("notice-failover",14_000) {
            client.currentMediaId.value == account.key && client.isPlaying.value && OutputProbe.advancingSince > 0 &&
                client.playback.value.resolveInfo?.startsWith("replacement/") == true && client.durationMs.value > 185_000
        }
        assertEquals(1, noticeLookups.get())
        assertEquals(0, client.playback.value.queueIdx)
        assertEquals(approvalsBefore + 1, OutputProbe.approvals)
        val mismatch = fixtureSong("mismatch", "qa-duration")
        withContext(Dispatchers.Main) { client.play(mismatch, listOf(mismatch)) }
        until("duration-failover",14_000) {
            client.currentMediaId.value == mismatch.key && client.isPlaying.value && OutputProbe.advancingSince > 0 &&
                client.playback.value.resolveInfo?.startsWith("normal/") == true
        }
        val only = fixtureSong("none", "qa-only")
        withContext(Dispatchers.Main) { client.play(only, listOf(only,item("keep"))) }
        until("notice-unavailable") { !client.isPlaying.value && client.playback.value.issue == "notice" }
        assertEquals(0,client.playback.value.queueIdx)
        assertEquals(2,client.playback.value.queue.size)
        assertEquals("none",client.playback.value.queue.first().key)
        assertEquals(approvalsBefore + 2, OutputProbe.approvals)
        assertEquals(warningsBefore + 3, OutputProbe.notices)
        assertEquals(0, OutputProbe.audibleNotices)
        for ((key,ms) in listOf("short-declared" to 6_000L,"short-unknown" to null)) {
            val track = fixtureSong(key, "qa-short", ms)
            withContext(Dispatchers.Main) { client.play(track,listOf(track)) }
            until(key) {
                client.currentMediaId.value == key && client.isPlaying.value &&
                    client.durationMs.value in 5_800..6_500 && OutputProbe.advancingSince > 0
            }
        }
        val held = fixtureSong("delayed", "qa-late")
        withContext(Dispatchers.Main) { client.play(held,listOf(held)) }
        until("notice-wait") { delayed.get() >= 1 && client.isBuffering.value }
        withContext(Dispatchers.Main) { client.toggle() }
        delay(1700)
        assertFalse(client.isPlaying.value)
        assertEquals(approvalsBefore + 4, OutputProbe.approvals)
        val previous = delayed.get()
        withContext(Dispatchers.Main) { client.play(held,listOf(held)) }
        until("notice-switch") { delayed.get() > previous && client.isBuffering.value }
        withContext(Dispatchers.Main) { client.playLocal(mp3.uri,mp3.name,mp3.artist) }
        until("notice-switched") { client.isPlaying.value && client.currentMediaId.value?.startsWith("local:") == true }
        delay(1600)
        assertTrue(client.isPlaying.value && client.currentMediaId.value?.startsWith("local:") == true)
        assertEquals(approvalsBefore + 4, OutputProbe.approvals)
        assertEquals(0,OutputProbe.audibleNotices)
        Log.i("LisnQA","notice-check size=$byteCount rejected=3 audible=0 short=2 pause=ok switch=ok queue=ok")
    }

    private suspend fun verifyPinnedPlugins(base: String) = withContext(Dispatchers.IO) {
        val replies = linkedMapOf<String, String>()
        // 同步取消、异步取消和未清除的竞速超时都不能拖住已经完成的调用。
        com.glass.lisn.engine.MusicFreeHost("timer-test","timer-test").use { host ->
            host.load("""
                let fired = 0;
                module.exports = {
                    platform:'test', version:'1', getMediaSource:async () => ({}),
                    search:async () => {
                        const cancelled = setTimeout(() => fired++, 0);
                        clearTimeout(cancelled);
                        const guard = setTimeout(() => fired++, 30000);
                        const label = await new Promise(done => setTimeout(done, 15, 'ok'));
                        clearTimeout(guard);
                        setTimeout(() => fired++, 30000);
                        return {data:[{title:label, value:fired}], isEnd:true};
                    }
                };
            """.trimIndent())
            repeat(2) {
                val result = kotlinx.coroutines.withTimeout(4000) { host.searchMusic("probe",1) }
                val item = result.second.single()
                check(item["title"] == "ok" && (item["value"] as? Number)?.toInt() == 0)
            }
            Log.i("LisnQA","timers cancel=ok pending=ok repeat=ok")
        }
        val roster = context.assets.open("musicfree-subscription.json").bufferedReader().use {
            com.glass.lisn.engine.MusicSubscription.decode(it.readText())
        }
        check(roster.plugins.map { it.id }.toSet() == setOf("sub-wy", "sub-tx"))
        val failures = mutableListOf<String>()
        for (plugin in roster.plugins) {
            val file = java.io.File(context.cacheDir, "lisn-qa/${plugin.id}.js")
            val body = file.readText()
            roster.verify(plugin.id,body)
            com.glass.lisn.engine.MusicFreeHost(plugin.id,plugin.name).use { host ->
                try {
                    host.load(body)
                    Log.i("LisnQA","subscription id=${plugin.id} version=${host.version} registered=true")
                    check(host.version == plugin.version)
                } catch (e: Exception) {
                    Log.e("LisnQA","subscription id=${plugin.id} error=${e.javaClass.simpleName}")
                    failures.add(plugin.id)
                }
            }
        }
        val lxRows = com.glass.lisn.engine.lx.ReviewedLx.read(context)
        check(lxRows.single().id == "pack-xinglan")
        for (row in lxRows) {
            Log.i("LisnQA","loading id=${row.id}")
            val code = java.io.File(context.cacheDir,"lisn-qa/${row.id}.js").readText()
            row.verify(code)
            var step = "load"
            com.glass.lisn.engine.lx.LxScriptHost(row.id,row.name,row.version).use { host ->
                try {
                    host.run(code)
                    Log.i("LisnQA","subscription id=${row.id} registered=true")
                    // 在第二个测试宿主内替换 HTTP 回调，保留生产宿主的注册和曲目转换流程。
                    // 不向真实服务提交任何曲目，校验脚本返回值只能是当前 MockWebServer 地址。
                    check(row.id.matches(Regex("pack-[a-z0-9-]+")))
                    val url = "$base/qa-${row.id}"
                    val stub = """
                        globalThis.lx.request = function(address, options, callback) {
                            const url = '$url';
                            const reply = {statusCode:200,headers:{'content-type':'application/json'},
                                body:{code:200,status:200,success:true,url:url,
                                    data:{url:url,name:'LISN-QA',artist:'LISN',title:'LISN-QA',singer:'LISN'},
                                    title:'LISN-QA',singer:'LISN'}};
                            Promise.resolve().then(function() { callback(null,reply); });
                            return function() {};
                        };
                    """.trimIndent()
                    com.glass.lisn.engine.lx.LxScriptHost(row.id,row.name,row.version).use { fixture ->
                        step = "stub"
                        fixture.run(stub + "\n" + code)
                        val quality = (fixture.sources["kw"]?.get("qualitys") as? List<*>)
                            ?.filterIsInstance<String>()?.let { available ->
                                listOf("128k", "320k", "flac").firstOrNull { it in available }
                            } ?: error("缺少测试平台音质")
                        val origin = SongOrigin("qa", "kw", "99990001234")
                        val song = Song("qa-" + row.id, "LISN-QA", "LISN", durationMs = 186000L, origins = listOf(origin))
                        val info = com.glass.lisn.engine.lx.buildMusicInfo(origin,song)
                        step = "resolve"
                        val parsed = kotlinx.coroutines.withTimeout(10_000) { fixture.resolveMusicUrl("kw",quality,info) }
                        check(parsed == url) { "模拟解析返回不匹配" }
                        replies["qa-" + row.id] = parsed
                    }
                } catch (e:Exception) {
                    val reason = Regex("ReferenceError|SyntaxError|TypeError|UnknownHost|not a function|timeout|read.only|undefined|not writable|not defined|permission denied",RegexOption.IGNORE_CASE)
                        .findAll(e.message.orEmpty()).take(3).joinToString(",") { it.value }
                    Log.e("LisnQA","subscription id=${row.id} step=$step error=${e.javaClass.simpleName} reason=$reason")
                    failures.add(row.id)
                }
            }
        }
        check(failures.isEmpty()) { "插件未完成注册或模拟解析：$failures" }
        replies.toMap()
    }

    @Test fun verifyPlayback() {
        assumeTrue(args.getString("lisnQA") == "isolated" && (Build.HARDWARE.contains("ranchu") || Build.MODEL.contains("sdk")))
        check(Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1) { "测试设备必须离线" }
        runBlocking {
            fun key(code: Int) {
                val fd = inst.uiAutomation.executeShellCommand("input keyevent $code")
                android.os.ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.readBytes() }
            }
            val files = DownloadManager.scanLibrary(context)
            val mp3 = files.first { it.name == "Tone 186" && it.artist == "LISN" }
            val flac = files.first { it.name == "Tone 40" && it.artist == "LISN" }
            // 在临时目录读取 0.2.6 原有的 playlists.json 结构，不能改动应用歌单。
            val legacyDir = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "legacy-").toFile()
            val legacyFile = java.io.File(legacyDir, "playlists.json")
            val raw = """{"playlists":[{"id":"legacy","name":"LISN-2","createdAt":1,"songs":[
                {"key":"local:${mp3.uri}","name":"Tone 186","artist":"LISN","origins":[
                    {"providerId":"qa","platform":"qa","songId":"T186","extra":{"marker":"QA1"}}]},
                {"key":"local:${flac.uri}","name":"Tone 40","artist":"LISN","album":"FLAC"}]}]}"""
            val legacySongs = try {
                legacyFile.writeText(raw)
                val storage = PlaylistStore(object : android.content.ContextWrapper(context) {
                    override fun getFilesDir() = legacyDir
                })
                val originalList = storage.list().single()
                assertEquals(listOf("local:${mp3.uri}", "local:${flac.uri}"), originalList.songs.map { it.key })
                assertEquals("QA1", originalList.songs.first().origins.single().extra["marker"])
                assertEquals(originalList, PortablePlaylist.decode(checkNotNull(storage.exportJson("legacy"))))
                assertEquals(raw, legacyFile.readText())
                originalList.songs
            } finally {
                legacyFile.delete()
                legacyDir.delete()
            }
            val bytes = context.contentResolver.openInputStream(mp3.uri.toUri())!!.use { it.readBytes() }
            val shortFile = files.first { it.name == "Tone 6" && it.artist == "LISN" }
            val short = context.contentResolver.openInputStream(shortFile.uri.toUri())!!.use { it.readBytes() }
            check(short.size < 101_273)
            val noticeBytes = short.copyOf(101_273)
            val noticeLookups = AtomicInteger()
            val delayed = AtomicInteger()
            val lateRequests = AtomicInteger()
            val standbyRequests = AtomicInteger()
            val server = MockWebServer()
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val base = "http://127.0.0.1:${server.port}"
            val pluginReplies = try {
                if (args.getString("plugins") == "1") verifyPinnedPlugins(base) else emptyMap()
            } catch (failure: Throwable) {
                server.shutdown()
                throw failure
            }
            val leaseLookups = AtomicInteger()
            val expiredReads = AtomicInteger()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.path.orEmpty()
                    Log.i("LisnQA", "request=$path range=${request.getHeader("Range") ?: "none"}")
                    if (path.startsWith("/lookup/")) {
                        val id = path.split('/')[2]
                        if (id == "lx:qdy") noticeLookups.incrementAndGet()
                        if (id == "backup-ready") standbyRequests.incrementAndGet()
                        val address = if (id == "good" && path.endsWith("/lease") &&
                            leaseLookups.incrementAndGet() == 1) "limited" else id
                        val reply = MockResponse().setHeader("Content-Type", "application/json")
                            .setBody("""{"url":"${pluginReplies[id] ?: "$base/$address"}"}""")
                        if (path.endsWith("/slow")) reply.setBodyDelay(1, TimeUnit.SECONDS)
                        return reply
                    }
                    if (path == "/bad") return MockResponse().setHeader("Content-Type", "text/html").setBody("<html>expired</html>")
                    val from = request.getHeader("Range")?.substringAfter("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
                    // 过期后包括播放器退回较早字节位置发起的请求，也一律返回 410。
                    if (path == "/limited" && (from > 1_500_000 || expiredReads.get() > 0)) {
                        expiredReads.incrementAndGet()
                        return MockResponse().setResponseCode(410)
                    }
                    val body = when (path) {
                        "/lx:qdy", "/only-notice", "/held-notice" -> noticeBytes
                        "/wrong-duration", "/real-short" -> short
                        else -> bytes
                    }
                    if (from >= body.size) return MockResponse().setResponseCode(416)
                    val response = MockResponse().setHeader("Content-Type", "audio/mpeg").setHeader("Accept-Ranges", "bytes")
                    if (path == "/lagging") {
                        lateRequests.incrementAndGet()
                        response.setHeadersDelay(6300, TimeUnit.MILLISECONDS)
                    }
                    if (path == "/held-notice") {
                        delayed.incrementAndGet()
                        response.setHeadersDelay(1400, TimeUnit.MILLISECONDS)
                    }
                    if (from > 0) response.setResponseCode(206).setHeader("Content-Range", "bytes $from-${body.lastIndex}/${body.size}")
                    return response.setBody(Buffer().write(body, from, body.size - from))
                }
            }
            val original = EngineHub.settings.get()
            val templates = EngineHub.loadTemplates()
            val enabledLx = EngineHub.registry.lx.entries.filter { it.enabled }
            val enabledMf = EngineHub.registry.mf.entries.filter { it.enabled }
            enabledLx.forEach { EngineHub.registry.lx.setEnabled(it.id, false) }
            enabledMf.forEach { EngineHub.registry.mf.setEnabled(it.id, false) }
            EngineHub.settings.patch(original.copy(autoCheckUpdates = false, mode = "auto", pinnedProviderId = null,
                reliablePlayback = true, playMode = "loop", quality = "128k"))
            val fixtures = listOf(
                "bad" to "qa", "good" to "qa", "lx:qdy" to "qa-account", "replacement" to "qa-account",
                "wrong-duration" to "qa-duration", "normal" to "qa-duration", "only-notice" to "qa-only",
                "real-short" to "qa-short", "held-notice" to "qa-late", "late-backup" to "qa-late",
                "lagging" to "qa-stall", "backup-ready" to "qa-stall"
            ) + pluginReplies.keys.map { it to it }
            EngineHub.saveTemplates(fixtures.map { (id, platform) ->
                HttpSourceConfig(id, id, "$base/lookup/$id/{songId}", platforms = listOf(platform),
                    qualities = if (platform == "qa") listOf("128k") else listOf("128k","320k","flac"))
            })
            EngineHub.rebuild()
            val signal = if (args.getString("signal") == "1") ToneProbe() else null
            if (signal != null) OutputProbe.testProcessor = { TeeAudioProcessor(signal) }
            suspend fun checkTone(expected: Int, tag: String = "pcm") {
                signal ?: return
                signal.begin()
                until("$tag-$expected") { signal.reading != null }
                val reading = checkNotNull(signal.reading)
                Log.i("LisnQA", "$tag expected=$expected hz=${reading.hz} rms=${reading.rms} frames=${reading.frames}")
                assertTrue("解码幅度过低", reading.rms > 0.0002)
                assertEquals(expected.toDouble(), reading.hz, 10.0)
            }
            // 按真实入口先启动前台页面，随后在后台验证同一个 MediaSession。
            val activity = inst.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            inst.waitForIdleSync()
            try {
                val coldClick = SystemClock.elapsedRealtime()
                withContext(Dispatchers.Main) {
                    client = PlayerClient(context)
                    client.playLocal(mp3.uri, mp3.name, mp3.artist)
                }
                until("cold-local-mp3") { client.isPlaying.value && client.durationMs.value > 185000 && client.positionMs.value > 0 }
                until("cold-output") { OutputProbe.advancingSince >= coldClick }
                Log.i("LisnQA", "cold-mp3-output ms=${OutputProbe.advancingSince - coldClick}")
                checkTone(440)
                withContext(Dispatchers.Main) { client.seekTo(145_300) }
                until("seek") { client.isPlaying.value && client.positionMs.value > 145_650 }
                withContext(Dispatchers.Main) { client.toggle() }
                until("pause") { !client.isPlaying.value }
                delay(400)
                assertFalse(client.isPlaying.value)
                withContext(Dispatchers.Main) { client.toggle() }
                until("resume") { client.isPlaying.value && client.positionMs.value > 146000 }
                withContext(Dispatchers.Main) { client.play(legacySongs[1], legacySongs, 1) }
                until("local-flac") { client.isPlaying.value && client.durationMs.value in 39000..41000 && client.positionMs.value > 0 }
                assertEquals(1, client.playback.value.queueIdx)
                assertEquals(legacySongs, client.playback.value.queue)
                Log.i("LisnQA", "legacy-playlist songs=2 index=1 metadata=ok unchanged=true")
                checkTone(660)
                val warmClick = SystemClock.elapsedRealtime()
                withContext(Dispatchers.Main) { client.playLocal(mp3.uri, mp3.name, mp3.artist) }
                until("warm-mp3") {
                    client.isPlaying.value && client.durationMs.value > 185000 && client.positionMs.value > 0 &&
                        OutputProbe.advancingSince >= warmClick
                }
                Log.i("LisnQA", "warm-mp3-output ms=${OutputProbe.advancingSince - warmClick}")
                // 带 MP3 扩展名的两秒空白 WAV。快速探测识别不了时仍应由通用探测器接管。
                val mislabeled = java.io.File.createTempFile("qa-legacy-", ".mp3", context.cacheDir)
                try {
                    val size = 44_100 * 2 * 2
                    val wav = ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN)
                        .put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray())
                        .putInt(16).putShort(1).putShort(1).putInt(44_100).putInt(88_200)
                        .putShort(2).putShort(16).put("data".toByteArray()).putInt(size)
                    mislabeled.writeBytes(wav.array())
                    withContext(Dispatchers.Main) {
                        client.playLocal(android.net.Uri.fromFile(mislabeled).toString(), "QA legacy", "LISN")
                    }
                    until("local-probe-fallback") {
                        client.isPlaying.value && client.durationMs.value in 1900..2100 && client.positionMs.value > 0
                    }
                } finally {
                    mislabeled.delete()
                }
                for (id in pluginReplies.keys) {
                    val song = Song(id,"LISN-QA","LISN", durationMs = 186000L,
                        origins = listOf(SongOrigin("fixture",id,"99990001234")))
                    val started = SystemClock.elapsedRealtime()
                    withContext(Dispatchers.Main) { client.play(song,listOf(song)) }
                    until("play-$id") {
                        client.currentMediaId.value == id && client.isPlaying.value && client.durationMs.value > 185000 &&
                            client.playback.value.resolveInfo?.startsWith("$id/") == true &&
                            OutputProbe.advancingSince >= started && client.positionMs.value > 200
                    }
                    checkTone(440, "plugin-$id")
                    Log.i("LisnQA", "plugin-audio id=${id.removePrefix("qa-")} decoded=true")
                }
                checkNoticePlayback(mp3,noticeBytes.size,noticeLookups,delayed)
                val slowOrigin = Song("stall", "LISN-QA", "LISN", durationMs = 186_000L,
                    origins = listOf(SongOrigin("fixture","qa-stall","stall")))
                val waitStart = SystemClock.elapsedRealtime()
                withContext(Dispatchers.Main) { client.play(slowOrigin, listOf(slowOrigin, item("keep"))) }
                until("first-byte-failover", 12_000) {
                    client.currentMediaId.value == "stall" && client.isPlaying.value && OutputProbe.advancingSince > waitStart &&
                        client.playback.value.resolveInfo?.startsWith("backup-ready/") == true
                }
                assertEquals(0, client.playback.value.queueIdx)
                assertEquals(1, lateRequests.get())
                assertEquals(1, standbyRequests.get())
                Log.i("LisnQA", "standby-check primary=1 secondary=1 totalMs=${SystemClock.elapsedRealtime()-waitStart}")
                val queue = listOf(item("online"), item("next"))
                withContext(Dispatchers.Main) { client.play(queue.first(), queue) }
                until("http-failover", 14_000) {
                    client.playback.value.resolveInfo?.startsWith("good/") == true &&
                        client.currentMediaId.value == "online" && client.isPlaying.value && client.positionMs.value > 0
                }
                assertEquals(0, client.playback.value.queueIdx)
                withContext(Dispatchers.Main) { client.setPinned("bad"); client.play(queue.first(), queue) }
                until("locked") { client.playback.value.issue == "locked" && !client.isPlaying.value }
                assertEquals(0, client.playback.value.queueIdx)
                withContext(Dispatchers.Main) { client.setPinned(null); client.retry() }
                until("retry") { client.isPlaying.value && client.playback.value.issue == null }
                val stopsBefore = OutputProbe.stops
                // 保留原先的高频切歌节奏，再单独等待每首音频时钟推进。
                val burst = mutableListOf<Long>()
                repeat(20) { n ->
                    val song = item("burst-$n")
                    val started = SystemClock.elapsedRealtime()
                    withContext(Dispatchers.Main) { client.play(song, listOf(song)) }
                    until("burst-$n", 14_000) {
                        client.currentMediaId.value == song.key && client.isPlaying.value &&
                            client.positionMs.value > 0 && client.playback.value.resolveInfo?.startsWith("good/") == true
                    }
                    burst += SystemClock.elapsedRealtime() - started
                }
                burst.sort()
                Log.i("LisnQA", "burst20 p50=${burst[9]} p95=${burst[18]} max=${burst[19]} stops=${OutputProbe.stops - stopsBefore}")
                assertTrue("连续切歌未达到 95% 在五秒内", burst[18] < 5000)
                val samples = mutableListOf<Long>()
                val audibleStarts = mutableListOf<Long>()
                repeat(20) { n ->
                    val sample = item("sample-$n")
                    val startsBefore = OutputProbe.audioStarts
                    val started = SystemClock.elapsedRealtime()
                    withContext(Dispatchers.Main) { client.play(sample, listOf(sample)) }
                    until("sample-$n", 14_000) {
                        client.currentMediaId.value == sample.key && client.isPlaying.value &&
                            client.positionMs.value > 0 && client.playback.value.resolveInfo?.startsWith("good/") == true
                    }
                    samples += SystemClock.elapsedRealtime() - started
                    until("output-$n", 6_000) {
                        client.currentMediaId.value == sample.key && client.isPlaying.value &&
                            OutputProbe.audioStarts > startsBefore && OutputProbe.advancingSince >= started
                    }
                    audibleStarts += OutputProbe.advancingSince - started
                    Log.i("LisnQA", "start-$n controller=${samples.last()} advancing=${audibleStarts.last()}")
                }
                samples.sort()
                audibleStarts.sort()
                Log.i("LisnQA", "http20 p50=${samples[9]} p95=${samples[18]} max=${samples[19]}")
                Log.i("LisnQA", "output20 p50=${audibleStarts[9]} p95=${audibleStarts[18]} max=${audibleStarts[19]} stops=${OutputProbe.stops - stopsBefore}")
                assertEquals("切歌间出现意外停止", stopsBefore, OutputProbe.stops)
                assertTrue("受控起播未达到 95% 在五秒内", samples[18] < 5000)
                assertTrue("受控音频输出未达到 95% 在五秒内", audibleStarts[18] < 5000)
                // 在缓冲位置之外跳转，暂停后切换首选音质，实际候选仅支持 128k。
                withContext(Dispatchers.Main) { client.seekTo(145_300) }
                until("http-seek") { client.isPlaying.value && client.positionMs.value > 145_600 }
                withContext(Dispatchers.Main) { client.toggle() }
                until("quality-pause") { !client.isPlaying.value }
                val pausedAt = client.positionMs.value
                val requestAt = OutputProbe.audioStarts
                // 明确复现失败来源在冷却期后重新排到前面，不依赖测试机速度。
                val badHealth = EngineHub.registry.providers.first { it.id == "bad" }.health
                badHealth.lastPlaybackFailure = System.currentTimeMillis() - 61_000
                val priorFailureCount = badHealth.playbackFailures
                EngineHub.registry.providers.first { it.id == "good" }.health.lastPlaybackOk = 0
                withContext(Dispatchers.Main) {
                    EngineHub.settings.patch(EngineHub.settings.get().copy(quality = "flac"))
                    client.qualityChanged()
                }
                until("quality-paused") {
                    !client.isPlaying.value && !client.playback.value.loading && !client.isBuffering.value &&
                        !client.playback.value.recovering && client.playback.value.resolveInfo?.endsWith("/128k") == true &&
                        kotlin.math.abs(pausedAt - client.positionMs.value) < 1000
                }
                assertEquals(requestAt, OutputProbe.audioStarts)
                assertTrue("暂停换音质应在错误响应后继续准备备用来源", badHealth.playbackFailures > priorFailureCount)
                assertFalse(client.playback.value.recovering)
                Log.i("LisnQA", "quality-failover paused=true backup=good")
                withContext(Dispatchers.Main) { client.toggle() }
                until("quality-resume") {
                    client.isPlaying.value && client.positionMs.value in (pausedAt + 150)..(pausedAt + 4000)
                }
                EngineHub.settings.patch(EngineHub.settings.get().copy(quality = "128k"))
                if (signal != null) {
                    // 第一次地址在 145.3 秒附近的范围请求过期。第二次地址可用。
                    val lease = item("lease")
                    withContext(Dispatchers.Main) {
                        client.setPinned("good")
                        client.play(lease, listOf(lease))
                    }
                    until("lease-start") {
                        client.currentMediaId.value == lease.key && client.isPlaying.value && client.positionMs.value > 50
                    }
                    withContext(Dispatchers.Main) { client.seekTo(145_300) }
                    until("lease-refreshed", 14_000) {
                        leaseLookups.get() == 2 && client.playback.value.recovering &&
                            client.currentMediaId.value == lease.key && client.isPlaying.value && client.positionMs.value > 145_500
                    }
                    assertTrue("旧地址并未过期", expiredReads.get() > 0)
                    Log.i("LisnQA", "lease rejectedReads=${expiredReads.get()} lookups=${leaseLookups.get()}")
                    assertTrue("换址后跳过了故障段", client.positionMs.value < 150_000)
                    until("lease-stable", 46_000) {
                        !client.playback.value.recovering && client.positionMs.value > 175_300 &&
                            client.isPlaying.value && client.currentMediaId.value == lease.key
                    }
                    assertEquals(2, leaseLookups.get())
                    withContext(Dispatchers.Main) { client.setPinned(null) }
                }
                val library = List(600) { i ->
                    item("long$i").copy(origins = listOf(SongOrigin("fixture", "qa", "long$i", extra = mapOf("detail" to "x".repeat(2048)))))
                }
                withContext(Dispatchers.Main) { client.play(library.last(), library, 599) }
                until("queue-600") {
                    client.playback.value.queue.size == 600 && client.playback.value.queueIdx == 599 &&
                        client.currentMediaId.value == "long599" && client.isPlaying.value
                }
                val slow = item("slow")
                withContext(Dispatchers.Main) { client.play(slow, listOf(slow)) }
                until("pending") { client.playback.value.loading && client.playback.value.queue.firstOrNull()?.key == "slow" }
                withContext(Dispatchers.Main) { client.toggle() }
                until("pending-cancelled", 1_000) { !client.playback.value.loading && !client.isBuffering.value }
                delay(1800)
                assertFalse("解析期间暂停后不能抢播", client.isPlaying.value)
                withContext(Dispatchers.Main) { client.toggle() }
                until("resume-pending") { client.currentMediaId.value == "slow" && client.isPlaying.value }
                withContext(Dispatchers.Main) { client.play(slow, listOf(slow)) }
                until("before-stop") { client.playback.value.loading }
                val previousStops = OutputProbe.stops
                key(86)
                until("system-stop") { !client.isPlaying.value && !client.playback.value.loading && OutputProbe.stops > previousStops }
                delay(1600)
                assertFalse("系统停止后不得抢播", client.isPlaying.value)
                assertEquals("slow", client.playback.value.queue.single().key)
                withContext(Dispatchers.Main) {
                    repeat(20) { val song = item("quick$it"); client.play(song, listOf(song)) }
                }
                until("rapid-20") { client.currentMediaId.value == "quick19" && client.isPlaying.value && client.positionMs.value > 200 }
                key(127)
                until("system-pause") { !client.isPlaying.value }
                key(126)
                until("system-resume") { client.isPlaying.value }
                val audio = context.getSystemService(AudioManager::class.java)
                val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    .setOnAudioFocusChangeListener { }.build()
                try {
                    assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, audio.requestAudioFocus(focus))
                    until("focus-lost") { !client.isPlaying.value }
                } finally {
                    audio.abandonAudioFocusRequest(focus)
                }
                until("focus-return") { client.isPlaying.value && client.currentMediaId.value == "quick19" }
                try {
                    assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, audio.requestAudioFocus(focus))
                    until("focus-lost-again") { !client.isPlaying.value }
                    key(127)
                } finally {
                    audio.abandonAudioFocusRequest(focus)
                }
                delay(1000)
                assertFalse("焦点恢复不得覆盖主动暂停", client.isPlaying.value)
                key(126)
                until("focus-manual-resume") { client.isPlaying.value && client.currentMediaId.value == "quick19" }
                val seconds = args.getString("soak")?.toIntOrNull() ?: 0
                if (seconds > 0) {
                    withContext(Dispatchers.Main) { client.setPlayMode("one") }
                    until("soak-start") { client.playMode.value == "one" }
                    until("output-ready") { OutputProbe.latest?.playing == true && OutputProbe.advancingSince > 0 }
                    key(223)
                    val power = context.getSystemService(android.os.PowerManager::class.java)
                    until("screen-off") { !power.isInteractive }
                    key(127)
                    until("screen-off-pause") { !client.isPlaying.value && OutputProbe.latest?.playing == false }
                    check(!power.isInteractive)
                    key(126)
                    until("screen-off-resume") { client.isPlaying.value && OutputProbe.latest?.playing == true }
                    check(!power.isInteractive)
                    val begin = SystemClock.elapsedRealtime()
                    var last = client.positionMs.value
                    var previousRaw = checkNotNull(OutputProbe.latest).positionMs
                    val startUnderruns = OutputProbe.underruns
                    var checks = 0
                    var next = 60
                    while (SystemClock.elapsedRealtime() - begin < seconds * 1000L) {
                        delay(5000)
                        check(!power.isInteractive)
                        val current = client.positionMs.value
                        val raw = checkNotNull(OutputProbe.latest)
                        val age = SystemClock.elapsedRealtime() - raw.sampledAt
                        val context = "client=$last->$current raw=$previousRaw->${raw.positionMs} buffered=${raw.bufferedMs} sampleAge=$age"
                        assertTrue("播放器时间样本过期 $context", age < 5000)
                        assertTrue("播放器停止 $context", raw.playing)
                        assertTrue("长时播放停止", client.isPlaying.value)
                        assertTrue("控制器进度停滞 $context", current > last || (last > 175000 && current < 15000))
                        assertTrue("实际进度停滞 $context", raw.positionMs > previousRaw || (previousRaw > 175000 && raw.positionMs < 15000))
                        assertEquals("quick19", client.currentMediaId.value)
                        last = current
                        previousRaw = raw.positionMs
                        checks++
                        val elapsed = (SystemClock.elapsedRealtime() - begin) / 1000
                        if (elapsed >= next) {
                            Log.i("LisnQA", "soak elapsed=$elapsed checks=$checks $context underruns=${OutputProbe.underruns - startUnderruns}")
                            next += 60
                        }
                    }
                    check(!power.isInteractive)
                    key(224)
                    Log.i("LisnQA", "soak-complete checks=$checks underruns=${OutputProbe.underruns - startUnderruns} elapsed=" + (SystemClock.elapsedRealtime() - begin))
                }
                withContext(Dispatchers.Main) { client.clearQueue() }
                until("clear") { !client.isPlaying.value && client.playback.value.queue.isEmpty() }
            } finally {
                OutputProbe.testProcessor = null
                if (::client.isInitialized) client.release()
                withContext(Dispatchers.Main) { activity.finish() }
                EngineHub.settings.patch(original)
                EngineHub.saveTemplates(templates)
                enabledLx.forEach { EngineHub.registry.lx.setEnabled(it.id, true) }
                enabledMf.forEach { EngineHub.registry.mf.setEnabled(it.id, true) }
                EngineHub.rebuild()
                server.shutdown()
            }
        }
    }
}
