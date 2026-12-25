package com.webtv.app.ui

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.ui.compose.PlayerSurface
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.webtv.core.Video
import com.webtv.core.WebTvApi
import kotlinx.coroutines.delay

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun PlaybackScreen(video: Video, api: WebTvApi, onProgress: (Video, Double, Boolean) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latestProgress by rememberUpdatedState(onProgress)
    val focus = remember { FocusRequester() }
    val player = remember(video.id, api.server) {
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(OkHttpDataSource.Factory(WebTvApi.http)))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true).build()
    }
    var controls by remember { mutableStateOf(true) }
    var interaction by remember { mutableLongStateOf(0L) }
    var isPlaying by remember { mutableStateOf(false) }
    var buffering by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var aspect by remember { mutableFloatStateOf(16f / 9f) }
    var hasPlayed by remember { mutableStateOf(false) }
    var lastSaved by remember { mutableStateOf<Pair<Long, Boolean>?>(null) }

    fun save() {
        if (!hasPlayed) return
        val completed = player.playbackState == Player.STATE_ENDED
        val snapshot = player.currentPosition.coerceAtLeast(0) to completed
        if (snapshot != lastSaved) {
            lastSaved = snapshot
            latestProgress(video, snapshot.first / 1000.0, completed)
        }
    }

    fun toggle() {
        if (error != null) { error = null; player.prepare(); player.play() }
        else if (player.playbackState == Player.STATE_ENDED) { player.seekTo(0); player.play() }
        else if (player.isPlaying) player.pause() else player.play()
    }

    BackHandler { onClose() }
    DisposableEffect(player) {
        val session = MediaSession.Builder(context, player).build()
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                if (playing) hasPlayed = true else save()
            }
            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_ENDED) { controls = true; save() }
            }
            override fun onPlayerError(exception: PlaybackException) {
                error = "Playback failed (${exception.errorCodeName}). Check the server or try another file. Press OK to retry."
                controls = true
            }
            override fun onVideoSizeChanged(size: VideoSize) {
                if (size.height > 0 && size.width > 0) aspect = size.width * size.pixelWidthHeightRatio / size.height
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) { save(); player.pause() }
        }
        player.addListener(listener)
        lifecycle.addObserver(observer)
        val oldKeepScreenOn = view.keepScreenOn
        view.keepScreenOn = true
        player.setMediaItem(MediaItem.Builder().setUri(api.stream(video))
            .setMediaMetadata(MediaMetadata.Builder().setTitle(video.name).build()).build())
        if (!video.completed && video.position > 0) player.seekTo((video.position * 1000).toLong())
        player.prepare()
        player.playWhenReady = true
        onDispose {
            save()
            lifecycle.removeObserver(observer)
            player.removeListener(listener)
            session.release()
            player.release()
            view.keepScreenOn = oldKeepScreenOn
        }
    }
    LaunchedEffect(player) {
        focus.requestFocus()
        var ticks = 0
        while (true) {
            position = player.currentPosition.coerceAtLeast(0)
            duration = player.duration.coerceAtLeast(0)
            if (++ticks % 10 == 0 && player.isPlaying) save()
            delay(1000)
        }
    }
    LaunchedEffect(interaction, isPlaying, controls) {
        if (controls && isPlaying) { delay(5000); controls = false }
    }
    Box(Modifier.fillMaxSize().background(Color.Black).focusRequester(focus)
        .onPreviewKeyEvent { event ->
            val native = event.nativeKeyEvent
            val handled = native.keyCode in setOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY,
                KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN)
            if (handled && native.action == KeyEvent.ACTION_DOWN) {
                when (native.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> player.seekTo((player.currentPosition - 10000).coerceAtLeast(0))
                    KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                        val target = player.currentPosition + 10000
                        player.seekTo(if (player.duration > 0) target.coerceAtMost(player.duration) else target)
                    }
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> Unit
                    KeyEvent.KEYCODE_MEDIA_PLAY -> player.play()
                    KeyEvent.KEYCODE_MEDIA_PAUSE -> player.pause()
                    else -> if (native.repeatCount == 0) toggle()
                }
                controls = true
                interaction++
            }
            handled
        }.focusable(), contentAlignment = Alignment.Center) {
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val videoWidth = if (maxWidth / maxHeight > aspect) maxHeight * aspect else maxWidth
            PlayerSurface(player = player, modifier = Modifier.width(videoWidth).aspectRatio(aspect))
        }
        if (buffering) Text("Loading video…", color = Color.White, modifier = Modifier.background(Color(0xCC101311)).padding(20.dp))
        if (controls || error != null || !isPlaying) Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0xDD101311)).padding(horizontal = 48.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(video.name, style = MaterialTheme.typography.titleLarge, color = Color.White)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("${if (isPlaying) "Playing" else "Paused"} · ${formatTime(position)} / ${formatTime(duration)}", color = MaterialTheme.colorScheme.primary)
                Text("← / → Seek 10s     OK Play / Pause     Back Library", color = Color.White)
            }
            if (error != null) Text(error!!, color = Color(0xFFFFB4A4))
        }
    }
}
