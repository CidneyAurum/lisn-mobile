package com.glass.lisn.engine

import com.glass.lisn.data.SafeStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

internal enum class ScriptAction { LOAD, UPGRADE, ROLLBACK }

/** 停用或替换时让正在使用旧 QuickJS 的调用先退出，再释放旧宿主。 */
private class LiveScript<T : AutoCloseable>(val value: T) {
    private val mutex = Mutex()
    private var retired = false
    private var busy = false

    suspend fun <R> use(block: suspend (T) -> R): R = mutex.withLock {
        synchronized(this) { check(!retired) { "音源已经更新" }; busy = true }
        try { block(value) }
        finally { synchronized(this) { busy = false; if (retired) value.close() } }
    }

    @Synchronized fun retire() {
        if (retired) return
        retired = true
        if (!busy) value.close()
    }
}

internal class ScriptSlots<T : AutoCloseable>(private val dir: File, private val prefix: String = "") {
    private val live = mutableMapOf<String, LiveScript<T>>()
    private val generation = mutableMapOf<String, Long>()
    private val failures = mutableSetOf<String>()

    private fun stem(id: String): String {
        require(id.matches(Regex("[a-zA-Z0-9_-]{1,100}"))) { "无效音源标识" }
        return prefix + id
    }
    private fun current(id: String) = File(dir, "scripts/" + stem(id) + ".js")
    private fun backup(id: String) = File(dir, "backup/" + stem(id) + ".previous.js")
    private fun previous(id: String): File? {
        val copy = backup(id)
        if (copy.isFile) return copy
        val name = stem(id) + "."
        return copy.parentFile?.listFiles()?.filter {
            it.isFile && it.name.startsWith(name) && it.name.removePrefix(name).matches(Regex("[0-9]+[.]js"))
        }?.maxByOrNull { it.name }
    }
    fun canRollback(id: String) = previous(id) != null
    @Synchronized fun failed(id: String) = id in failures
    @Synchronized fun host(id: String): T? = live[id]?.value
    suspend fun <R> withHost(id: String, block: suspend (T) -> R): R {
        val slot = synchronized(this) { live[id] } ?: error("音源尚未就绪")
        return slot.use(block)
    }

    @Synchronized private fun advance(id: String): Long {
        val revision = (generation[id] ?: 0L) + 1L
        generation[id] = revision
        return revision
    }

    @Synchronized fun disable(id: String) {
        advance(id)
        failures.remove(id)
        live.remove(id)?.retire()
    }

    suspend fun install(
        id: String, action: ScriptAction,
        fetchCode: suspend () -> String, validate: suspend (String) -> T
    ): T {
        val version = advance(id)
        val file = current(id)
        val old = if (file.isFile) file.readText() else null
        val copy = previous(id)
        var candidate: T? = null
        suspend fun checked(text: String): T {
            require(text.isNotBlank() && text.toByteArray().size <= 2 * 1024 * 1024) { "脚本内容无效" }
            return validate(text)
        }
        try {
            var text: String
            var restoring = false
            try {
                text = when (action) {
                    ScriptAction.LOAD -> old ?: fetchCode()
                    ScriptAction.UPGRADE -> fetchCode()
                    ScriptAction.ROLLBACK -> copy?.readText() ?: error("没有可回退版本")
                }
                candidate = checked(text)
            } catch (e: Exception) {
                if (e is CancellationException || action != ScriptAction.LOAD || copy == null) throw e
                restoring = true
                text = copy.readText()
                candidate = checked(text)
            }
            currentCoroutineContext().ensureActive()
            val next = requireNotNull(candidate)
            synchronized(this) {
                check(generation[id] == version) { "操作已经取消" }
                if (text != old) {
                    if (old != null) {
                        val dest = if (restoring || id !in live) File(file.path + ".preserved") else backup(id)
                        SafeStorage.replace(dest, old)
                    }
                    SafeStorage.replace(file, text)
                }
                live.put(id, LiveScript(next))?.retire()
                failures.remove(id)
            }
            return next
        } catch (e: Throwable) {
            candidate?.close()
            synchronized(this) {
                if (generation[id] == version && id !in live && e !is CancellationException) failures.add(id)
            }
            throw e
        }
    }
}
