package com.gemini.explorer.ui.screens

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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gemini.explorer.data.ProbeKind
import com.gemini.explorer.data.ProbeResult
import com.gemini.explorer.data.ProbeStatus
import com.gemini.explorer.ui.UiState
import com.gemini.explorer.ui.components.GradientButton
import com.gemini.explorer.ui.components.GxCard
import com.gemini.explorer.ui.components.GxChip
import com.gemini.explorer.ui.components.GxScreen
import com.gemini.explorer.ui.components.OutlineButton
import com.gemini.explorer.ui.components.SectionLabel
import com.gemini.explorer.ui.theme.Gx

private fun kindColor(kind: ProbeKind?): Color = when (kind) {
    ProbeKind.TEXT -> Gx.Blue
    ProbeKind.IMAGE -> Gx.Purple
    ProbeKind.EMBEDDING -> Gx.Warn
    null -> Gx.Muted
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScoutScreen(
    state: UiState,
    onBack: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onOpen: (String) -> Unit
) {
    val scout = state.scout
    var filter by rememberSaveable { mutableStateOf("ALL") }
    var showOthers by rememberSaveable { mutableStateOf(false) }

    val working = remember(scout.results) {
        scout.results.filter { it.status == ProbeStatus.OK }.sortedBy { it.title.lowercase() }
    }
    val others = remember(scout.results) {
        scout.results.filter { it.status != ProbeStatus.OK }.sortedBy { it.title.lowercase() }
    }
    val shown = remember(working, filter) {
        if (filter == "ALL") working else working.filter { it.kind?.name == filter }
    }

    GxScreen(title = "SCOUT", onBack = onBack) { padding ->
        Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.widthIn(max = 640.dp).fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item {
                    GxCard(Modifier.fillMaxWidth()) {
                        SectionLabel("MODEL TESTER")
                        Text(
                            when {
                                scout.running -> "Testing ${scout.done} of ${scout.total}…"
                                scout.finished -> "Done. ${working.size} of ${scout.total} models responded."
                                else -> "Scout sends one tiny test request to every model your key can reach and keeps only the ones that answer."
                            },
                            color = Gx.Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold
                        )
                        if (scout.running) {
                            LinearProgressIndicator(
                                progress = {
                                    if (scout.total == 0) 0f else scout.done / scout.total.toFloat()
                                },
                                modifier = Modifier.fillMaxWidth(),
                                color = Gx.Purple,
                                trackColor = Gx.CardBorder
                            )
                            scout.current?.let {
                                Text("Now testing: $it", color = Gx.Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        scout.note?.let { Text(it, color = Gx.Warn, fontSize = 13.sp) }
                        Text(
                            "Tests use a little of your quota. Image models generate a real image.",
                            color = Gx.Muted, fontSize = 12.sp
                        )
                    }
                }

                item {
                    if (scout.running) {
                        OutlineButton(text = "STOP SCOUT", onClick = onStop, modifier = Modifier.fillMaxWidth())
                    } else {
                        GradientButton(
                            text = if (scout.finished) "RUN SCOUT AGAIN" else "RUN SCOUT",
                            onClick = onStart,
                            enabled = state.models.isNotEmpty() && state.hasKey && !state.scanning,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                if (working.isNotEmpty()) {
                    item {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            ScoutChip("ALL (${working.size})", filter == "ALL") { filter = "ALL" }
                            ProbeKind.values().forEach { kind ->
                                val count = working.count { it.kind == kind }
                                if (count > 0) {
                                    ScoutChip("${kind.name} ($count)", filter == kind.name) { filter = kind.name }
                                }
                            }
                        }
                    }
                    items(shown, key = { it.modelName }) { r -> ResultCard(r) { onOpen(r.modelId) } }
                } else if (scout.finished) {
                    item {
                        GxCard(Modifier.fillMaxWidth()) {
                            Text(
                                "No model responded. Check the reasons below, or try again later if you were rate limited.",
                                color = Gx.Muted, fontSize = 14.sp
                            )
                        }
                    }
                }

                if (others.isNotEmpty()) {
                    item {
                        TextButton(onClick = { showOthers = !showOthers }) {
                            Text(
                                (if (showOthers) "HIDE" else "SHOW") +
                                    " MODELS THAT DID NOT RESPOND (${others.size})"
                            )
                        }
                    }
                    if (showOthers) {
                        items(others, key = { it.modelName }) { r -> OtherCard(r) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScoutChip(label: String, selected: Boolean, onClick: () -> Unit) {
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ResultCard(r: ProbeResult, onClick: () -> Unit) {
    GxCard(Modifier.fillMaxWidth(), onClick = onClick) {
        Text(r.title, color = Gx.Text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Text(r.modelId, color = Gx.Muted, fontSize = 12.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            r.kind?.let { GxChip(it.name, kindColor(it)) }
            GxChip("${r.latencyMs} ms", Gx.Muted)
        }
        r.sample?.let {
            Text(it, color = Gx.Text, fontSize = 13.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OtherCard(r: ProbeResult) {
    GxCard(Modifier.fillMaxWidth()) {
        Text(r.title, color = Gx.Text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Text(r.modelId, color = Gx.Muted, fontSize = 12.sp)
        val (label, color) = when (r.status) {
            ProbeStatus.RATE_LIMITED -> "RATE LIMITED" to Gx.Warn
            ProbeStatus.SKIPPED -> "NOT TESTED" to Gx.Muted
            else -> "NO RESPONSE" to Gx.Error
        }
        GxChip(label, color)
        r.detail?.let { Text(it, color = Gx.Muted, fontSize = 12.sp) }
    }
}