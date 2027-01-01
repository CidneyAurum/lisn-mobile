package com.glass.lisn.ui.views

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glass.lisn.BuildConfig
import com.glass.lisn.model.Song
import com.glass.lisn.ui.AppViewModel
import com.glass.lisn.ui.View
import com.glass.lisn.ui.components.SongRow
import com.glass.lisn.ui.theme.*
import com.glass.lisn.ui.views.dialogs.AddToPlaylistDialog

@Composable
internal fun LibraryLine(title: String, subtitle: String, icon: ImageVector, color: Color = Accent, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(13.dp)).background(color.copy(alpha = .12f)),
            contentAlignment = Alignment.Center) { Icon(icon, null, tint = color, modifier = Modifier.size(22.dp)) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, fontSize = 15.sp, color = Text1, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, fontSize = 12.sp, color = Text3, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Filled.ChevronRight, null, tint = Text3, modifier = Modifier.size(18.dp))
    }
}

@Composable
fun MusicLibrary(vm: AppViewModel) {
    val recent by vm.history.collectAsState()
    val lists = vm.customPlaylists
    val downloads by vm.downloads.collectAsState()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp)) {
        item {
            Text("音乐库", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 15.dp))
            LibraryLine("我的收藏", "${vm.favorites.size} 首", Icons.Outlined.FavoriteBorder, Color(0xffffa2bf)) { vm.view = View.FAVORITES }
            LibraryLine("最近播放", "${recent.size} 首", Icons.Outlined.History) { vm.view = View.RECENT }
            LibraryLine("本地音乐", "${vm.library.size} 首", Icons.Outlined.LibraryMusic, Color(0xffb6c3ff)) { vm.view = View.LOCAL }
            LibraryLine("下载管理", "${downloads.size} 个任务", Icons.Outlined.Download) { vm.view = View.DOWNLOADS }
            HorizontalDivider(Modifier.padding(vertical = 16.dp), color = Stroke)
            ListHeading("我的歌单", "新建与管理") { vm.view = View.PLAYLISTS }
        }
        if (lists.isEmpty()) item {
            LibraryLine("创建第一张歌单", "也可以导入桌面端的歌单", Icons.Filled.Add) { vm.view = View.PLAYLISTS }
        }
        items(lists.size, key = { lists[it].id }) { i ->
            val p = lists[i]
            LibraryLine(p.name, "${p.songs.size} 首", Icons.AutoMirrored.Outlined.PlaylistPlay) { vm.openPlaylist(p.id) }
        }
    }
}

@Composable
fun MyPage(vm: AppViewModel) {
    val providers = vm.sources?.providers.orEmpty()
    val confirmed = providers.count { it.health.lastPlaybackOk > it.health.lastPlaybackFailure }
    val recent by vm.history.collectAsState()
    val level = vm.settings.quality.uppercase()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp)) {
        item {
            Text("我的", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 18.dp))
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(CardGlass).padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.GraphicEq, null, tint = Accent)
                    Spacer(Modifier.width(10.dp))
                    Text("聆  LISN", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.weight(1f))
                    Text("v${BuildConfig.VERSION_NAME}", color = Text3, fontSize = 12.sp)
                }
                Spacer(Modifier.height(14.dp))
                Text("已收藏 ${vm.favorites.size} 首  ·  ${vm.customPlaylists.size} 张歌单  ·  本地 ${vm.library.size} 首",
                    style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(22.dp))
            ListHeading("播放与管理") {}
            LibraryLine("设置", "首选音质 $level  ·  播放模式与歌词", Icons.Outlined.Settings) { vm.view = View.SETTINGS }
            LibraryLine("音源中心", "已加载 ${providers.size} 个  ·  已验证播放 $confirmed 个", Icons.Outlined.GraphicEq) { vm.view = View.SOURCES }
            LibraryLine("下载管理", "管理下载任务和本地文件", Icons.Outlined.Download) { vm.view = View.DOWNLOADS }
            HorizontalDivider(Modifier.padding(vertical = 18.dp), color = Stroke)
            ListHeading("本机记录") {}
            LibraryLine("最近播放", "${recent.size} 首  ·  最多保留 30 首", Icons.Outlined.History) { vm.view = View.RECENT }
            if (vm.searchHistory.isNotEmpty()) LibraryLine("清空搜索历史", "${vm.searchHistory.size} 条记录", Icons.Outlined.DeleteOutline, Text2) {
                vm.clearSearchHistory(); vm.showToast("已清空搜索历史")
            }
        }
    }
}

@Composable
fun ListeningCollection(vm: AppViewModel) {
    val history = vm.view == View.RECENT
    val recent by vm.history.collectAsState()
    val songs = if (history) recent else vm.favorites
    val current by vm.player.currentMediaId.collectAsState()
    var adding by remember { mutableStateOf<Song?>(null) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 14.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = vm::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", tint = Text2) }
            Text(vm.view.label, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            if (history && songs.isNotEmpty()) TextButton(onClick = vm::clearRecent) { Text("清空", color = Text2) }
        }
        if (songs.isEmpty()) {
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Icon(if (history) Icons.Outlined.History else Icons.Outlined.FavoriteBorder, null, tint = Accent, modifier = Modifier.size(42.dp))
                Spacer(Modifier.height(15.dp))
                Text(if (history) "还没有播放记录" else "还没有收藏的歌曲", color = Text2)
                TextButton(onClick = { vm.view = View.SEARCH }) { Text("去搜索", color = Accent) }
            }
        } else {
            TextButton(onClick = { vm.play(songs.first(), songs) }, modifier = Modifier.padding(horizontal = 12.dp)) {
                Icon(Icons.Filled.PlayCircle, null, tint = Accent)
                Spacer(Modifier.width(6.dp))
                Text("播放全部（${songs.size}）", color = Accent)
            }
            LazyColumn(Modifier.fillMaxSize()) {
                items(songs.size, key = { songs[it].key }) { i ->
                    val song = songs[i]
                    SongRow(song, current == song.key, onPlay = { vm.play(song, songs) }, onAddToPlaylist = { adding = it },
                        onDownload = vm::enqueueDownload, favorite = vm.favorites.any { it.key == song.key }, onLike = vm::toggleLike)
                }
            }
        }
    }
    adding?.let { target ->
        AddToPlaylistDialog(playlists = vm.customPlaylists, songName = target.name, onDismiss = { adding = null },
            onCreateNew = { vm.createPlaylistWithSong(it, target); adding = null },
            onPick = { vm.addSongToPlaylist(it.id, target); adding = null })
    }
}
