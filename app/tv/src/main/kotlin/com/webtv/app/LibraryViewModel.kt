package com.webtv.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.webtv.core.Library
import com.webtv.core.ServerAddress
import com.webtv.core.Video
import com.webtv.core.WebTvApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

data class LibraryState(
    val server: String = "", val editingServer: Boolean = true, val busy: Boolean = false,
    val library: Library = Library(emptyList(), emptyList()), val error: String? = null,
    val playing: Video? = null, val lastVideoId: String? = null,
)

/** Ordered saves survive Activity teardown and cannot race an earlier position over completion. */
object ProgressQueue {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tasks = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val pending = AtomicInteger()
    val idle: Boolean get() = pending.get() == 0
    init { scope.launch { for (task in tasks) { try { task() } catch (_: Exception) { /* Tasks report their own errors. */ } finally { pending.decrementAndGet() } } } }
    fun enqueue(task: suspend () -> Unit) { pending.incrementAndGet(); tasks.trySend(task) }
}

class LibraryViewModel(application: Application) : AndroidViewModel(application) {
    private val preferences = application.getSharedPreferences("webtv", 0)
    private val saved = preferences.getString("server", "").orEmpty()
    private val mutable = MutableStateFlow(LibraryState(server = saved))
    private var refreshing = false
    val state = mutable.asStateFlow()

    init { if (saved.isNotEmpty()) connect(saved) }

    fun editServer() { mutable.update { it.copy(editingServer = true, error = null) } }
    fun cancelEdit() { mutable.update { it.copy(editingServer = it.server.isEmpty(), error = null) } }

    fun connect(input: String) {
        if (mutable.value.busy) return
        mutable.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            try {
                val server = ServerAddress.normalize(input)
                val api = WebTvApi(server)
                api.checkHealth()
                val warning = api.rescanLibrary()
                val library = api.library()
                preferences.edit().putString("server", server).apply()
                mutable.value = LibraryState(server = server, editingServer = false, library = library, error = warning)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                mutable.update { it.copy(busy = false, editingServer = true, error = error.message ?: "Cannot connect. Check the IP, Wi-Fi and running server.") }
            }
        }
    }

    fun onAppOpened() {
        val current = mutable.value
        if (current.server.isNotEmpty() && !current.editingServer && current.playing == null) refresh()
    }

    fun refresh(silent: Boolean = false) {
        if (mutable.value.busy || refreshing || silent && !ProgressQueue.idle) return
        refreshing = true
        val server = mutable.value.server
        if (!silent) mutable.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            try {
                val api = WebTvApi(server)
                val warning = if (silent) null else api.rescanLibrary()
                val library = if (silent) {
                    val phones = api.phoneShares()
                    mutable.value.library.copy(videos = (mutable.value.library.videos.filter { it.source != "phone" } + phones).sortedBy { it.name.lowercase() })
                } else api.library()
                if (mutable.value.server == server && !mutable.value.editingServer && mutable.value.playing == null && (!silent || ProgressQueue.idle))
                    mutable.update { it.copy(library = library, busy = false, error = if (silent) it.error else warning) }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (!silent) mutable.update { it.copy(busy = false, error = error.message ?: "Cannot refresh library") }
            } finally {
                refreshing = false
                if (!silent && mutable.value.server == server) mutable.update { it.copy(busy = false) }
            }
        }
    }

    fun play(video: Video) { mutable.update { it.copy(playing = video, lastVideoId = video.id, error = null) } }
    fun closePlayer() { mutable.update { it.copy(playing = null) } }
    fun progress(video: Video, position: Double, completed: Boolean) {
        val server = mutable.value.server
        mutable.update { state -> state.copy(library = state.library.copy(videos = state.library.videos.map {
            if (it.id == video.id) it.copy(position = position, completed = completed, watchedAt = System.currentTimeMillis()) else it
        })) }
        ProgressQueue.enqueue {
            try { WebTvApi(server).saveProgress(video.id, position, completed) }
            catch (error: Exception) {
                withContext(Dispatchers.Main) { mutable.update { it.copy(error = "Progress could not be saved. Check the server connection.") } }
            }
        }
    }
}
