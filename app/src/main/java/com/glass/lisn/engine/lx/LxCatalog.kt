package com.glass.lisn.engine.lx

import android.content.Context
import com.glass.lisn.engine.json
import java.security.MessageDigest
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

@Serializable internal data class ReviewedLx(
    val id:String, val name:String, val version:String, val repo:String, val file:String,
    val revision:String, val sha256:String
) {
    fun asEntry() = LxSourceEntry(id, name,
        rawUrl = "https://raw.githubusercontent.com/$repo/$revision/$file",
        jsdelivrUrl = "https://fastly.jsdelivr.net/gh/$repo@$revision/$file",
        repo = repo, file = file, branch = revision, enabled = false)

    fun verify(text: String) {
        val actual = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
            .joinToString("") { "%02x".format(Locale.ROOT,it) }
        check(actual == sha256) { "LX 脚本校验不一致" }
    }

    companion object {
        fun read(context: Context): List<ReviewedLx> =
            context.assets.open("lx-catalog.json").bufferedReader().use {
                json.decodeFromString(ListSerializer(serializer()), it.readText())
            }
    }
}
