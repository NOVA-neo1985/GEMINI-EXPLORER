package com.gemini.explorer.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gemini.explorer.data.GeminiModel
import com.gemini.explorer.ui.UiState
import com.gemini.explorer.ui.components.GxCard
import com.gemini.explorer.ui.components.GxChip
import com.gemini.explorer.ui.components.GxScreen
import com.gemini.explorer.ui.components.gxFieldColors
import com.gemini.explorer.ui.theme.Gx
import java.text.NumberFormat

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelListScreen(
    state: UiState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onOpen: (GeminiModel) -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    var family by rememberSaveable { mutableStateOf<String?>(null) }
    var capability by rememberSaveable { mutableStateOf<String?>(null) }
    var ascending by rememberSaveable { mutableStateOf(true) }

    val models = state.models
    val families = remember(models) { models.map { it.family }.distinct().sorted() }
    val capabilities = remember(models) { models.flatMap { it.supportedMethods }.distinct().sorted() }

    val shown = remember(models, query, family, capability, ascending) {
        val filtered = models.filter { m ->
            (query.isBlank() || m.title.contains(query, true) || m.id.contains(query, true)) &&
                (family == null || m.family == family) &&
                (capability == null || capability in m.supportedMethods)
        }
        val sorted = filtered.sortedBy { it.title.lowercase() }
        if (ascending) sorted else sorted.reversed()
    }

    GxScreen(
        title = "MODELS",
        onBack = onBack,
        actions = {
            TextButton(onClick = onRefresh, enabled = !state.scanning) {
                Text(if (state.scanning) "…" else "REFRESH")
            }
        }
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 640.dp).fillMaxSize().padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("Search by name or ID") },
                    shape = RoundedCornerShape(14.dp),
                    colors = gxFieldColors()
                )

                if (families.isNotEmpty()) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item { GxFilterChip("All families", family == null) { family = null } }
                        items(families) { f -> GxFilterChip(f, family == f) { family = if (family == f) null else f } }
                    }
                }
                if (capabilities.isNotEmpty()) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item { GxFilterChip("Any capability", capability == null) { capability = null } }
                        items(capabilities) { c ->
                            GxFilterChip(c, capability == c) { capability = if (capability == c) null else c }
                        }
                    }
                }

                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${shown.size} of ${models.size} models",
                        color = Gx.Muted, fontSize = 13.sp, modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { ascending = !ascending }) { Text(if (ascending) "A → Z" else "Z → A") }
                }

                when {
                    models.isEmpty() -> EmptyNote(
                        state.message ?: "No models loaded yet. Go back and tap SCAN MODELS."
                    )
                    shown.isEmpty() -> EmptyNote("No models match your search and filters.")
                    else -> LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(shown, key = { it.name }) { m -> ModelCard(m) { onOpen(m) } }
                        item { Box(Modifier.padding(8.dp)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun GxFilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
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
private fun ModelCard(m: GeminiModel, onClick: () -> Unit) {
    GxCard(Modifier.fillMaxWidth(), onClick = onClick) {
        Text(m.title, color = Gx.Text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Text(m.id, color = Gx.Muted, fontSize = 12.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            GxChip(
                if (m.supportsGeneration) "generation" else "no generation",
                if (m.supportsGeneration) Gx.Ok else Gx.Warn
            )
            m.inputTokenLimit?.let { GxChip("in ${NumberFormat.getIntegerInstance().format(it)}", Gx.Blue) }
            m.outputTokenLimit?.let { GxChip("out ${NumberFormat.getIntegerInstance().format(it)}", Gx.Purple) }
        }
    }
}

@Composable
private fun EmptyNote(text: String) {
    GxCard(Modifier.fillMaxWidth()) { Text(text, color = Gx.Muted, fontSize = 14.sp) }
}
