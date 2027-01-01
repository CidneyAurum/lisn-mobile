package com.glass.lisn.ui.views

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.glass.lisn.ui.AppViewModel
import com.glass.lisn.ui.theme.Ok
import com.glass.lisn.ui.theme.Text2
import com.glass.lisn.ui.theme.Text3
import com.glass.lisn.ui.theme.Warn
import com.glass.lisn.ui.views.dialogs.TextInputDialog

@Composable
private fun HealthDot(status: String) {
    val color = when (status) {
        "ok" -> Ok; "error" -> MaterialTheme.colorScheme.error; "disabled", "unknown" -> Text3
        else -> Warn
    }
    Box(Modifier.size(10.dp).clip(CircleShape).background(color))
}

@Composable
fun SourcesView(vm: AppViewModel) {
    val sources = vm.sources
    val browser = androidx.compose.ui.platform.LocalUriHandler.current
    fun official(url: String) {
        runCatching { browser.openUri(url) }.onFailure { vm.showToast("未能打开官网，请先检查浏览器") }
    }
    var addHttp by remember { mutableStateOf(false) }
    var addLx by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var installing by remember { mutableStateOf(false) }
    var manage by remember { mutableStateOf(false) }
    var loadingLx by remember { mutableStateOf(false) }

    if (sources == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = vm::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", tint = Text2) }
            Text("音源中心", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            IconButton(onClick = {
                checking = true
                vm.checkUpdates { checking = false }
            }) {
                if (checking) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                else Icon(Icons.Filled.Refresh, "检查更新", tint = Text2)
            }
            IconButton(onClick = { vm.view = com.glass.lisn.ui.View.SETTINGS }) {
                Icon(Icons.Filled.Settings, "设置", tint = Text2)
            }
        }

        // 解析模式
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("解析模式", style = MaterialTheme.typography.bodyMedium)
                Text(
                    vm.settings.pinnedProviderId?.let { id -> "已锁定 " + (sources.providers.find { it.id == id }?.name ?: "不可用音源") }
                        ?: "自动选择 · 优先近期可播的音源",
                    style = MaterialTheme.typography.bodySmall, color = Text2
                )
            }
            Text(
                if (sources.mode == "auto") "自动" else "手动",
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.clickable { vm.setMode(if (sources.mode == "auto") "manual" else "auto") }
            )
        }

        LazyColumn(contentPadding = PaddingValues(bottom = 20.dp)) {
            item {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
                    .clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(14.dp)) {
                    Text("官方账号", style = MaterialTheme.typography.titleSmall)
                    Text("在浏览器或官方应用登录和播放，使用权限由官网决定。", style = MaterialTheme.typography.bodySmall, color = Text2)
                    Row {
                        androidx.compose.material3.TextButton(onClick = { official("https://music.163.com/#/login") }) { Text("网易云音乐 · 登录") }
                        androidx.compose.material3.TextButton(onClick = { official("https://y.qq.com/n/ryqq/") }) { Text("QQ 音乐 · 登录") }
                    }
                }
            }
            item {
                val loaded = sources.providers.count { it.id.startsWith("mf:sub-") }
                val total = sources.mfEntries.count { it.id.startsWith("sub-") }
                if (loaded < total) Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=6.dp)
                    .clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(14.dp)) {
                    Text("检索与歌词 · $loaded / $total",style=MaterialTheme.typography.titleSmall)
                    Text("网易云与 QQ 音乐。启用时校验社区插件。",style=MaterialTheme.typography.bodySmall,
                        color=Text2,modifier=Modifier.padding(vertical=6.dp))
                    androidx.compose.material3.FilledTonalButton(enabled = !loadingLx && !installing,
                        onClick = { installing = true; vm.enableSubscription { msg -> installing=false; vm.showToast(msg) } }) {
                        Text(if (installing) "正在校验…" else "启用检索插件")
                    }
                }
            }
            item {
                val entries = sources.lxEntries.filter { it.id.startsWith("pack-") }
                val count = sources.providers.count { it.id.startsWith("lx:pack-") }
                if (count < entries.size) Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=6.dp)
                    .clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(14.dp)) {
                    Text("在线播放 · 已加载 $count / ${entries.size}", style=MaterialTheme.typography.titleSmall)
                    Text(entries.joinToString("、") { it.name } + "。启用时校验并运行第三方脚本。",
                        style=MaterialTheme.typography.bodySmall,color=Text2,modifier=Modifier.padding(vertical=6.dp))
                    androidx.compose.material3.FilledTonalButton(enabled = !loadingLx && !installing && count < entries.size,
                        onClick = { loadingLx = true; vm.enableLxPack { msg -> loadingLx=false; vm.showToast(msg) } }) {
                        Text(if (loadingLx) "正在校验…" else if (count == entries.size) "已加载" else "启用星澜")
                    }
                }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal=20.dp,vertical=8.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    Text("第三方脚本仅供已获授权的内容使用", style=MaterialTheme.typography.bodySmall,
                        color=Text2,modifier=Modifier.weight(1f))
                    Text(if (manage) "只看已加载" else "插件管理",color=MaterialTheme.colorScheme.primary,
                        modifier=Modifier.clickable { manage = !manage }.padding(8.dp))
                }
            }
            // 聚合 Provider 概览
            item {
                Text("已加载音源", style = MaterialTheme.typography.titleMedium, color = Text2,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
            }
            items(sources.providers.size) { i ->
                val p = sources.providers[i]
                val state = when {
                    p.caps.metadataOnly -> "search"
                    p.health.lastPlaybackFailure > p.health.lastPlaybackOk -> "error"
                    p.health.lastPlaybackOk > 0 -> "ok"
                    else -> "unknown"
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable { vm.testSource(p.id) { ok, _ -> vm.showToast(if (ok) "接口检测通过，播放情况以实际播放为准" else "接口未通过检测或尚未验证") } }
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    HealthDot(state)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(p.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(when (state) {
                            "search" -> "仅检索和歌词"
                            "ok" -> "实际播放成功 ${p.health.playbackOk} 次"
                            "error" -> "最近一次播放失败"
                            else -> "尚未验证播放"
                        }, style = MaterialTheme.typography.bodySmall, color = if (state == "error") MaterialTheme.colorScheme.error else Text2)
                        Text(
                            "${p.kind} · ${p.caps.platforms.joinToString("/")} · ${p.caps.qualities.joinToString("/")}" +
                                (p.health.latencyMs?.let { " · ${it}ms" } ?: ""),
                            style = MaterialTheme.typography.bodySmall, color = Text2, maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        p.health.lastError?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (!p.caps.metadataOnly) Text(if (vm.settings.pinnedProviderId == p.id) "解锁" else "锁定",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable { vm.pinSource(if (vm.settings.pinnedProviderId == p.id) null else p.id) }
                            .padding(horizontal = 10.dp, vertical = 12.dp))
                    Text("检测", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
            }
            if (!manage) return@LazyColumn
            // lx 自定义源脚本
            item {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("插件管理 · LX", style = MaterialTheme.typography.titleMedium, color = Text2, modifier = Modifier.weight(1f))
                    Text(
                        "添加",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable { addLx = true }.padding(6.dp)
                    )
                }
            }
            items(sources.lxEntries.size) { i ->
                val e = sources.lxEntries[i]
                val retired = com.glass.lisn.engine.SourcePolicy.retired["lx:" + e.id]
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(e.name, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            listOfNotNull(
                                if (e.platforms.isNotEmpty()) e.platforms.joinToString("/").uppercase() else null,
                                if (e.qualities.isNotEmpty()) e.qualities.joinToString("/") else null,
                                retired,
                                e.localVersion?.let { "v$it" },
                                if (e.id == "qdy" && e.localVersion?.startsWith("9.3") == true) "旧版可能返回账号提示，建议升级" else null,
                                if (e.loadFailed) "加载失败" else e.remoteDate?.take(10)?.let { "更新 $it" }
                            ).joinToString(" · ").ifEmpty { " " },
                            style = MaterialTheme.typography.bodySmall, color = Text2
                        )
                    }
                    if (e.enabled) {
                        if (e.canRollback) Text(
                            "回退", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.clickable { vm.rollbackLx(e.id) }.padding(8.dp)
                        )
                        Text(
                            "升级",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clickable { vm.upgradeLx(e.id) { ok, detail -> vm.showToast(detail) } }
                                .padding(8.dp)
                        )
                    }
                    Switch(
                        checked = e.enabled,
                        enabled = retired == null,
                        onCheckedChange = { vm.setLxEnabled(e.id, it) },
                        colors = SwitchDefaults.colors(checkedTrackColor = MaterialTheme.colorScheme.primary)
                    )
                }
            }
            // MusicFree 插件管理
            items(sources.mfEntries.size) { i ->
                val e = sources.mfEntries[i]
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(e.name, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            listOfNotNull(
                                e.platform.uppercase(),
                                e.version?.let { "v$it" },
                                if (e.loadFailed) "加载失败" else null,
                                e.remoteDate?.take(10)?.let { "更新 $it" }
                            ).joinToString(" · ").ifEmpty { " " },
                            style = MaterialTheme.typography.bodySmall, color = Text2
                        )
                    }
                    if (e.enabled) {
                        if (e.canRollback) Text(
                            "回退", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.clickable { vm.rollbackMf(e.id) }.padding(8.dp)
                        )
                        Text(
                            "升级",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clickable { vm.upgradeMf(e.id) { ok, detail -> vm.showToast(detail) } }
                                .padding(8.dp)
                        )
                    }
                    Switch(
                        checked = e.enabled,
                        onCheckedChange = { vm.setMfEnabled(e.id, it) },
                        colors = SwitchDefaults.colors(checkedTrackColor = MaterialTheme.colorScheme.primary)
                    )
                }
            }
            // HTTP 模板
            item {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("HTTP 模板音源", style = MaterialTheme.typography.titleMedium, color = Text2, modifier = Modifier.weight(1f))
                    Text(
                        "添加",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable { addHttp = true }.padding(6.dp)
                    )
                }
            }
            items(sources.templates.size) { i ->
                val t = sources.templates[i]
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(t.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            t.urlTemplate.take(60),
                            style = MaterialTheme.typography.bodySmall, color = Text2, maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                    Switch(
                        checked = t.enabled ?: false,
                        onCheckedChange = { vm.setHttpEnabled(t.id, it) },
                        colors = SwitchDefaults.colors(checkedTrackColor = MaterialTheme.colorScheme.primary)
                    )
                }
            }
        }
    }

    if (addLx) {
        AddLxDialog(
            onDismiss = { addLx = false },
            onConfirm = { name, url ->
                vm.addLxScript(name, url) { msg -> vm.showToast(msg) }
                addLx = false
            }
        )
    }

    if (addHttp) {
        AddHttpDialog(
            onDismiss = { addHttp = false },
            onConfirm = { name, tpl ->
                vm.addHttpTemplate(name, tpl) { msg -> vm.showToast(msg) }
                addHttp = false
            }
        )
    }
}

@Composable
private fun AddHttpDialog(onDismiss: () -> Unit, onConfirm: (String, String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var tpl by remember { mutableStateOf("") }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = { Text("添加 HTTP 音源", style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "形如 https://host/url/{source}/{songId}/{quality}",
                    style = MaterialTheme.typography.bodySmall, color = Text3
                )
                androidx.compose.material3.OutlinedTextField(
                    value = name, onValueChange = { name = it },
                    placeholder = { Text("名称", color = Text2) },
                    singleLine = true, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()
                )
                androidx.compose.material3.OutlinedTextField(
                    value = tpl, onValueChange = { tpl = it },
                    placeholder = { Text("URL 模板", color = Text2) },
                    singleLine = true, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(
                onClick = { onConfirm(name, tpl) },
                enabled = name.isNotBlank() && tpl.isNotBlank()
            ) { Text("添加", color = MaterialTheme.colorScheme.primary) }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = onDismiss) { Text("取消", color = Text2) }
        }
    )
}

@Composable
private fun AddLxDialog(onDismiss: () -> Unit, onConfirm: (String, String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = { Text("添加 lx 自定义源", style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "兼容 lx-music 自定义源脚本(将自动下载并沙箱加载)",
                    style = MaterialTheme.typography.bodySmall, color = Text3
                )
                androidx.compose.material3.OutlinedTextField(
                    value = name, onValueChange = { name = it },
                    placeholder = { Text("名称(可留空,自动读 @name)", color = Text2) },
                    singleLine = true, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()
                )
                androidx.compose.material3.OutlinedTextField(
                    value = url, onValueChange = { url = it },
                    placeholder = { Text("脚本 URL(raw.githubusercontent/jsdelivr)", color = Text2) },
                    singleLine = true, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = { onConfirm(name, url) }, enabled = url.isNotBlank()) {
                Text("添加", color = MaterialTheme.colorScheme.primary)
            }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = onDismiss) { Text("取消", color = Text2) }
        }
    )
}
