package com.glass.lisn.data

import android.content.Context
import com.glass.lisn.engine.SourcePolicy
import com.glass.lisn.engine.json
import com.glass.lisn.model.Settings
import kotlinx.serialization.Serializable

@Serializable
private data class SettingsAll(val settings: Settings)

class SettingsStore(context: Context) {
    val retiredPin: String?
    private val file = java.io.File(context.filesDir, "settings.json")

    @Volatile var data: Settings = Settings()
        private set

    init {
        val loaded = SafeStorage.read(file, ::decode)?.settings ?: Settings()
        retiredPin = loaded.pinnedProviderId?.takeIf { loaded.mode == "manual" && SourcePolicy.invalidPin(it) }
        data = if (retiredPin == null && loaded.mode == "manual" && !loaded.pinnedProviderId.isNullOrEmpty()) loaded
            else loaded.copy(mode = "auto", pinnedProviderId = null)
    }

    fun get(): Settings = data

    private fun decode(raw: String) = json.decodeFromString(SettingsAll.serializer(), raw)

    @Synchronized
    fun patch(p: Settings): Settings {
        try {
            SafeStorage.write(file, json.encodeToString(SettingsAll.serializer(), SettingsAll(p)), ::decode)
            data = p
        } catch (e: Exception) {
            android.util.Log.w("LisnData", "设置保存失败，保留原版本")
        }
        return data
    }
}
