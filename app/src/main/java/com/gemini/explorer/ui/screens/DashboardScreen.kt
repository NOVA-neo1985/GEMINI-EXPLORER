package com.gemini.explorer.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gemini.explorer.data.ProbeStatus
import com.gemini.explorer.ui.ConnectionStatus
import com.gemini.explorer.ui.UiState
import com.gemini.explorer.ui.components.GradientButton
import com.gemini.explorer.ui.components.GxCard
import com.gemini.explorer.ui.components.OutlineButton
import com.gemini.explorer.ui.components.SectionLabel
import com.gemini.explorer.ui.theme.Gx
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun DashboardScreen(
    state: UiState,
    onScan: () -> Unit,
    onSettings: () -> Unit,
    onBrowse: () -> Unit,
    onScout: () -> Unit,
    onLab: () -> Unit
) {
    Box(
        Modifier.fillMaxSize().background(Gx.Background).safeDrawingPadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            Modifier
                .widthIn(max = 640.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Header()

            StatusCard(state)

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                GxCard(Modifier.weight(1f)) {
                    SectionLabel("AVAILABLE MODELS")
                    Text(
                        state.modelCount?.toString() ?: "—",
                        color = Gx.Text, fontSize = 32.sp, fontWeight = FontWeight.Bold
                    )
                }
                GxCard(Modifier.weight(1f)) {
                    SectionLabel("LAST SUCCESSFUL SCAN")
                    Text(
                        formatTime(state.lastScanMs),
                        color = Gx.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold
                    )
                }
            }

            ScoutCard(state, onScout)
            LabCard(state, onLab)

            if (state.scanning) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = Gx.Purple,
                    trackColor = Gx.CardBorder
                )
            }

            GradientButton(
                text = if (state.scanning) "SCANNING…" else "SCAN MODELS",
                onClick = onScan,
                enabled = state.hasKey && !state.scanning,
                modifier = Modifier.fillMaxWidth()
            )
            OutlineButton(
                text = "BROWSE MODELS",
                onClick = onBrowse,
                enabled = state.models.isNotEmpty(),
                modifier = Modifier.fillMaxWidth()
            )
            OutlineButton(
                text = "API SETTINGS",
                onClick = onSettings,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun ScoutCard(state: UiState, onScout: () -> Unit) {
    val scout = state.scout
    val ok = scout.results.count { it.status == ProbeStatus.OK }
    GxCard(Modifier.fillMaxWidth(), onClick = onScout) {
        SectionLabel("SCOUT · MODEL TESTER")
        Text(
            when {
                scout.running -> "Testing ${scout.done} of ${scout.total}…"
                scout.finished -> "$ok of ${scout.total} models responded. Tap to view."
                else -> "Tap to test which models actually respond."
            },
            color = Gx.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun LabCard(state: UiState, onLab: () -> Unit) {
    val lab = state.lab
    GxCard(Modifier.fillMaxWidth(), onClick = onLab) {
        SectionLabel("LAB · SPECIALIST TESTERS")
        Text(
            when {
                lab.running -> "Running ${lab.test?.label ?: ""} test…"
                lab.outcome != null -> "Last: ${lab.test?.label ?: ""} ${if (lab.outcome.passed) "passed" else "failed"}. Tap to open."
                else -> "Live, duplex, embedding, tools, audio and video tests. Tap to open."
            },
            color = Gx.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun Header() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(
            Modifier.size(56.dp).clip(RoundedCornerShape(18.dp)).background(Gx.Accent),
            contentAlignment = Alignment.Center
        ) {
            Text("G", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Black)
        }
        Column {
            Text(
                "GEMINI EXPLORER",
                color = Gx.Text, fontSize = 24.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp
            )
            Text("Inspect the models your key can access", color = Gx.Muted, fontSize = 13.sp)
        }
    }
}

@Composable
private fun StatusCard(state: UiState) {
    val (label, color) = when (state.connection) {
        ConnectionStatus.NO_KEY -> "No API key" to Gx.Muted
        ConnectionStatus.CHECKING -> "Checking connection…" to Gx.Warn
        ConnectionStatus.CONNECTED -> "Connected" to Gx.Ok
        ConnectionStatus.ERROR -> "Connection problem" to Gx.Error
    }
    val dot by animateColorAsState(color, label = "statusDot")
    GxCard(Modifier.fillMaxWidth()) {
        SectionLabel("API CONNECTION")
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(12.dp).clip(CircleShape).background(dot))
            Text(label, color = Gx.Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        }
        state.message?.let {
            Spacer(Modifier.height(4.dp))
            Text(it, color = if (state.connection == ConnectionStatus.ERROR) Gx.Error else Gx.Muted, fontSize = 13.sp)
        }
    }
}

private fun formatTime(ms: Long?): String =
    if (ms == null) "Never"
    else SimpleDateFormat("MMM d, yyyy · HH:mm", Locale.getDefault()).format(Date(ms))