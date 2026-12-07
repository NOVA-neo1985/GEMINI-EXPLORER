package com.gemini.explorer.ui.screens

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gemini.explorer.data.GeminiModel
import com.gemini.explorer.ui.UiState
import com.gemini.explorer.ui.components.GradientButton
import com.gemini.explorer.ui.components.GxCard
import com.gemini.explorer.ui.components.GxChip
import com.gemini.explorer.ui.components.GxScreen
import com.gemini.explorer.ui.components.SectionLabel
import com.gemini.explorer.ui.components.gxFieldColors
import com.gemini.explorer.ui.theme.Gx
import java.text.NumberFormat

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelDetailScreen(
    state: UiState,
    modelId: String,
    onBack: () -> Unit,
    onResetTest: () -> Unit,
    onRunTest: (modelName: String, prompt: String) -> Unit
) {
    val model = state.models.firstOrNull { it.id == modelId }
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current

    DisposableEffect(modelId) {
        onResetTest()
        onDispose { }
    }

    GxScreen(title = "MODEL DETAILS", onBack = onBack) { padding ->
        Box(Modifier.padding(padding).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            if (model == null) {
                GxCard(Modifier.padding(20.dp).fillMaxWidth()) {
                    Text(
                        "This model is not in the current list. Go back and refresh the model list.",
                        color = Gx.Muted
                    )
                }
                return@Box
            }
            Column(
                Modifier
                    .widthIn(max = 640.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                GxCard(Modifier.fillMaxWidth()) {
                    Text(model.title, color = Gx.Text, fontSize = 22.sp, fontWeight = FontWeight.Black)
                    Text(model.id, color = Gx.Muted, fontSize = 13.sp)
                    GradientButton(
                        text = "COPY MODEL ID",
                        onClick = {
                            clipboard.setText(AnnotatedString(model.id))
                            Toast.makeText(context, "Model ID copied", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                    )
                }

                GxCard(Modifier.fillMaxWidth()) {
                    SectionLabel("IDENTITY")
                    InfoRow("Resource name", model.name)
                    InfoRow("Display name", model.displayName)
                    InfoRow("Base model ID", model.baseModelId)
                    InfoRow("Version", model.version)
                    InfoRow("Family (derived from ID)", model.family)
                }

                GxCard(Modifier.fillMaxWidth()) {
                    SectionLabel("DESCRIPTION")
                    InfoRow(null, model.description)
                }

                GxCard(Modifier.fillMaxWidth()) {
                    SectionLabel("SUPPORTED METHODS")
                    if (model.supportedMethods.isEmpty()) {
                        InfoRow(null, null)
                    } else {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) { model.supportedMethods.forEach { GxChip(it, Gx.Blue) } }
                    }
                    InfoRow("Supports generation", if (model.supportsGeneration) "Yes" else "No")
                    Text(
                        "Input/output modalities are not reported by the models.list endpoint, " +
                            "so this app does not guess them.",
                        color = Gx.Muted, fontSize = 12.sp, fontStyle = FontStyle.Italic
                    )
                }

                GxCard(Modifier.fillMaxWidth()) {
                    SectionLabel("LIMITS & SAMPLING DEFAULTS")
                    InfoRow("Input token limit", model.inputTokenLimit?.let(::fmt))
                    InfoRow("Output token limit", model.outputTokenLimit?.let(::fmt))
                    InfoRow("Temperature", model.temperature?.toString())
                    InfoRow("Max temperature", model.maxTemperature?.toString())
                    InfoRow("Top-P", model.topP?.toString())
                    InfoRow("Top-K", model.topK?.toString())
                    InfoRow("Thinking", model.thinking?.let { if (it) "Yes" else "No" })
                }

                TestCard(state, model, onRunTest)
            }
        }
    }
}

@Composable
private fun TestCard(state: UiState, model: GeminiModel, onRunTest: (String, String) -> Unit) {
    var prompt by remember(model.name) { mutableStateOf("Say hello in one short sentence.") }
    val test = state.test
    GxCard(Modifier.fillMaxWidth()) {
        SectionLabel("TEST THIS MODEL")
        if (!model.supportsGenerateContent) {
            Text(
                "Testing is disabled: this model's metadata does not list the generateContent method.",
                color = Gx.Warn, fontSize = 13.sp
            )
            return@GxCard
        }
        OutlinedTextField(
            value = prompt,
            onValueChange = { prompt = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Prompt") },
            minLines = 2,
            maxLines = 6,
            shape = RoundedCornerShape(14.dp),
            colors = gxFieldColors()
        )
        GradientButton(
            text = if (test.running) "WAITING FOR RESPONSE…" else "SEND TEST PROMPT",
            onClick = { onRunTest(model.name, prompt) },
            enabled = !test.running && prompt.isNotBlank(),
            modifier = Modifier.fillMaxWidth()
        )
        test.error?.let { Text(it, color = Gx.Error, fontSize = 13.sp) }
        test.response?.let {
            SectionLabel("RESPONSE")
            SelectionContainer { Text(it, color = Gx.Text, fontSize = 14.sp) }
        }
    }
}

@Composable
private fun InfoRow(label: String?, value: String?) {
    Column(Modifier.padding(vertical = 2.dp)) {
        if (label != null) Text(label, color = Gx.Muted, fontSize = 12.sp)
        if (value != null) Text(value, color = Gx.Text, fontSize = 14.sp)
        else Text("Not provided by API", color = Gx.Muted, fontSize = 14.sp, fontStyle = FontStyle.Italic)
    }
}

private fun fmt(n: Long): String = NumberFormat.getIntegerInstance().format(n)