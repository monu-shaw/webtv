package com.webtv.phone

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.webtv.core.ServerAddress
import com.webtv.core.WebTvApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val preferences = getSharedPreferences("webtv", 0)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFFB6E885), onPrimary = Color(0xFF172115), background = Color(0xFF101311))) {
                val sharing by PhoneSharing.state.collectAsStateWithLifecycle()
                var address by rememberSaveable { mutableStateOf(preferences.getString("server", "").orEmpty()) }
                var connected by rememberSaveable { mutableStateOf("") }
                var busy by remember { mutableStateOf(false) }
                var error by rememberSaveable { mutableStateOf<String?>(null) }
                val scope = rememberCoroutineScope()
                val keyboard = LocalSoftwareKeyboardController.current
                val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                    if (uri != null && connected.isNotEmpty() && !PhoneSharing.state.value.active) {
                        try { PhoneShareService.start(this, connected, uri) }
                        catch (failure: Exception) { error = failure.message ?: "Cannot start sharing" }
                    }
                }
                val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
                    picker.launch(arrayOf("video/*"))
                }
                LaunchedEffect(sharing.server, sharing.active) {
                    if (sharing.active) { connected = sharing.server; address = sharing.server }
                }
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp).widthIn(max = 640.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp)) {
                        Text("webtv.", style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.primary)
                        Text("From your phone to your TV.", style = MaterialTheme.typography.headlineMedium)
                        Text("Keep your phone, computer and TV on the same home network.")
                        OutlinedTextField(value = address, onValueChange = { address = it; connected = ""; error = null },
                            label = { Text("Computer's LAN address") }, placeholder = { Text("192.168.1.10:3000") },
                            singleLine = true, enabled = !sharing.active && !busy, modifier = Modifier.fillMaxWidth())
                        Button(enabled = !sharing.active && !busy && address.isNotBlank(), onClick = {
                            keyboard?.hide()
                            scope.launch {
                                busy = true; error = null
                                try {
                                    val server = ServerAddress.normalize(address)
                                    WebTvApi(server).checkPhoneSharing()
                                    connected = server; address = server
                                    preferences.edit().putString("server", server).apply()
                                } catch (failure: Exception) {
                                    if (failure is CancellationException) throw failure
                                    connected = ""; error = failure.message ?: "Cannot connect to WebTV"
                                } finally { busy = false }
                            }
                        }) { Text(if (busy) "Connecting…" else if (connected.isNotEmpty()) "Connected · Check again" else "Connect") }
                        if (error != null) Text(error!!, color = MaterialTheme.colorScheme.error)
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(if (sharing.active) "Sharing with your TV" else "Share a video", style = MaterialTheme.typography.titleLarge)
                                if (sharing.name.isNotEmpty()) Text(sharing.name)
                                Text(sharing.message, color = if (sharing.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                                if (sharing.active) OutlinedButton(onClick = { PhoneShareService.stop(this@MainActivity) }) { Text("Stop sharing") }
                                else Button(enabled = connected.isNotEmpty() && !busy, onClick = {
                                    error = null
                                    if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                                        permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    else picker.launch(arrayOf("video/*"))
                                }) { Text("Choose video & share") }
                            }
                        }
                        Text("On TV, open Shared from phone and select your video.", style = MaterialTheme.typography.titleMedium)
                        Text("The original stays on your phone. Sharing uses battery and stops if you force-close this app or lose the connection. The TV must support the video's format.", style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }
        }
    }
}
