package com.webtv.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text

@Composable
fun ServerScreen(server: String, busy: Boolean, error: String?, onConnect: (String) -> Unit, onCancel: (() -> Unit)?) {
    var input by rememberSaveable(server) { mutableStateOf(server) }
    var focused by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    fun submit() { keyboard?.hide(); onConnect(input) }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Column(Modifier.fillMaxSize().padding(horizontal = 64.dp, vertical = 36.dp), verticalArrangement = Arrangement.Center) {
        Text("WEBTV / YOUR HOME CINEMA", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.height(16.dp))
        Text("Connect to your computer", style = MaterialTheme.typography.headlineLarge)
        Spacer(Modifier.height(12.dp))
        Text("Start WebTV on your computer, then enter its LAN IP and port.\nKeep both devices on the same home network.", style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(24.dp))
        Text("Server address", style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.height(8.dp))
        BasicTextField(
            value = input, onValueChange = { input = it }, singleLine = true, enabled = !busy,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = Color.White),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { submit() }),
            modifier = Modifier.width(560.dp).focusRequester(focus).onFocusChanged { focused = it.isFocused }
                .border(if (focused) 3.dp else 1.dp, if (focused) MaterialTheme.colorScheme.primary else Color.Gray, RoundedCornerShape(8.dp))
                .background(Color(0xFF1B231D), RoundedCornerShape(8.dp)).padding(16.dp),
            decorationBox = { field ->
                if (input.isEmpty()) Text("192.168.1.10:3000", color = Color.Gray)
                field()
            },
        )
        Spacer(Modifier.height(12.dp))
        Text(error ?: "Find the address in the server terminal. Private LAN addresses only.",
            color = if (error != null) Color(0xFFFFB4A4) else Color(0xFF9EAEA1),
            modifier = Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(24.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Button(onClick = { submit() }, enabled = !busy) { Text(if (busy) "Connecting…" else "Connect") }
            if (onCancel != null) Button(onClick = onCancel, enabled = !busy) { Text("Cancel") }
        }
    }
}
