package com.webtv.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.darkColorScheme
import com.webtv.app.ui.BrowseScreen
import com.webtv.app.ui.PlaybackScreen
import com.webtv.app.ui.ServerScreen
import com.webtv.core.WebTvApi

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFFB6E885), onPrimary = Color(0xFF172115),
                background = Color(0xFF101311), surface = Color(0xFF202920),
            )) {
                val model: LibraryViewModel = viewModel()
                val state by model.state.collectAsStateWithLifecycle()
                val screens = rememberSaveableStateHolder()
                val lifecycle = LocalLifecycleOwner.current.lifecycle
                DisposableEffect(lifecycle, model) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_START) model.onAppOpened()
                    }
                    lifecycle.addObserver(observer)
                    onDispose { lifecycle.removeObserver(observer) }
                }
                LaunchedEffect(state.server, state.editingServer, state.playing?.id) {
                    if (state.server.isNotEmpty() && !state.editingServer && state.playing == null) {
                        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                            while (true) { delay(5000); model.refresh(silent = true) }
                        }
                    }
                }
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    val video = state.playing
                    when {
                        video != null -> PlaybackScreen(video, WebTvApi(state.server), model::progress, model::closePlayer)
                        state.editingServer -> {
                            BackHandler(enabled = state.server.isNotEmpty() && !state.busy) { model.cancelEdit() }
                            ServerScreen(state.server, state.busy, state.error, model::connect,
                                if (state.server.isNotEmpty()) model::cancelEdit else null)
                        }
                        else -> screens.SaveableStateProvider(state.server) {
                            BrowseScreen(state, model::play, { model.refresh() }, model::editServer)
                        }
                    }
                }
                }
            }
        }
    }
}
