package com.webtv.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.webtv.core.PhoneShareClient
import com.webtv.core.PhoneShareStatus
import com.webtv.core.PhoneVideoMetadata
import com.webtv.core.ServerAddress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.EOFException

data class SharingState(val active: Boolean = false, val name: String = "", val server: String = "",
    val message: String = "Choose a video to share with your TV.", val error: Boolean = false)

object PhoneSharing {
    internal val mutable = MutableStateFlow(SharingState())
    val state = mutable.asStateFlow()
}

class PhoneShareService : Service() {
    companion object {
        const val STOP = "com.webtv.phone.STOP"
        private const val CHANNEL = "phone-sharing"
        private const val NOTIFICATION = 1
        fun start(context: Context, server: String, uri: Uri) {
            androidx.core.content.ContextCompat.startForegroundService(context,
                Intent(context, PhoneShareService::class.java).putExtra("server", server).putExtra("uri", uri.toString()))
        }
        fun stop(context: Context) { context.stopService(Intent(context, PhoneShareService::class.java)) }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var client: PhoneShareClient? = null
    private var descriptor: ParcelFileDescriptor? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var started = false
    private val resources = Any()
    @Volatile private var stopping = false

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Video sharing", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { stopSelf(); return START_NOT_STICKY }
        if (started) return START_NOT_STICKY
        started = true
        val server = intent?.getStringExtra("server").orEmpty()
        val uri = intent?.getStringExtra("uri")?.let(Uri::parse)
        PhoneSharing.mutable.value = SharingState(active = true, server = server, message = "Opening video…")
        try {
            ServiceCompat.startForeground(this, NOTIFICATION, notification("Opening video…"),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0)
        } catch (error: Exception) { fail("Cannot start sharing: ${error.message}"); return START_NOT_STICKY }
        scope.launch {
            try {
                require(uri != null && uri.scheme == "content") { "Choose a video using the file picker" }
                val normalized = ServerAddress.normalize(server)
                val file = contentResolver.openFileDescriptor(uri, "r") ?: error("Cannot open the selected video")
                synchronized(resources) {
                    if (stopping) { file.close(); throw CancellationException("Sharing stopped") }
                    descriptor = file
                }
                Os.lseek(file.fileDescriptor, 0, OsConstants.SEEK_CUR) // Cloud/pipe sources cannot provide random byte ranges.
                var name = "Shared video.mp4"
                var size = file.statSize
                contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameColumn >= 0) name = cursor.getString(nameColumn) ?: name
                        val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (size <= 0 && sizeColumn >= 0 && !cursor.isNull(sizeColumn)) size = cursor.getLong(sizeColumn)
                    }
                }
                require(size > 0) { "Choose a local video with a known file size" }
                val mime = contentResolver.getType(uri)?.lowercase()?.takeIf { it.startsWith("video/") } ?: "application/octet-stream"
                var duration: Double? = null
                var width: Int? = null
                var height: Int? = null
                // Metadata is optional; an unsupported container must not prevent direct sharing.
                runCatching {
                    val retriever = MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(file.fileDescriptor)
                        duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toDoubleOrNull()?.div(1000)
                        width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
                        height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
                    } finally { retriever.release() }
                }
                val power = getSystemService(PowerManager::class.java)
                synchronized(resources) {
                    if (stopping) throw CancellationException("Sharing stopped")
                    PhoneSharing.mutable.value = SharingState(active = true, name = name, server = normalized, message = "Connecting…")
                    wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WebTV:PhoneSharing").apply {
                        setReferenceCounted(false); acquire(60 * 60 * 1000L)
                    }
                }
                scope.launch { while (true) { delay(30 * 60 * 1000L); synchronized(resources) { if (!stopping) wakeLock?.acquire(60 * 60 * 1000L) } } }
                synchronized(resources) {
                if (stopping) throw CancellationException("Sharing stopped")
                client = PhoneShareClient(normalized, PhoneVideoMetadata(name, size, mime, Build.MODEL.ifBlank { "Android phone" }, duration, width, height), scope,
                    read = { offset, length ->
                        val bytes = ByteArray(length)
                        var total = 0
                        while (total < length) {
                            val count = Os.pread(file.fileDescriptor, bytes, total, length - total, offset + total)
                            if (count <= 0) throw EOFException("Video changed or permission was revoked")
                            total += count
                        }
                        bytes
                    }, onStatus = { status, message ->
                        synchronized(resources) {
                        if (stopping) Unit
                        else if (status == PhoneShareStatus.ERROR) fail(message)
                        else {
                            PhoneSharing.mutable.value = PhoneSharing.mutable.value.copy(message = message)
                            getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(message))
                        }
                        }
                    }).also { it.start() }
                }
            } catch (error: Exception) {
                if (error !is CancellationException) fail(error.message ?: "Select a local, seekable video and try again")
            }
        }
        return START_NOT_STICKY
    }

    private fun fail(message: String) {
        if (stopping) return
        PhoneSharing.mutable.value = PhoneSharing.mutable.value.copy(active = false, message = message, error = true)
        stopSelf()
    }

    private fun notification(message: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, PhoneShareService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_webtv)
            .setContentTitle("WebTV · ${PhoneSharing.mutable.value.name.ifEmpty { "Video sharing" }}")
            .setContentText(message).setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .addAction(0, "Stop sharing", stop).setCategory(NotificationCompat.CATEGORY_SERVICE).build()
    }

    override fun onDestroy() {
        synchronized(resources) {
        stopping = true
        client?.close()
        scope.cancel()
        runCatching { descriptor?.close() }
        wakeLock?.let { if (it.isHeld) it.release() }
        }
        if (!PhoneSharing.mutable.value.error) PhoneSharing.mutable.value = SharingState(message = "Sharing stopped. Your video stays on this phone.")
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null
}
