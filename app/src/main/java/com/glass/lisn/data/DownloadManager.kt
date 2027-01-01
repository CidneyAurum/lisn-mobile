package com.glass.lisn.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.MediaStore
import com.glass.lisn.engine.ResolveResult
import com.glass.lisn.engine.SourceRegistry
import com.glass.lisn.engine.http
import com.glass.lisn.engine.consume
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentHashMap
import com.glass.lisn.model.DownloadItem
import com.glass.lisn.model.DownloadStatus
import com.glass.lisn.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.core.app.NotificationCompat
import okhttp3.Request
import java.io.File

/** 下载管理:解析 → 下载 → 写入媒体库(MediaStore),状态流驱动 UI */
class DownloadManager(private val context: Context, private val registry: () -> SourceRegistry) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _queue = MutableStateFlow<List<DownloadItem>>(emptyList())
    val queue: StateFlow<List<DownloadItem>> = _queue
    private val jobs = ConcurrentHashMap<String, Job>()
    private val slots = Semaphore(2)
    private val songsById = mutableMapOf<String, Song>()

    private fun ensureChannel(nm: NotificationManager) {
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel("download", "下载", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
    }

    private fun notifyDone(item: DownloadItem, ok: Boolean, detail: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        ensureChannel(nm)
        val title = if (ok) "下载完成" else "下载失败"
        val text = "${item.artist} - ${item.name} · ${item.quality.uppercase()}" + (if (!ok) " ($detail)" else "")
        val n = NotificationCompat.Builder(context, "download")
            .setSmallIcon(if (ok) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_notify_error)
            .setContentTitle(title).setContentText(text)
            .setAutoCancel(true).build()
        runCatching { nm.notify(item.id.hashCode(), n) }
    }

    private fun patch(id: String, transform: (DownloadItem) -> DownloadItem) {
        _queue.update { queue -> queue.map { if (it.id == id) transform(it) else it } }
    }

    fun enqueue(song: Song, quality: String): DownloadItem {
        val item = DownloadItem(
            id = "dl-${System.currentTimeMillis().toString(36)}-${(0..46655).random().toString(36)}",
            name = song.name,
            artist = song.artist,
            album = song.album,
            quality = quality,
            status = DownloadStatus.WAITING,
            createdAt = System.currentTimeMillis()
        )
        _queue.update { listOf(item) + it }
        synchronized(songsById) { songsById[item.id] = song }
        val task = scope.launch(start = CoroutineStart.LAZY) { slots.withPermit { run(item.id, song, quality) } }
        jobs[item.id] = task
        task.invokeOnCompletion { cause ->
            jobs.remove(item.id, task)
            if (cause is kotlinx.coroutines.CancellationException) patch(item.id) {
                if (it.status == DownloadStatus.COMPLETED) it else it.copy(status = DownloadStatus.CANCELLED)
            }
        }
        task.start()
        return item
    }

    private suspend fun run(id: String, song: Song, quality: String) {
        try {
            patch(id) { it.copy(status = DownloadStatus.RESOLVING) }
            val res: ResolveResult = registry().resolveUrl(song, quality)
            patch(id) { it.copy(status = DownloadStatus.DOWNLOADING, sourceId = res.providerId, platform = res.platform) }
            val ext = if (res.quality == "flac") "flac" else "mp3"
            val safeName = "${song.artist.take(60).replace(Regex("[\\\\/:*?\"<>|]"), "_")} - ${song.name.take(80).replace(Regex("[\\\\/:*?\"<>|]"), "_")}.$ext"
            val saved = downloadToLibrary(res.url, safeName, song) { received, total ->
                patch(id) {
                    it.copy(
                        received = received, total = total,
                        progress = if (total > 0) received.toFloat() / total else it.progress
                    )
                }
            }
            patch(id) { it.copy(status = DownloadStatus.COMPLETED, progress = 1f, filePath = saved) }
            notifyDone(_queue.value.find { it.id == id } ?: DownloadItem(id = id, name = song.name, artist = song.artist, quality = quality), true, "")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            val reason = "保存失败，请检查网络和存储空间"
            patch(id) { it.copy(status = DownloadStatus.FAILED, error = reason) }
            _queue.value.find { it.id == id }?.let { notifyDone(it, false, reason) }
        }
    }

    private suspend fun downloadToLibrary(
        url: String, fileName: String, song: Song, onProgress: (Long, Long) -> Unit
    ): String = withContext(Dispatchers.IO) {
        val client = http.newBuilder().build()
        val req = Request.Builder().url(url)
            .header("User-Agent", com.glass.lisn.engine.UA).build()
        val owner = currentCoroutineContext()
        client.newCall(req).consume { res ->
            owner.ensureActive()
            if (!res.isSuccessful) throw RuntimeException("下载 HTTP ${res.code}")
            val body = res.body ?: throw RuntimeException("空响应体")
            val total = body.contentLength()
            require(body.contentType()?.type !in setOf("text") && body.contentType()?.subtype !in setOf("json", "xml"))
            fun copyAudio(out: java.io.OutputStream) {
                body.byteStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    var received = 0L
                    var lastReport = 0L
                    while (true) {
                        owner.ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        if (received == 0L) {
                            val head = String(buf, 0, minOf(128, n), Charsets.UTF_8).trimStart()
                            require(!head.startsWith("<") && !head.startsWith("{"))
                        }
                        out.write(buf, 0, n)
                        received += n
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (now - lastReport >= 250L) { onProgress(received, total.coerceAtLeast(0)); lastReport = now }
                    }
                    check(received > 0 && (total < 0 || total == received))
                    owner.ensureActive()
                    onProgress(received, received)
                }
            }

            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Audio.Media.MIME_TYPE, if (fileName.endsWith(".flac")) "audio/flac" else "audio/mpeg")
                    if (total > 0) put(MediaStore.Audio.Media.SIZE, total)
                    put(MediaStore.Audio.Media.TITLE, song.name)
                    put(MediaStore.Audio.Media.ARTIST, song.artist.split("/").first())
                    song.album?.let { put(MediaStore.Audio.Media.ALBUM, it) }
                    put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/LISN")
                    put(MediaStore.Audio.Media.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                    ?: throw RuntimeException("无法创建媒体文件")
                try {
                    resolver.openOutputStream(uri)?.use { copyAudio(it) } ?: error("无法打开输出流")
                    owner.ensureActive()
                    values.clear()
                    values.put(MediaStore.Audio.Media.IS_PENDING, 0)
                    check(resolver.update(uri, values, null, null) == 1)
                    uri.toString()
                } catch (e: Throwable) {
                    // 只清理本任务刚插入、尚未提交的媒体行。
                    runCatching { resolver.delete(uri, null, null) }
                    throw e
                }
            } else {
                val dir = File(context.getExternalFilesDir(android.os.Environment.DIRECTORY_MUSIC), "LISN").apply { mkdirs() }
                val partial = File.createTempFile(".lisn-", ".part", dir)
                try {
                    partial.outputStream().use { copyAudio(it) }
                    owner.ensureActive()
                    var dest = File(dir, fileName)
                    var index = 1
                    while (dest.exists()) {
                        dest = File(dir, fileName.substringBeforeLast('.') + " (" + index++ + ")." + fileName.substringAfterLast('.'))
                    }
                    java.nio.file.Files.move(partial.toPath(), dest.toPath())
                    dest.absolutePath
                } finally { if (partial.exists()) partial.delete() }
            }
        }
    }

    fun cancel(id: String) { jobs[id]?.cancel() }

    fun retry(id: String) {
        val item = _queue.value.find { it.id == id } ?: return
        val song = synchronized(songsById) { songsById[id] } ?: return
        remove(id)
        enqueue(song, item.quality)
    }

    fun remove(id: String) {
        jobs[id]?.cancel()
        synchronized(songsById) { songsById.remove(id) }
        _queue.update { list -> list.filter { it.id != id } }
    }

    fun clearFinished() {
        val finished = _queue.value.filter { it.status in listOf(DownloadStatus.COMPLETED, DownloadStatus.FAILED, DownloadStatus.CANCELLED) }
            .map { it.id }.toSet()
        synchronized(songsById) { songsById.keys.removeAll(finished) }
        _queue.update { list -> list.filterNot { it.id in finished } }
    }

    companion object {
        /** 扫描媒体库中的 LISN 下载目录 */
        suspend fun scanLibrary(context: Context): List<com.glass.lisn.model.LibraryFile> =
            withContext(Dispatchers.IO) {
                val out = mutableListOf<com.glass.lisn.model.LibraryFile>()
                if (Build.VERSION.SDK_INT < 29) {
                    val dir = File(context.getExternalFilesDir(android.os.Environment.DIRECTORY_MUSIC), "LISN")
                    return@withContext dir.listFiles().orEmpty().filter { it.isFile && it.extension.lowercase() in setOf("mp3", "flac") }
                        .sortedByDescending { it.lastModified() }.map { file ->
                            com.glass.lisn.model.LibraryFile(
                                uri = android.net.Uri.fromFile(file).toString(),
                                name = file.nameWithoutExtension.substringAfter(" - "),
                                artist = file.nameWithoutExtension.substringBefore(" - ", "未知歌手"),
                                isFlac = file.extension.equals("flac", true), size = file.length(), mtime = file.lastModified()
                            )
                        }
                }
                val resolver = context.contentResolver
                val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                val proj = arrayOf(
                    MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME,
                    MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.SIZE, MediaStore.Audio.Media.DATE_MODIFIED,
                    MediaStore.Audio.Media.RELATIVE_PATH
                )
                val sel = "${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ? AND ${MediaStore.Audio.Media.IS_PENDING} = 0"
                try {
                    resolver.query(collection, proj, sel, arrayOf("Music/LISN/%"), "${MediaStore.Audio.Media.DATE_MODIFIED} DESC")?.use { c ->
                        while (c.moveToNext()) {
                            val display = c.getString(1) ?: continue
                            val m = Regex("^(?:(.+?) - )?(.+)\\.(mp3|flac)$", RegexOption.IGNORE_CASE).find(display) ?: continue
                            val uri = android.content.ContentUris.withAppendedId(collection, c.getLong(0))
                            out += com.glass.lisn.model.LibraryFile(
                                uri = uri.toString(),
                                name = m.groupValues[2],
                                artist = m.groupValues[1].ifEmpty { c.getString(2)?.takeIf { it != "<unknown>" } ?: "未知歌手" },
                                isFlac = m.groupValues[3].equals("flac", true),
                                size = c.getLong(4),
                                mtime = c.getLong(5) * 1000
                            )
                        }
                    }
                } catch (_: Throwable) { /* 无权限 */ }
                out
            }
    }
}
