package com.glass.lisn.ui.views

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glass.lisn.R
import com.glass.lisn.engine.dailyKeywords
import com.glass.lisn.ui.AppViewModel
import com.glass.lisn.ui.View
import com.glass.lisn.ui.components.CoverThumb
import com.glass.lisn.ui.theme.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val suggestions = listOf("晴天", "海阔天空", "突然好想你", "漠河舞厅", "孤勇者", "起风了")

@Composable
fun DiscoverView(vm: AppViewModel) {
    val state by vm.player.playback.collectAsState()
    val playing by vm.player.isPlaying.collectAsState()
    val recent by vm.history.collectAsState()
    val localTitle by vm.player.currentLocalTitle.collectAsState()
    val current = state.queue.getOrNull(state.queueIdx)
    val daily = remember { dailyKeywords() }
    val title = current?.name ?: localTitle
    val date = remember { LocalDate.now().format(DateTimeFormatter.ofPattern("M月d日 EEEE", Locale.SIMPLIFIED_CHINESE)) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 26.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("聆", fontSize = 26.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(8.dp))
                Text("LISN", fontSize = 14.sp, letterSpacing = 2.sp, color = Accent, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                Text(date, color = Text3, fontSize = 12.sp)
                IconButton(onClick = { vm.view = View.SEARCH }, modifier = Modifier.size(42.dp)) {
                    Icon(Icons.Outlined.Search, "搜索歌曲", tint = Text1)
                }
            }
        }
        item {
            Box(Modifier.fillMaxWidth().heightIn(min = 196.dp).clip(RoundedCornerShape(22.dp))
                .border(1.dp, Stroke, RoundedCornerShape(22.dp)).background(Color(0xFF123B40))) {
                Image(painterResource(R.drawable.miku_bg), null, contentScale = ContentScale.Crop,
                    alignment = Alignment.TopCenter, modifier = Modifier.matchParentSize())
                Box(Modifier.matchParentSize().background(
                    Brush.horizontalGradient(listOf(Color(0xFF103439), Color(0xDF103439), Color(0x2A103439), Color.Transparent))
                ))
                Column(Modifier.padding(20.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Filled.GraphicEq, null, tint = Accent, modifier = Modifier.size(17.dp))
                        Text(when { title == null -> "今日精选"; playing -> "正在播放"; else -> "上次听到" },
                            fontSize = 12.sp, color = Accent, fontWeight = FontWeight.Medium)
                    }
                    Spacer(Modifier.height(15.dp))
                    Text(title ?: "每日推荐", color = Text1, fontSize = 26.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.fillMaxWidth(.73f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(current?.artist ?: if (localTitle != null) "本地音乐" else daily.joinToString("  /  "),
                        fontSize = 13.sp, color = Color(0xffd1e6e4), modifier = Modifier.fillMaxWidth(.75f).padding(top = 5.dp),
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(17.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = {
                            if (title == null) { vm.doSearch(daily.first()); vm.view = View.SEARCH }
                            else if (playing || state.loading) vm.nowPlayingOpen = true
                            else vm.player.toggle()
                        }, contentPadding = PaddingValues(horizontal = 15.dp)) {
                            Icon(if (title == null) Icons.Outlined.CalendarMonth else Icons.Filled.PlayArrow, null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (title == null) "查看推荐" else if (playing || state.loading) "播放页" else "继续播放",
                                fontSize = 13.sp, color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.SemiBold)
                        }
                        FilledTonalIconButton(onClick = { vm.playKeyword(suggestions.random()) },
                            colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = Color(0x85365960))) {
                            Icon(Icons.Filled.Shuffle, "私人漫游", tint = Text1, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(vertical = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                QuickCard("最近播放", Icons.Outlined.History, Accent, Modifier.weight(1f)) { vm.view = View.RECENT }
                QuickCard("我的收藏", Icons.Outlined.FavoriteBorder, Color(0xffffa2bf), Modifier.weight(1f)) { vm.view = View.FAVORITES }
                QuickCard("本地音乐", Icons.Outlined.LibraryMusic, Color(0xffb6c3ff), Modifier.weight(1f)) { vm.view = View.LOCAL }
            }
        }
        item {
            ListHeading("我的歌单", "管理") { vm.view = View.PLAYLISTS }
        }
        val lists = vm.customPlaylists.take(4)
        if (lists.isEmpty()) {
            item {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp)).background(CardGlass)
                    .clickable { vm.view = View.PLAYLISTS }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Add, null, tint = Accent)
                    Spacer(Modifier.width(12.dp))
                    Text("新建或导入歌单", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.weight(1f))
                    Icon(Icons.Filled.ChevronRight, null, tint = Text3, modifier = Modifier.size(18.dp))
                }
            }
        } else items(lists.size) { i ->
            val p = lists[i]
            LibraryLine(p.name, "${p.songs.size} 首", Icons.AutoMirrored.Outlined.PlaylistPlay) { vm.openPlaylist(p.id) }
        }
        if (recent.isNotEmpty()) {
            item { Spacer(Modifier.height(16.dp)); ListHeading("最近播放", "全部") { vm.view = View.RECENT } }
            items(minOf(3, recent.size)) { i ->
                val song = recent[i]
                Row(Modifier.fillMaxWidth().clickable { vm.play(song, recent) }.padding(vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    CoverThumb(song.picUrl, 44)
                    Column(Modifier.weight(1f)) {
                        Text(song.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(song.artist, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Icon(Icons.Filled.PlayArrow, null, tint = Text2)
                }
            }
        }
        item {
            Spacer(Modifier.height(18.dp))
            val history = vm.searchHistory
            ListHeading(if (history.isNotEmpty()) "最近搜索" else "试试这些歌", if (history.isEmpty()) "" else "清空") { vm.clearSearchHistory() }
            val words = history.ifEmpty { suggestions }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                items(words.size) { i ->
                    Text(words[i], color = Text2, fontSize = 13.sp, modifier = Modifier.clip(RoundedCornerShape(20.dp))
                        .background(CardGlass).clickable { vm.doSearch(words[i]); vm.view = View.SEARCH }
                        .padding(horizontal = 15.dp, vertical = 9.dp))
                }
            }
        }
        item { Spacer(Modifier.height(18.dp)); ListHeading("今日歌手") {} }
        items(daily.size) { i ->
            LibraryLine(daily[i], "查看相关歌曲", Icons.Outlined.Headphones) {
                vm.doSearch(daily[i]); vm.view = View.SEARCH
            }
        }
    }
}

@Composable
private fun QuickCard(label: String, icon: ImageVector, color: Color, modifier: Modifier, click: () -> Unit) {
    Column(modifier.clip(RoundedCornerShape(16.dp)).background(CardGlass).clickable(onClick = click)
        .padding(vertical = 15.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(icon, null, tint = color, modifier = Modifier.size(23.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium, fontSize = 13.sp, maxLines = 1)
    }
}

@Composable
internal fun ListHeading(title: String, action: String = "", onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        if (action.isNotEmpty()) Text(action, fontSize = 13.sp, color = Accent,
            modifier = Modifier.clickable(onClick = onClick).padding(horizontal = 6.dp, vertical = 8.dp))
    }
}
