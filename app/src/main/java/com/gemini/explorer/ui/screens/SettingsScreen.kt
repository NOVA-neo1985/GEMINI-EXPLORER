package com.gemini.explorer.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape
import com.gemini.explorer.ui.UiState
import com.gemini.explorer.ui.components.GradientButton
import com.gemini.explorer.ui.components.GxCard
import com.gemini.explorer.ui.components.GxScreen
import com.gemini.explorer.ui.components.OutlineButton
import com.gemini.explorer.ui.components.SectionLabel
import com.gemini.explorer.ui.components.gxFieldColors
import com.gemini.explorer.ui.theme.Gx

@Composable
fun SettingsScreen(
    state: UiState,
    onBack: () -> Unit,
    onSave: (String) -> Unit,
    onRemove: () -> Unit
) {
    // Deliberately plain `remember` (not rememberSaveable) so the key is never written to saved instance state.
    var key by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }

    LaunchedEffect(state.settingsMessage, state.settingsOk) {
        if (state.settingsOk) key = ""
    }

    GxScreen(title = "API SETTINGS", onBack = onBack) { padding ->
        Box(Modifier.padding(padding).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier
                    .widthIn(max = 640.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                GxCard(Modifier.fillMaxWidth()) {
                    SectionLabel("GEMINI API KEY")
                    Text(
                        if (state.hasKey) "A key is stored securely on this device. Enter a new one to replace it."
                        else "Enter your own key. Create one at aistudio.google.com/apikey.",
                        color = Gx.Muted, fontSize = 13.sp
                    )
                    OutlinedTextField(
                        value = key,
                        onValueChange = { key = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("API key") },
                        shape = RoundedCornerShape(14.dp),
                        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                        colors = gxFieldColors(),
                        trailingIcon = {
                            TextButton(onClick = { visible = !visible }) { Text(if (visible) "HIDE" else "SHOW") }
                        }
                    )
                    state.settingsMessage?.let {
                        Text(it, color = if (state.settingsOk) Gx.Ok else Gx.Error, fontSize = 13.sp)
                    }
                }

                GradientButton(
                    text = if (state.settingsBusy) "VALIDATING…" else "VALIDATE & SAVE",
                    onClick = { onSave(key) },
                    enabled = key.isNotBlank() && !state.settingsBusy,
                    modifier = Modifier.fillMaxWidth()
                )
                if (state.hasKey) {
                    OutlineButton(text = "REMOVE STORED KEY", onClick = onRemove, modifier = Modifier.fillMaxWidth())
                }

                GxCard(Modifier.fillMaxWidth()) {
                    SectionLabel("PRIVACY")
                    Text(
                        "Your key is encrypted with the Android Keystore, sent only to " +
                            "generativelanguage.googleapis.com in a request header, and never logged.",
                        color = Gx.Muted, fontSize = 13.sp
                    )
                }
            }
        }
    }
}
