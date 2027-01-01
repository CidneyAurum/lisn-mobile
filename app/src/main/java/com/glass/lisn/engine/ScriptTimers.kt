@file:OptIn(com.dokar.quickjs.ExperimentalQuickJsApi::class)

package com.glass.lisn.engine

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.asyncFunction
import com.dokar.quickjs.binding.function
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * QuickJS 会等待宿主异步任务结束。只在 JS 层忽略已取消的回调仍会拖住解析。
 * 先同步登记，再异步等待，保证同一个 JS 事件内立即 clearTimeout 也能取消。
 * ScriptSlots 保证同一实例的调用串行执行，实例之间不共享计时器。
 */
internal class ScriptTimers {
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<Unit>>()
    private var sequence = 0

    @Synchronized
    fun create(): Int {
        check(pending.size < 2048) { "插件创建了过多计时器" }
        do {
            sequence = if (sequence == Int.MAX_VALUE) 1 else sequence + 1
        } while (pending.putIfAbsent(sequence, CompletableDeferred()) != null)
        return sequence
    }

    suspend fun awaitFire(id: Int, milliseconds: Long): Boolean {
        val signal = pending[id] ?: return false
        return try {
            val stopped = withTimeoutOrNull(milliseconds.coerceIn(0L, 60_000L)) {
                signal.await()
                true
            }
            stopped == null && pending.remove(id, signal)
        } finally {
            pending.remove(id, signal)
        }
    }

    fun cancel(id: Int) {
        pending.remove(id)?.complete(Unit)
    }

    fun cancelAll() {
        pending.keys.toList().forEach(::cancel)
    }

    suspend fun install(js: QuickJs) {
        js.function("__lisnNewTimer") { _ -> create() }
        js.function("__lisnStopTimer") { args ->
            num(args.firstOrNull())?.toInt()?.let(::cancel)
            null
        }
        js.asyncFunction("__lisnWaitTimer") { args ->
            awaitFire(num(args.getOrNull(0))?.toInt() ?: 0, num(args.getOrNull(1))?.toLong() ?: 0L)
        }
        js.evaluate<Any?>(PRELUDE, filename = "lisn-timers.js")
    }

    companion object {
        private const val PRELUDE = """
            (function(G) {
                const active = new Set();
                function clear(handle) {
                    const id = Number(handle);
                    if (active.delete(id)) G.__lisnStopTimer(id);
                }
                function stopPending() { active.forEach(clear); }
                G.clearTimeout = clear;
                G.setTimeout = function(fn, ms, ...args) {
                    if (typeof fn !== 'function') throw new TypeError('Timer requires a callback');
                    const id = G.__lisnNewTimer();
                    active.add(id);
                    G.__lisnWaitTimer(id, Math.min(60000, Math.max(0, Number(ms) || 0))).then(
                        function(fired) {
                            if (active.delete(id) && fired) {
                                try { fn(...args); } catch (_) { /* 隔离第三方回调错误 */ }
                            }
                        },
                        function() { active.delete(id); }
                    );
                    return id;
                };
                G.__lisnCall = async function(task) {
                    stopPending();
                    try { return await task(); }
                    finally { stopPending(); }
                };
            })(globalThis);
        """
    }
}
