package com.glass.lisn

import com.glass.lisn.data.SafeStorage
import com.glass.lisn.data.ListeningHistory
import com.glass.lisn.model.Song
import com.glass.lisn.data.PortablePlaylist
import com.glass.lisn.engine.ScriptAction
import com.glass.lisn.engine.ScriptSlots
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StorageAndScriptsTest {
    @get:Rule val temp = TemporaryFolder()
    private fun decode(text: String): String = text.takeIf { it.startsWith("valid-") } ?: error("损坏")
    private class TestHost(val text: String) : AutoCloseable {
        var closed = false
        override fun close() { closed = true }
    }

    @Test fun preserveLegacyAndRecoverPreviousValidCopy() {
        val file = temp.newFile("settings.json")
        file.writeText("valid-legacy")
        SafeStorage.write(file, "valid-2", ::decode)
        SafeStorage.write(file, "valid-3", ::decode)
        assertEquals("valid-legacy", File(file.path + ".original").readText())
        file.writeText("damaged")
        assertEquals("valid-2", SafeStorage.read(file, ::decode))
        SafeStorage.write(file, "valid-4", ::decode)
        assertTrue(temp.root.listFiles()!!.any { it.name.contains(".damaged-") && it.readText() == "damaged" })
        assertEquals("valid-2", File(file.path + ".previous").readText())
        assertTrue(runCatching { SafeStorage.write(file, "bad", ::decode) }.isFailure)
        assertEquals("valid-4", file.readText())
    }

    @Test fun recentPlaysAreUniqueBoundedAndCanBeClearedWithoutBackup() {
        val file = File(temp.root, "recent.json")
        val store = ListeningHistory(file)
        repeat(34) { store.remember(Song("key-$it", "测试 $it", "LISN")) }
        store.remember(Song("key-12", "测试 12", "LISN"))
        val loaded = ListeningHistory(file).apply { load() }
        assertEquals("key-12", loaded.recent.value.first().key)
        assertEquals(30, loaded.recent.value.distinctBy { it.key }.size)
        loaded.clear()
        assertEquals("[]", file.readText())
        assertFalse(File(file.path + ".previous").exists())
    }

    @Test fun importDesktopPlaylistRetainsPluginDataAndVersion() {
        val raw = """{"name":"跨端","cover":"data:image/png;base64,AA","songs":[
          {"name":"测试","artist":"LISN","key":"track","durationMs":1500.0,"origins":[
           {"providerId":"mf:dummy","platform":"kw","songId":"42","extra":{"mfItem":{"id":"42"},"picId":23}}
          ]}]}"""
        val list = PortablePlaylist.decode(raw)
        val origin = list.songs.single().origins.single()
        assertEquals("{\"id\":\"42\"}", origin.extra["__mfItem"])
        assertEquals("23", origin.extra["picId"])
        assertEquals("data:image/png;base64,AA", list.cover)
        assertEquals(1500L, list.songs.single().durationMs)
    }

    @Test fun rollbackAndFailedUpgradeDoNotLoseActiveScript() = runBlocking {
        val slots = ScriptSlots<TestHost>(temp.root)
        val first = slots.install("test", ScriptAction.LOAD, { "valid-1" }) { TestHost(decode(it)) }
        val file = File(temp.root, "scripts/test.js")
        val failed = runCatching { slots.install("test", ScriptAction.UPGRADE, { "bad" }) { TestHost(decode(it)) } }
        assertTrue(failed.isFailure)
        assertSame(first, slots.host("test"))
        assertFalse(first.closed)
        assertEquals("valid-1", file.readText())
        slots.install("test", ScriptAction.UPGRADE, { "valid-2" }) { TestHost(decode(it)) }
        assertTrue(first.closed)
        assertTrue(slots.canRollback("test"))
        slots.install("test", ScriptAction.ROLLBACK, { error("禁止联网") }) { TestHost(decode(it)) }
        assertEquals("valid-1", file.readText())
        assertEquals("valid-1", slots.host("test")!!.text)
        file.writeText("bad")
        val fresh = ScriptSlots<TestHost>(temp.root)
        fresh.install("test", ScriptAction.LOAD, { error("禁止联网") }) { TestHost(decode(it)) }
        assertEquals("valid-2", fresh.host("test")!!.text)
    }

    @Test fun disposingBusyHostWaitsForCurrentUse() = runBlocking {
        val slots = ScriptSlots<TestHost>(temp.root)
        val first = slots.install("test", ScriptAction.LOAD, { "valid-1" }) { TestHost(decode(it)) }
        val entered = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val op = async { slots.withHost("test") { entered.complete(Unit); gate.await(); it.text } }
        entered.await()
        slots.disable("test")
        assertFalse(first.closed)
        assertNull(slots.host("test"))
        gate.complete(Unit)
        assertEquals("valid-1", op.await())
        assertTrue(first.closed)
    }

    @Test fun laterDisableWinsOverPendingUpgrade() = runBlocking {
        val slots = ScriptSlots<TestHost>(temp.root)
        val entered = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val host = TestHost("v1")
        val task = async { runCatching {
            slots.install("test", ScriptAction.LOAD, { "v1" }) { entered.complete(Unit); gate.await(); host }
        } }
        entered.await()
        slots.disable("test")
        gate.complete(Unit)
        assertTrue(task.await().isFailure)
        assertTrue(host.closed)
        assertNull(slots.host("test"))
    }
}
