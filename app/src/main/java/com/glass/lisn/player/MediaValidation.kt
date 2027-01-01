package com.glass.lisn.player

import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException
import java.net.URLDecoder

/** 只验证在线候选。文件名、来源、响应和曲目标注作为独立证据，不能只看是否约六秒。 */
internal object MediaValidation {
    private val notice = Regex("""(?:账号|帐号|账户|会员|授权|令牌|音源|服务|订阅)(?:已|已经)?(?:过期|到期|失效)|(?:account|auth|token|subscription|license|vip|api[-_]?key)[-_. ]*(?:is[-_ ]*)?(?:expired|invalid)|(?:^|[/="' ])(?:expired|expire|auth[-_]?error|过期提醒|到期提醒)\.(?:mp3|aac|m4a|flac|wav)(?:$|["'; ])""", RegexOption.IGNORE_CASE)

    fun rejectsResponse(provider: String, expectedMs: Long?, mime: String, total: Long?, file: String): Boolean {
        val path = file.take(2048)
        if (notice.containsMatchIn(runCatching { URLDecoder.decode(path, "UTF-8") }.getOrDefault(path))) return true
        if (expectedMs != null && expectedMs in 1..15_000L) return false
        return total == 101_273L && mime in setOf("audio/mpeg", "audio/mp3", "application/octet-stream") &&
            (provider == "lx:qdy" || provider == "lx:pack-feichangdao" || (expectedMs ?: 0) >= 30_000L)
    }

    fun rejectsDuration(expectedMs: Long?, actualMs: Long) =
        expectedMs != null && expectedMs >= 30_000L && actualMs in 1..15_000L && actualMs * 4 < expectedMs
}

internal class NoticeResponse : IOException("Unexpected announcement audio")

/** 对本次取流校验响应，直接使用同一连接，不额外下载预检文件。 */
internal class CheckedAudioSource(
    private val upstream: DataSource, private val provider: String, private val expectedMs: Long?
) : DataSource by upstream {
    override fun open(dataSpec: DataSpec): Long {
        val length = upstream.open(dataSpec)
        val headers = upstream.responseHeaders
        fun header(key: String) = headers.entries.firstOrNull { it.key.equals(key, true) }?.value?.firstOrNull()
        val range = header("Content-Range")
        val total = if (range != null) range.substringAfterLast('/').trim().toLongOrNull()
            else if (dataSpec.position == 0L) header("Content-Length")?.toLongOrNull() else null
        val mime = header("Content-Type").orEmpty().substringBefore(';').trim().lowercase()
        val path = (upstream.uri ?: dataSpec.uri).encodedPath.orEmpty() + " " + header("Content-Disposition").orEmpty()
        if (MediaValidation.rejectsResponse(provider, expectedMs, mime, total, path)) throw NoticeResponse()
        return length
    }
}
