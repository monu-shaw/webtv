package com.webtv.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil.ImageLoader
import coil.compose.AsyncImage
import com.webtv.app.LibraryState
import com.webtv.core.Video
import com.webtv.core.WebTvApi

@Composable
fun BrowseScreen(state: LibraryState, onPlay: (Video) -> Unit, onRefresh: () -> Unit, onServer: () -> Unit) {
    var folder by rememberSaveable { mutableStateOf("") }
    var continuing by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val loader = remember { ImageLoader.Builder(context).okHttpClient(WebTvApi.http).build() }
    val api = remember(state.server) { WebTvApi(state.server) }
    val videos = state.library.videos.filter { (!continuing || it.position > 0 && !it.completed) && (folder.isEmpty() || folder == it.folderId) }
        .let { if (continuing) it.sortedByDescending { video -> video.watchedAt ?: 0 } else it }
    val initialIndex = videos.indexOfFirst { it.id == state.lastVideoId }.coerceAtLeast(0)
    val gridState = rememberLazyGridState(initialFirstVisibleItemIndex = initialIndex)
    val primaryFocus = remember { FocusRequester() }
    val refreshFocus = remember { FocusRequester() }
    LaunchedEffect(folder, continuing, videos.isNotEmpty()) {
        if (videos.isNotEmpty()) {
            gridState.scrollToItem(initialIndex)
            // Wait until the target lazy item has been laid out before requesting focus.
            androidx.compose.runtime.withFrameNanos { }
            primaryFocus.requestFocus()
        } else refreshFocus.requestFocus()
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 24.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column {
                Text("webtv.", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.headlineMedium)
                Text("Your home cinema · ${state.library.videos.size} videos", style = MaterialTheme.typography.bodyLarge)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Button(onClick = onRefresh, enabled = !state.busy, modifier = Modifier.focusRequester(refreshFocus)) { Text(if (state.busy) "Loading…" else "Refresh") }
                Button(onClick = onServer) { Text("Server") }
            }
        }
        Spacer(Modifier.height(22.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp), contentPadding = PaddingValues(8.dp)) {
            item { Button(onClick = { folder = ""; continuing = false }) { Text(if (!continuing && folder.isEmpty()) "● All videos" else "All videos") } }
            item { Button(onClick = { folder = ""; continuing = true }) { Text(if (continuing) "● Continue watching" else "Continue watching") } }
            item { Button(onClick = { folder = "phone-shares"; continuing = false }) { Text(if (folder == "phone-shares") "● Shared from phone" else "Shared from phone") } }
            items(state.library.folders, key = { it.id }) { root ->
                Button(onClick = { folder = root.id; continuing = false }) { Text(if (folder == root.id) "● ${root.name}" else root.name) }
            }
        }
        if (state.error != null) Text(state.error, color = Color(0xFFFFB4A4), modifier = Modifier.padding(vertical = 8.dp))
        if (videos.isEmpty()) {
            Column(Modifier.padding(top = 56.dp)) {
                Text(if (continuing) "Ready for something new?" else "Your library is waiting.", style = MaterialTheme.typography.headlineMedium)
                Spacer(Modifier.height(12.dp))
                Text(if (folder == "phone-shares") "Open WebTV Share on your phone and choose a video. Keep sharing active."
                    else if (continuing) "Videos you start watching appear here." else "Add a video folder in the web dashboard, then select Refresh.", style = MaterialTheme.typography.bodyLarge)
                Text(state.server, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 12.dp))
            }
        } else LazyVerticalGrid(
            columns = GridCells.Adaptive(210.dp), state = gridState,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(24.dp), verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            itemsIndexed(videos, key = { _, video -> video.id }) { index, video ->
                Card(onClick = { onPlay(video) },
                    modifier = if (index == initialIndex) Modifier.focusRequester(primaryFocus) else Modifier,
                    scale = CardDefaults.scale(focusedScale = 1.07f)) {
                    Column {
                        Box(Modifier.fillMaxWidth().height(120.dp).background(Brush.linearGradient(listOf(Color(0xFF334A35), Color(0xFF1A251D))))) {
                            Text("▶", modifier = Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.headlineLarge)
                            AsyncImage(model = api.thumbnail(video), imageLoader = loader, contentDescription = null,
                                contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                            Text(video.duration?.let { formatTime((it * 1000).toLong()) } ?: video.name.substringAfterLast('.').uppercase(),
                                modifier = Modifier.align(Alignment.BottomEnd).background(Color(0xCC101311)).padding(6.dp), style = MaterialTheme.typography.labelMedium)
                            if (video.position > 0 && (video.duration ?: 0.0) > 0) Box(
                                Modifier.align(Alignment.BottomStart).fillMaxWidth((video.position / video.duration!!).coerceIn(0.0, 1.0).toFloat())
                                    .height(3.dp).background(MaterialTheme.colorScheme.primary))
                        }
                        Column(Modifier.padding(12.dp)) {
                            Text(video.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                            Text(if (video.completed) "Watched" else if (video.position > 0) "Resume at ${formatTime((video.position * 1000).toLong())}" else if (video.source == "phone") "${video.sharedBy ?: "Phone"} · Sharing live" else video.height?.let { "${it}p · Original quality" } ?: "Original quality",
                                maxLines = 1, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
    }
}

fun formatTime(milliseconds: Long): String {
    val seconds = milliseconds.coerceAtLeast(0) / 1000
    return if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
    else "%d:%02d".format(seconds / 60, seconds % 60)
}
