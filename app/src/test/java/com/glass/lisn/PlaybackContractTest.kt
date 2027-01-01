package com.glass.lisn

import com.glass.lisn.engine.QUALITY_CHAIN
import com.glass.lisn.engine.SearchResults
import com.glass.lisn.engine.json
import com.glass.lisn.model.Song
import com.glass.lisn.model.SongOrigin
import com.glass.lisn.player.PlaybackPolicy
import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackContractTest {
    @Test fun desktopAndMobileContract() {
        val data = javaClass.classLoader!!.getResourceAsStream("playback-contract.json")!!.bufferedReader().use { it.readText() }
        val contract = json.parseToJsonElement(data).jsonObject
        assertEquals(PlaybackPolicy.BUDGET, contract.getValue("budgetMs").jsonPrimitive.long)
        assertEquals(PlaybackPolicy.MAX_OPENS, contract.getValue("maxOpens").jsonPrimitive.int)
        assertEquals(PlaybackPolicy.STABLE, contract.getValue("stableSeconds").jsonPrimitive.long * 1000L)
        assertEquals(QUALITY_CHAIN, contract.getValue("qualities").jsonObject.mapValues { entry ->
            entry.value.jsonArray.map { it.jsonPrimitive.content }
        })
        val origins = contract.getValue("origins").jsonArray.map { json.decodeFromJsonElement(SongOrigin.serializer(), it) }
        val providers = contract.getValue("mergedProviders").jsonArray.map { it.jsonPrimitive.content }
        for (item in contract.getValue("cases").jsonArray) {
            val song = json.decodeFromJsonElement(Song.serializer(), item)
            val merged = SearchResults.merge(emptyList(), origins.map { song.copy(origins = listOf(it)) }).single()
            assertEquals(song.key, merged.key)
            assertEquals(providers, merged.origins.map { it.providerId })
        }
    }
}
