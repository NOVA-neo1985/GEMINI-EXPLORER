package com.gemini.explorer.ui.screens

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gemini.explorer.ui.UiState
import com.gemini.explorer.ui.components.GradientButton
import com.gemini.explorer.ui.components.GxCard
import com.gemini.explorer.ui.components.GxChip
import com.gemini.explorer.ui.components.GxScreen
import com.gemini.explorer.ui.components.OutlineButton
import com.gemini.explorer.ui.components.SectionLabel
import com.gemini.explorer.ui.components.gxFieldColors
import com.gemini.explorer.ui.theme.Gx

private const val KEY_PAGE_URL = "https://aistudio.google.com/apikey"

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    state: UiState,
    onBack: () -> Unit,
    onSave: (key: String, label: String) -> Unit,
    onSelect: (String) -> Unit,
    onDelete: (String) -> Unit,
    onGetKey: (String) -> String?
) {
    // Deliberately plain `remember` (not rememberSaveable) so keys are never written to saved instance state.
    var key by remember { mutableStateOf("") }
    var label by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    var revealed by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var confirmDelete by remember { mutableStateOf<String?>(null) }

    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current

    LaunchedEffect(state.settingsMessage, state.settingsOk) {
        if (state.settingsOk) {
            key = ""
            label = ""
        }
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
                    SectionLabel("ADD A GEMINI API KEY")
                    Text(
                        "Keys are validated with Google before they are saved.",
                        color = Gx.Muted, fontSize = 13.sp
                    )
                    OutlinedTextField(
                        value = label,
                        onValueChange = { label = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Name (optional)") },
                        shape = RoundedCornerShape(14.dp),
                        colors = gxFieldColors()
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
                    onClick = { onSave(key, label) },
                    enabled = key.isNotBlank() && !state.settingsBusy,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlineButton(
                    text = "GET A KEY (GOOGLE AI STUDIO)",
                    onClick = {
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(KEY_PAGE_URL)))
                        } catch (e: Exception) {
                            Toast.makeText(context, "No browser found. Open $KEY_PAGE_URL manually.", Toast.LENGTH_LONG).show()
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                SectionLabel("SAVED KEYS (${state.savedKeys.size})")
                if (state.savedKeys.isEmpty()) {
                    GxCard(Modifier.fillMaxWidth()) {
                        Text("No saved keys yet.", color = Gx.Muted, fontSize = 14.sp)
                    }
                }
                state.savedKeys.forEach { info ->
                    val shown = revealed[info.id]
                    GxCard(Modifier.fillMaxWidth()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                info.label,
                                color = Gx.Text, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (info.active) GxChip("ACTIVE", Gx.Ok)
                        }
                        SelectionContainer {
                            Text(
                                shown ?: info.preview,
                                color = Gx.Muted, fontSize = 13.sp, fontFamily = FontFamily.Monospace
                            )
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = {
                                if (shown != null) {
                                    revealed = revealed - info.id
                                } else {
                                    val full = onGetKey(info.id)
                                    if (full != null) revealed = revealed + (info.id to full)
                                }
                            }) { Text(if (shown != null) "HIDE" else "SHOW") }

                            TextButton(onClick = {
                                val full = onGetKey(info.id)
                                if (full != null) {
                                    clipboard.setText(AnnotatedString(full))
                                    Toast.makeText(context, "Key copied", Toast.LENGTH_SHORT).show()
                                }
                            }) { Text("COPY") }

                            if (!info.active) {
                                TextButton(onClick = { onSelect(info.id) }) { Text("USE") }
                            }

                            TextButton(
                                onClick = {
                                    if (confirmDelete == info.id) {
                                        revealed = revealed - info.id
                                        confirmDelete = null
                                        onDelete(info.id)
                                    } else {
                                        confirmDelete = info.id
                                    }
                                },
                                colors = ButtonDefaults.textButtonColors(contentColor = Gx.Error)
                            ) { Text(if (confirmDelete == info.id) "TAP AGAIN TO DELETE" else "DELETE") }
                        }
                    }
                }

                GxCard(Modifier.fillMaxWidth()) {
                    SectionLabel("PRIVACY")
                    Text(
                        "Saved keys are encrypted with the Android Keystore, sent only to " +
                            "generativelanguage.googleapis.com in a request header, and never logged. " +
                            "SHOW and COPY reveal a key on this screen only.",
                        color = Gx.Muted, fontSize = 13.sp
                    )
                }
            }
        }
    }
}