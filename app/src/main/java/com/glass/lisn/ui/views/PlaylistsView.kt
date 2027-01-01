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
import androidx.compose.foundation.layout.fillMaxSize
import coil.compose.AsyncImage
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.glass.lisn.ui.AppViewModel
import com.glass.lisn.ui.components.SongRow
import com.glass.lisn.ui.theme.Text2
import com.glass.lisn.ui.views.dialogs.TextInputDialog

@Composable
fun PlaylistsView(vm: AppViewModel) {
    val items = vm.customPlaylists
    var showImport by remember { mutableStateOf(false) }
    var createDialog by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<String?>(null) }
    var deleteTarget by remember { mutableStateOf<com.glass.lisn.model.UserPlaylist?>(null) }

    val open = vm.activePlaylist?.let { id -> items.find { it.id == id } }
    if (showImport) ImportPlaylistDialog(vm, onDismiss = { showImport = false }) {
        showImport = false
        vm.activePlaylist = null
    }
    if (open != null) {
        PlaylistDetailView(vm, playlist = open, onBack = { vm.activePlaylist = null }, onImport = { showImport = true })
        return
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", tint = Text2) }
            Text("我的歌单", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            IconButton(onClick = { showImport = true }) { Icon(Icons.Filled.FileDownload, "导入歌单", tint = Text2) }
            IconButton(onClick = { createDialog = true }) {
                Icon(Icons.Filled.Add, "新建歌单", tint = MaterialTheme.colorScheme.primary)
            }
        }
        if (items.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.AutoMirrored.Filled.QueueMusic, null, tint = Text2, modifier = Modifier.size(48.dp))
                    Text("还没有歌单", style = MaterialTheme.typography.bodyMedium, color = Text2, modifier = Modifier.padding(top = 8.dp))
                    Text("搜索页可一键保存结果,或手动添加", style = MaterialTheme.typography.bodySmall, color = Text2)
                    androidx.compose.material3.Button(
                        onClick = { vm.view = com.glass.lisn.ui.View.SEARCH },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.padding(top = 12.dp)
                    ) { Text("去搜索音乐") }
                }
            }
        } else {
            LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
                items(items.size) { i ->
                    val pl = items[i]
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable { vm.activePlaylist = pl.id }
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val covers = pl.songs.filter { !it.picUrl.isNullOrBlank() }
                        if (covers.size >= 4) {
                            // 2x2 封面拼图
                            Column(
                                Modifier
                                    .size(46.dp)
                                    .clip(RoundedCornerShape(10.dp))
                            ) {
                                Row(Modifier.weight(1f)) {
                                    AsyncImage(covers[0].picUrl, null, Modifier.weight(1f).fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                                    AsyncImage(covers[1].picUrl, null, Modifier.weight(1f).fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                                }
                                Row(Modifier.weight(1f)) {
                                    AsyncImage(covers[2].picUrl, null, Modifier.weight(1f).fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                                    AsyncImage(covers[3].picUrl, null, Modifier.weight(1f).fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                                }
                            }
                        } else if (covers.isNotEmpty()) {
                            AsyncImage(covers[0].picUrl, null, Modifier.size(46.dp).clip(RoundedCornerShape(10.dp)), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                        } else {
                            Icon(Icons.AutoMirrored.Filled.QueueMusic, null, tint = MaterialTheme.colorScheme.primary)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(pl.name, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                listOfNotNull("${pl.songs.size} 首", pl.keyword?.let { "来自「$it」" }).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall, color = Text2
                            )
                        }
                        IconButton(onClick = { renameTarget = pl.id }) {
                            Icon(Icons.Filled.DriveFileRenameOutline, "重命名", tint = Text2)
                        }
                        IconButton(onClick = { deleteTarget = pl }) {
                            Icon(Icons.Filled.Delete, "删除", tint = Text2)
                        }
                    }
                }
            }
        }
    }

    deleteTarget?.let { pl ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除歌单") },
            text = { Text("删除「${pl.name}」？本地音乐文件会保留。") },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { vm.deletePlaylist(pl.id); deleteTarget = null }) {
                    Text("删除歌单", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { deleteTarget = null }) { Text("取消") }
            }
        )
    }

    renameTarget?.let { rid ->
        val pl = vm.playlists.find { it.id == rid }
        TextInputDialog(
            title = "重命名歌单",
            hint = "新名称",
            initial = pl?.name ?: "",
            onDismiss = { renameTarget = null },
            onConfirm = { name -> vm.renamePlaylist(rid, name); renameTarget = null }
        )
    }

    if (createDialog) {
        TextInputDialog(
            title = "新建歌单",
            hint = "歌单名称",
            onDismiss = { createDialog = false },
            onConfirm = { name -> vm.createPlaylist(name) {}; createDialog = false }
        )
    }
}

@Composable
private fun PlaylistDetailView(
    vm: AppViewModel, playlist: com.glass.lisn.model.UserPlaylist, onBack: () -> Unit, onImport: () -> Unit
) {
    val playback by vm.player.playback.collectAsState()
    val playingKey = playback.queue.getOrNull(playback.queueIdx)?.key

    val context = androidx.compose.ui.platform.LocalContext.current
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", tint = Text2) }
            Column(Modifier.weight(1f)) {
                Text(playlist.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${playlist.songs.size} 首", style = MaterialTheme.typography.bodySmall, color = Text2)
            }
            Row {
                IconButton(
                    onClick = {
                        vm.exportPlaylistJson(playlist.id) { jsonText ->
                            val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("LISN 歌单", jsonText))
                            vm.showToast("歌单 JSON 已复制到剪贴板(${playlist.songs.size} 首)")
                        }
                    },
                    enabled = playlist.songs.isNotEmpty()
                ) {
                    Icon(Icons.Filled.FileUpload, "导出歌单 JSON", tint = Text2)
                }
                IconButton(onClick = onImport) {
                    Icon(Icons.Filled.FileDownload, "导入歌单 JSON", tint = Text2)
                }
                IconButton(
                    onClick = {
                        // 对齐桌面端:节流保护,批量下载前 5 首
                        playlist.songs.take(5).forEach { vm.enqueueDownload(it) }
                        vm.showToast("已把前 ${minOf(5, playlist.songs.size)} 首加入下载队列")
                    },
                    enabled = playlist.songs.isNotEmpty()
                ) {
                    Icon(Icons.Filled.Download, "下载前 5 首", tint = Text2)
                }
                IconButton(
                    onClick = {
                        if (playlist.songs.isNotEmpty()) vm.play(playlist.songs.first(), playlist.songs)
                    },
                    enabled = playlist.songs.isNotEmpty()
                ) {
                    Icon(Icons.Filled.PlayArrow, "播放全部", tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
        LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
            if (playlist.songs.isEmpty()) {
                item {
                    Text("歌单为空", style = MaterialTheme.typography.bodySmall, color = Text2, modifier = Modifier.padding(20.dp))
                }
            }
            items(playlist.songs.size) { i ->
                val song = playlist.songs[i]
                SongRow(
                    song = song,
                    playing = song.key == playingKey,
                    onPlay = { vm.play(song, playlist.songs) },
                    onAddToPlaylist = { vm.addSongToPlaylist(playlist.id, it) },
                    onDownload = { vm.enqueueDownload(it) },
                    onRemoveFromPlaylist = { vm.removeSongFromPlaylist(playlist.id, it.key) },
                    favorite = vm.favorites.any { it.key == song.key },
                    onLike = vm::toggleLike
                )
            }
        }
    }
}

@Composable
private fun ImportPlaylistDialog(vm: AppViewModel, onDismiss: () -> Unit, onImported: () -> Unit) {
    var text by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = MaterialTheme.colorScheme.surface,
        title = { Text("导入歌单 JSON", style = MaterialTheme.typography.titleMedium) },
        text = {
            androidx.compose.material3.OutlinedTextField(
                value = text, onValueChange = { text = it; problem = null },
                enabled = !busy, isError = problem != null,
                supportingText = { Text(problem ?: "导入会新建歌单，已有歌单保持不变。") },
                placeholder = { Text("粘贴歌单 JSON 文本…", color = Text2) },
                minLines = 4, maxLines = 8,
                shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            androidx.compose.material3.TextButton(
                onClick = {
                    busy = true
                    vm.importPlaylistJson(text) { message ->
                        busy = false
                        if (message == null) onImported() else problem = message
                    }
                },
                enabled = !busy && text.isNotBlank()
            ) { Text(if (busy) "导入中…" else "导入") }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = onDismiss, enabled = !busy) { Text("取消", color = Text2) }
        }
    )
}
