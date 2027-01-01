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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.glass.lisn.model.DownloadStatus
import com.glass.lisn.ui.AppViewModel
import com.glass.lisn.ui.theme.Ok
import com.glass.lisn.ui.theme.Text2
import com.glass.lisn.ui.theme.Text3

/** 下载页:分段切换 下载队列 / 本地音乐 */
@Composable
fun DownloadsView(vm: AppViewModel) {
    var tab by remember(vm.view) { mutableIntStateOf(if (vm.view == com.glass.lisn.ui.View.LOCAL) 1 else 0) }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = vm::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", tint = Text2) }
            SingleChoiceSegmentedButtonRow(Modifier.weight(1f)) {
                SegmentedButton(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                    label = { Text("下载队列") }
                )
                SegmentedButton(
                    selected = tab == 1,
                    onClick = { tab = 1; vm.refreshLibrary() },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                    label = { Text("本地音乐") }
                )
            }
        }
        if (tab == 0) DownloadQueue(vm) else LocalLibrary(vm)
    }
}

@Composable
private fun DownloadQueue(vm: AppViewModel) {
    val downloads by vm.downloads.collectAsState()
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("共 ${downloads.size} 项", style = MaterialTheme.typography.bodySmall, color = Text2, modifier = Modifier.weight(1f))
            Text(
                "清空已完成",
                style = MaterialTheme.typography.bodySmall,
                color = if (downloads.isEmpty()) Text3 else MaterialTheme.colorScheme.primary,
                modifier = Modifier.clickable(enabled = downloads.isNotEmpty()) { vm.clearFinishedDownloads() }.padding(6.dp)
            )
        }
        if (downloads.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Outlined.MusicNote, null, tint = Text2, modifier = Modifier.size(48.dp))
                    Text("队列为空", style = MaterialTheme.typography.bodyMedium, color = Text2, modifier = Modifier.padding(top = 8.dp))
                    Text("在歌曲的「更多」菜单里选择下载", style = MaterialTheme.typography.bodySmall, color = Text3)
                }
            }
        } else {
            LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
                items(downloads.size) { i ->
                    val d = downloads[i]
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("${d.artist} - ${d.name}", style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                listOfNotNull(
                                    d.quality,
                                    when (d.status) {
                                        DownloadStatus.WAITING -> "等待中"
                                        DownloadStatus.RESOLVING -> "解析中…"
                                        DownloadStatus.DOWNLOADING -> if (d.total > 0) "下载中 ${(d.progress * 100).toInt()}%" else "下载中 ${d.received / 1024}KB"
                                        DownloadStatus.COMPLETED -> "已完成"
                                        DownloadStatus.FAILED -> "失败:${d.error?.take(40)}"
                                        DownloadStatus.CANCELLED -> "已取消"
                                    }
                                ).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (d.status == DownloadStatus.FAILED) MaterialTheme.colorScheme.error else Text2,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                            if (d.status == DownloadStatus.DOWNLOADING && d.total > 0) {
                                LinearProgressIndicator(
                                    progress = { d.progress },
                                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                                    trackColor = MaterialTheme.colorScheme.surface
                                )
                            }
                        }
                        when (d.status) {
                            DownloadStatus.DOWNLOADING, DownloadStatus.RESOLVING, DownloadStatus.WAITING ->
                                IconButton(onClick = { vm.cancelDownload(d.id) }) {
                                    Icon(Icons.Filled.Cancel, "取消", tint = Text2)
                                }
                            DownloadStatus.FAILED, DownloadStatus.CANCELLED ->
                                IconButton(onClick = { vm.retryDownload(d.id) }) {
                                    Icon(Icons.Filled.Refresh, "重试", tint = MaterialTheme.colorScheme.primary)
                                }
                            DownloadStatus.COMPLETED ->
                                Icon(Icons.Filled.CheckCircle, null, tint = Ok, modifier = Modifier.padding(12.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalLibrary(vm: AppViewModel) {
    val context = LocalContext.current
    val permission = if (android.os.Build.VERSION.SDK_INT >= 33) android.Manifest.permission.READ_MEDIA_AUDIO
        else android.Manifest.permission.READ_EXTERNAL_STORAGE
    fun canRead() = android.os.Build.VERSION.SDK_INT < 29 ||
        androidx.core.content.ContextCompat.checkSelfPermission(context, permission) == android.content.pm.PackageManager.PERMISSION_GRANTED
    var granted by remember { mutableStateOf(canRead()) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok
        if (ok) vm.refreshLibrary() else vm.showToast("可在系统应用设置中开启音乐和音频权限")
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("已收录 ${vm.library.size} 首", style = MaterialTheme.typography.bodySmall, color = Text2, modifier = Modifier.weight(1f))
        if (!granted) androidx.compose.material3.TextButton(onClick = { request.launch(permission) }) {
            Text("允许读取", color = MaterialTheme.colorScheme.primary)
        }
        IconButton(onClick = { granted = canRead(); vm.refreshLibrary() }) {
            Icon(Icons.Filled.Refresh, "刷新本地音乐", tint = Text2)
        }
    }
    if (vm.library.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Outlined.MusicNote, null, tint = Text2, modifier = Modifier.size(48.dp))
                Text(if (granted) "暂未找到本地音乐" else "尚未授权读取其他应用保存的音乐",
                    style = MaterialTheme.typography.bodyMedium, color = Text2, modifier = Modifier.padding(top = 8.dp))
                Text(if (android.os.Build.VERSION.SDK_INT < 29) "已保存的歌曲将自动显示在这里" else "支持 Music/LISN 中的 MP3 和 FLAC 文件",
                    style = MaterialTheme.typography.bodySmall, color = Text3, modifier = Modifier.padding(top = 5.dp))
            }
        }
        return
    }
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        items(vm.library.size) { i ->
            val f = vm.library[i]
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { vm.playLocal(f) }
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Outlined.MusicNote, null, tint = if (f.isFlac) MaterialTheme.colorScheme.primary else Text2)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(f.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${f.artist} · ${"%.1f".format(f.size / 1048576.0)} MB", style = MaterialTheme.typography.bodySmall, color = Text2)
                }
                Text(if (f.isFlac) "FLAC" else "MP3", style = MaterialTheme.typography.labelSmall, color = Text3)
            }
        }
    }
}
