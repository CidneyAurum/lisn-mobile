package com.glass.lisn.data

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** 同目录刷盘后原子替换，保留原文件格式，旧版仍可读取。最低 Android API 26。 */
internal object SafeStorage {
    @Synchronized
    fun replace(file: File, text: String) {
        val dir = requireNotNull(file.absoluteFile.parentFile)
        dir.mkdirs()
        val temp = File.createTempFile(".lisn-", ".new", dir)
        try {
            FileOutputStream(temp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    @Synchronized
    fun <T> read(file: File, decode: (String) -> T): T? {
        for (suffix in listOf("", ".previous", ".original")) {
            val version = File(file.path + suffix)
            if (version.isFile) {
                try { return decode(version.readText()) }
                catch (_: Exception) { /* 当前版本损坏时继续尝试已验证备份 */ }
            }
        }
        return null
    }

    @Synchronized
    fun write(file: File, text: String, decode: (String) -> Any) {
        decode(text)
        if (file.isFile) {
            val before = file.readText()
            if (text == before) return
            if (runCatching { decode(before) }.isSuccess) {
                val original = File(file.path + ".original")
                if (!original.exists()) replace(original, before)
                replace(File(file.path + ".previous"), before)
            } else {
                replace(File(file.path + ".damaged-" + System.currentTimeMillis()), before)
            }
        }
        replace(file, text)
    }
}
