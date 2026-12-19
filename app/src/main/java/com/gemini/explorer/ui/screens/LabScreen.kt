package com.gemini.explorer.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gemini.explorer.data.GeminiModel
import com.gemini.explorer.data.LabTest
import com.gemini.explorer.data.StepStatus
import com.gemini.explorer.ui.UiState
import com.gemini.explorer.ui.components.GradientButton
import com.gemini.explorer.ui.components.GxCard
import com.gemini.explorer.ui.components.GxChip
import com.gemini.explorer.ui.components.GxScreen
import com.gemini.explorer.ui.components.OutlineButton
import com.gemini.explorer.ui.components.SectionLabel
import com.gemini.explorer.ui.theme.Gx

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LabScreen(
    state: UiState,
    onBack: () -> Unit,
    onRun: (LabTest, String, Uri?) -> Unit,
    onStop: () -> Unit,
    onReplay: () -> Unit
) {
    var testName by rememberSaveable { mutableStateOf(LabTest.LIVE.name) }
    var modelName by rememberSaveable { mutableStateOf<String?>(null) }
    var pickedVideo by rememberSaveable { mutableStateOf<Uri?>(null) }
    var armed by remember { mutableStateOf(false) }

    val test = LabTest.valueOf(testName)
    val lab = state.lab

    val compatible = remember(state.models, test) {
        state.models.filter { test.supports(it) }.sortedBy { it.title.lowercase() }
    }
    val selected = compatible.firstOrNull { it.name == modelName } ?: compatible.firstOrNull()
    val isVeo = selected != null &&
        selected.id.contains("veo", ignoreCase = true) &&
        "predictLongRunning" in selected.supportedMethods
    val needsVideo = test == LabTest.VIDEO && selected != null && !isVeo

    LaunchedEffect(selected?.name, testName) { armed = false }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) pickedVideo = uri
    }

    GxScreen(title = "LAB", onBack = onBack) { padding ->
        Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.widthIn(max = 640.dp).fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        LabTest.values().forEach { t ->
                            LabChip(t.label, t == test) {
                                testName = t.name
                                modelName = null
                            }
                        }
                    }
                }

                item {
                    GxCard(Modifier.fillMaxWidth()) {
                        SectionLabel("${test.label} TESTER")
                        Text(test.blurb, color = Gx.Text, fontSize = 14.sp)
                        Text("Needs: ${test.needs}", color = Gx.Muted, fontSize = 12.sp)
                        Text(
                            "Tests use a little of your quota.",
                            color = Gx.Muted, fontSize = 12.sp
                        )
                    }
                }

                item {
                    GxCard(Modifier.fillMaxWidth()) {
                        SectionLabel("SELECTED MODEL")
                        if (selected == null) {
                            Text(
                                if (state.models.isEmpty()) "Scan your models first."
                                else "None of your models supports this test.",
                                color = Gx.Warn, fontSize = 14.sp
                            )
                        } else {
                            Text(selected.title, color = Gx.Text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                            Text(selected.id, color = Gx.Muted, fontSize = 12.sp)
                        }
                        if (needsVideo) {
                            OutlineButton(
                                text = if (pickedVideo == null) "PICK VIDEO" else "CHANGE VIDEO",
                                onClick = { picker.launch("video/*") },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text(
                                pickedVideo?.lastPathSegment ?: "No video picked yet. Max 8 MB (about 10 seconds).",
                                color = Gx.Muted, fontSize = 12.sp
                            )
                        }
                        if (isVeo) {
                            Text(
                                "Veo generates a real video. It can take minutes and costs money on paid keys.",
                                color = Gx.Warn, fontSize = 12.sp
                            )
                        }
                    }
                }

                item {
                    if (lab.running) {
                        OutlineButton(text = "STOP", onClick = onStop, modifier = Modifier.fillMaxWidth())
                    } else {
                        GradientButton(
                            text = if (isVeo && !armed) "RUN (PAID MODEL · TAP TWICE)" else "RUN TEST",
                            onClick = {
                                if (selected != null) {
                                    if (isVeo && !armed) {
                                        armed = true
                                    } else {
                                        armed = false
                                        onRun(test, selected.name, pickedVideo)
                                    }
                                }
                            },
                            enabled = selected != null && (!needsVideo || pickedVideo != null),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                if (lab.test != null) {
                    item {
                        GxCard(Modifier.fillMaxWidth()) {
                            SectionLabel("RESULT · ${lab.test.label} · ${lab.modelTitle.orEmpty()}")
                            if (lab.running) {
                                LinearProgressIndicator(
                                    modifier = Modifier.fillMaxWidth(),
                                    color = Gx.Purple,
                                    trackColor = Gx.CardBorder
                                )
                            }
                            lab.steps.forEach { step ->
                                val mark = when (step.status) {
                                    StepStatus.PASS -> "✓"
                                    StepStatus.FAIL -> "✗"
                                    StepStatus.INFO -> "•"
                                }
                                val color = when (step.status) {
                                    StepStatus.PASS -> Gx.Ok
                                    StepStatus.FAIL -> Gx.Error
                                    StepStatus.INFO -> Gx.Text
                                }
                                Text("$mark ${step.text}", color = color, fontSize = 13.sp)
                            }
                            lab.outcome?.let { o ->
                                GxChip(if (o.passed) "PASSED" else "FAILED", if (o.passed) Gx.Ok else Gx.Error)
                                Text(o.summary, color = Gx.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            }
                            if (lab.canReplay) {
                                OutlineButton(
                                    text = "PLAY AUDIO AGAIN",
                                    onClick = onReplay,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }

                item { SectionLabel("COMPATIBLE MODELS (${compatible.size})") }
                items(compatible, key = { it.name }) { m ->
                    ModelRow(m, m.name == selected?.name) {
                        modelName = m.name
                    }
                }
                item { Box(Modifier.padding(8.dp)) }
            }
        }
    }
}

@Composable
private fun LabChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, fontSize = 12.sp) },
        colors = FilterChipDefaults.filterChipColors(
            containerColor = Gx.Card,
            labelColor = Gx.Muted,
            selectedContainerColor = Gx.Purple.copy(alpha = 0.35f),
            selectedLabelColor = Gx.Text
        )
    )
}

@Composable
private fun ModelRow(m: GeminiModel, selected: Boolean, onClick: () -> Unit) {
    GxCard(Modifier.fillMaxWidth(), onClick = onClick) {
        Text(m.title, color = Gx.Text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Text(m.id, color = Gx.Muted, fontSize = 12.sp)
        if (selected) GxChip("SELECTED", Gx.Ok)
    }
}