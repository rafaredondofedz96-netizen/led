package com.example.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BrightnessHigh
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.R
import com.example.core.SyncEngine
import com.example.data.CoverSyncStyle
import com.example.data.PulseWaveform
import com.example.ui.AppTab
import com.example.ui.MainUiState
import com.example.ui.components.CockpitStatusPill
import com.example.ui.components.DiagnosticReportDialog
import com.example.ui.components.QuickColorSwatches
import com.example.ui.components.SymphonyLedStripBar
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CockpitBorder
import com.example.ui.theme.CockpitSurface
import com.example.ui.theme.CockpitSurfaceElevated
import com.example.ui.theme.CoralError
import com.example.ui.theme.NeonCyan
import com.example.ui.theme.SpotifyGreen
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextSecondary

@Composable
fun LiveCockpitScreen(
    state: MainUiState,
    isWidescreen: Boolean,
    onTogglePower: (Boolean) -> Unit,
    onToggleSync: (Boolean) -> Unit,
    onSelectSyncStyle: (CoverSyncStyle) -> Unit,
    onSelectColorSlot: (Int) -> Unit,
    onSelectPulseWaveform: (PulseWaveform) -> Unit,
    onToggleSyncBeatToMusic: (Boolean) -> Unit,
    onToggleBeatHalfTime: (Boolean) -> Unit,
    onSelectFlowThreeColors: (Boolean) -> Unit,
    onFlowPulseDepthChange: (Int) -> Unit,
    onColorSmoothingChange: (Int) -> Unit,
    onBrightnessChange: (Int) -> Unit,
    onTransitionSpeedChange: (Int) -> Unit,
    onPulseMinChange: (Int) -> Unit,
    onManualColor: (Int) -> Unit,
    onBuildDiagnosticReport: () -> String,
    onClearDiagnosticLogs: () -> Unit,
    onNavigateTab: (AppTab) -> Unit,
) {
    val liveAccentColor = Color(state.playback.liveLedArgb)
    val liveColor by animateColorAsState(
        targetValue = liveAccentColor,
        animationSpec = tween(160),
        label = "live_led_color",
    )
    var showDiagnosticDialog by remember { mutableStateOf(false) }

    if (showDiagnosticDialog) {
        DiagnosticReportDialog(
            stats = state.diagnosticStats,
            onBuildReport = onBuildDiagnosticReport,
            onClearLogs = onClearDiagnosticLogs,
            onDismiss = { showDiagnosticDialog = false },
        )
    }

    if (isWidescreen) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            HeroSpotifyStage(
                state = state,
                liveColor = liveColor,
                onSelectColorSlot = onSelectColorSlot,
                onOpenDiagnostics = { showDiagnosticDialog = true },
                onNavigateTab = onNavigateTab,
                modifier = Modifier
                    .weight(1.1f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
            )
            ControlConsoleColumn(
                state = state,
                liveColor = liveAccentColor,
                onTogglePower = onTogglePower,
                onToggleSync = onToggleSync,
                onSelectSyncStyle = onSelectSyncStyle,
                onSelectPulseWaveform = onSelectPulseWaveform,
                onToggleSyncBeatToMusic = onToggleSyncBeatToMusic,
                onToggleBeatHalfTime = onToggleBeatHalfTime,
                onSelectFlowThreeColors = onSelectFlowThreeColors,
                onFlowPulseDepthChange = onFlowPulseDepthChange,
                onColorSmoothingChange = onColorSmoothingChange,
                onBrightnessChange = onBrightnessChange,
                onTransitionSpeedChange = onTransitionSpeedChange,
                onPulseMinChange = onPulseMinChange,
                onManualColor = onManualColor,
                onNavigateTab = onNavigateTab,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
            )
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            HeroSpotifyStage(
                state = state,
                liveColor = liveColor,
                onSelectColorSlot = onSelectColorSlot,
                onOpenDiagnostics = { showDiagnosticDialog = true },
                onNavigateTab = onNavigateTab,
            )
            ControlConsoleColumn(
                state = state,
                liveColor = liveAccentColor,
                onTogglePower = onTogglePower,
                onToggleSync = onToggleSync,
                onSelectSyncStyle = onSelectSyncStyle,
                onSelectPulseWaveform = onSelectPulseWaveform,
                onToggleSyncBeatToMusic = onToggleSyncBeatToMusic,
                onToggleBeatHalfTime = onToggleBeatHalfTime,
                onSelectFlowThreeColors = onSelectFlowThreeColors,
                onFlowPulseDepthChange = onFlowPulseDepthChange,
                onColorSmoothingChange = onColorSmoothingChange,
                onBrightnessChange = onBrightnessChange,
                onTransitionSpeedChange = onTransitionSpeedChange,
                onPulseMinChange = onPulseMinChange,
                onManualColor = onManualColor,
                onNavigateTab = onNavigateTab,
            )
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@Composable
private fun HeroSpotifyStage(
    state: MainUiState,
    liveColor: Color,
    onSelectColorSlot: (Int) -> Unit,
    onOpenDiagnostics: () -> Unit,
    onNavigateTab: (AppTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val track = state.playback.track
    val palette = state.playback.palette
    val activeSlot = state.playback.activePaletteSlot

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .drawBehind {
                if (state.prefs.powerOn) {
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(liveColor.copy(alpha = 0.24f), Color.Transparent),
                            radius = size.maxDimension * 0.72f,
                        )
                    )
                }
            },
        shape = MaterialTheme.shapes.large,
        color = CockpitSurface.copy(alpha = 0.92f),
        border = BorderStroke(1.dp, liveColor.copy(alpha = 0.38f)),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CockpitStatusPill(
                    label = when {
                        state.ble.isConnected ->
                            "${state.ble.connectedName ?: "LED"} • ${state.ble.lastWriteLatencyMs}ms"
                        state.ble.status.name == "CONNECTING" || state.ble.status.name == "DISCOVERING" ->
                            stringResource(R.string.ble_connecting)
                        else -> stringResource(R.string.ble_disconnected)
                    },
                    dotColor = if (state.ble.isConnected) SpotifyGreen else AmberWarn,
                    onClick = { onNavigateTab(AppTab.BLUETOOTH) },
                    modifier = Modifier.testTag("status_ble_pill"),
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    IconButton(
                        onClick = onOpenDiagnostics,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("open_diag_dialog_btn"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.BugReport,
                            contentDescription = "Abrir reportador de fallos",
                            tint = if (state.diagnosticStats.errorCount > 0) AmberWarn else NeonCyan,
                        )
                    }

                    val hexString = String.format("#%06X", 0xFFFFFF and state.playback.liveLedArgb)
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = liveColor.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, liveColor.copy(alpha = 0.55f)),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(liveColor)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = hexString,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }

            val displayBrightness = if (state.prefs.syncEnabled || state.prefs.coverSyncStyle != CoverSyncStyle.FIJO) {
                state.playback.liveBrightnessPercent
            } else {
                state.prefs.brightness
            }
            SymphonyLedStripBar(
                primaryColor = if (state.prefs.syncEnabled) liveColor else Color(state.prefs.manualColorArgb),
                secondaryColor = if (state.prefs.syncEnabled) Color(palette.secondaryArgb) else Color(state.prefs.manualColorArgb),
                isPowerOn = state.prefs.powerOn,
                brightness = displayBrightness,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(116.dp)
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(18.dp))
                        .background(CockpitSurfaceElevated)
                        .border(1.5.dp, liveColor.copy(alpha = 0.6f), RoundedCornerShape(18.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (!track?.coverLargeUrl.isNullOrBlank()) {
                        AsyncImage(
                            model = track.coverLargeUrl,
                            contentDescription = "Portada del álbum ${track.albumName}",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.MusicNote,
                            contentDescription = "Sin portada activa",
                            tint = liveColor,
                            modifier = Modifier.size(46.dp),
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = track?.title ?: stringResource(R.string.no_track_playing),
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = track?.artist ?: (state.playback.spotifyStatusMessage
                            ?: stringResource(R.string.no_track_subtitle)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val detectedBpm = state.playback.detectedBpm
                    if (track != null && detectedBpm != null) {
                        val bpmText = "${kotlin.math.round(detectedBpm).toInt()} BPM • ${state.playback.beatSourceLabel ?: "Ritmo canción"}"
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = liveColor.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, liveColor.copy(alpha = 0.45f)),
                        ) {
                            Text(
                                text = bpmText,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }
                    if (track != null && track.durationMs > 0) {
                        val frac = (track.progressMs.toFloat() / track.durationMs.toFloat()).coerceIn(0f, 1f)
                        LinearProgressIndicator(
                            progress = { frac },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(5.dp)
                                .clip(RoundedCornerShape(999.dp)),
                            color = liveColor,
                            trackColor = CockpitSurfaceElevated,
                        )
                    }
                }
            }

            // Selectable 3 Detected Neon Cover Colors (saved per song)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = if (track != null) {
                        "Elige el color de la canción (se guarda automáticamente para este tema):"
                    } else {
                        "Colores neón detectados (toca uno para fijarlo):"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SelectablePaletteChip(
                        label = "Principal",
                        color = Color(palette.primaryArgb),
                        selected = activeSlot == 0,
                        onClick = { onSelectColorSlot(0) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("palette_slot_0"),
                    )
                    SelectablePaletteChip(
                        label = "Secundario",
                        color = Color(palette.secondaryArgb),
                        selected = activeSlot == 1,
                        onClick = { onSelectColorSlot(1) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("palette_slot_1"),
                    )
                    SelectablePaletteChip(
                        label = "Acento",
                        color = Color(palette.accentArgb),
                        selected = activeSlot == 2,
                        onClick = { onSelectColorSlot(2) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("palette_slot_2"),
                    )
                }
            }

            if (!state.prefs.isSpotifyLoggedIn || !state.ble.isConnected) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (!state.prefs.isSpotifyLoggedIn) {
                        Button(
                            onClick = { onNavigateTab(AppTab.ACCOUNT) },
                            colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("shortcut_spotify_setup"),
                        ) {
                            Text("Conectar Spotify", color = Color.Black, fontWeight = FontWeight.Bold)
                        }
                    }
                    if (!state.ble.isConnected) {
                        OutlinedButton(
                            onClick = { onNavigateTab(AppTab.BLUETOOTH) },
                            border = BorderStroke(1.dp, NeonCyan),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("shortcut_ble_setup"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Bluetooth,
                                contentDescription = null,
                                tint = NeonCyan,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Conectar LED", color = NeonCyan)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectablePaletteChip(
    label: String,
    color: Color,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .clickable(onClick = onClick),
        shape = MaterialTheme.shapes.small,
        color = if (selected) color.copy(alpha = 0.20f) else CockpitSurfaceElevated,
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) color else CockpitBorder),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(16.dp)
                    .clip(CircleShape)
                    .background(color)
                    .border(1.dp, Color.White.copy(alpha = 0.45f), CircleShape)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                color = if (selected) MaterialTheme.colorScheme.onSurface else TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (selected) {
                Spacer(modifier = Modifier.width(3.dp))
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = "Color activo",
                    tint = color,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ControlConsoleColumn(
    state: MainUiState,
    liveColor: Color,
    onTogglePower: (Boolean) -> Unit,
    onToggleSync: (Boolean) -> Unit,
    onSelectSyncStyle: (CoverSyncStyle) -> Unit,
    onSelectPulseWaveform: (PulseWaveform) -> Unit,
    onToggleSyncBeatToMusic: (Boolean) -> Unit,
    onToggleBeatHalfTime: (Boolean) -> Unit,
    onSelectFlowThreeColors: (Boolean) -> Unit,
    onFlowPulseDepthChange: (Int) -> Unit,
    onColorSmoothingChange: (Int) -> Unit,
    onBrightnessChange: (Int) -> Unit,
    onTransitionSpeedChange: (Int) -> Unit,
    onPulseMinChange: (Int) -> Unit,
    onManualColor: (Int) -> Unit,
    onNavigateTab: (AppTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .height(68.dp)
                    .testTag("power_toggle_card")
                    .clickable { onTogglePower(!state.prefs.powerOn) },
                shape = MaterialTheme.shapes.medium,
                color = if (state.prefs.powerOn) liveColor.copy(alpha = 0.18f) else CockpitSurface,
                border = BorderStroke(1.5.dp, if (state.prefs.powerOn) liveColor else CockpitBorder),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PowerSettingsNew,
                        contentDescription = "Encender o apagar LEDs",
                        tint = if (state.prefs.powerOn) liveColor else CoralError,
                        modifier = Modifier.size(26.dp),
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = if (state.prefs.powerOn) stringResource(R.string.power_on)
                            else stringResource(R.string.power_off),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Tira Symphony",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextMuted,
                        )
                    }
                }
            }

            Surface(
                modifier = Modifier
                    .weight(1f)
                    .height(68.dp)
                    .testTag("sync_toggle_card")
                    .clickable {
                        if (!state.prefs.isSpotifyLoggedIn) onNavigateTab(AppTab.ACCOUNT)
                        else onToggleSync(!state.prefs.syncEnabled)
                    },
                shape = MaterialTheme.shapes.medium,
                color = if (state.prefs.syncEnabled) SpotifyGreen.copy(alpha = 0.16f) else CockpitSurface,
                border = BorderStroke(1.5.dp, if (state.prefs.syncEnabled) SpotifyGreen else CockpitBorder),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.Sync,
                            contentDescription = "Sincronizar con portada Spotify",
                            tint = if (state.prefs.syncEnabled) SpotifyGreen else TextSecondary,
                            modifier = Modifier.size(24.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Text(
                                text = if (state.prefs.syncEnabled) "Sync Vivo" else "Manual",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "Portada Spotify",
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextMuted,
                            )
                        }
                    }
                    Switch(
                        checked = state.prefs.syncEnabled,
                        onCheckedChange = {
                            if (!state.prefs.isSpotifyLoggedIn) onNavigateTab(AppTab.ACCOUNT)
                            else onToggleSync(it)
                        },
                        colors = SwitchDefaults.colors(checkedThumbColor = SpotifyGreen),
                    )
                }
            }
        }

        // Focused Effect & Tuning Card
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = CockpitSurface,
            border = BorderStroke(1.dp, CockpitBorder),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = liveColor,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Modo y Ajustes de Efecto", style = MaterialTheme.typography.titleMedium)
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CoverSyncStyle.entries.forEach { style ->
                        FilterChip(
                            selected = state.prefs.coverSyncStyle == style,
                            onClick = { onSelectSyncStyle(style) },
                            label = { Text(style.label) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = liveColor.copy(alpha = 0.22f),
                                selectedLabelColor = MaterialTheme.colorScheme.onSurface,
                            ),
                            modifier = Modifier.testTag("sync_style_${style.id}"),
                        )
                    }
                }
                Text(
                    text = "${state.prefs.coverSyncStyle.description}. Efecto fijado para todas las canciones y al encender la radio.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )

                if (state.prefs.coverSyncStyle == CoverSyncStyle.LATIDO) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = CockpitSurfaceElevated,
                        border = BorderStroke(
                            1.dp,
                            if (state.prefs.syncBeatToMusic) liveColor.copy(alpha = 0.55f) else CockpitBorder,
                        ),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(
                                        text = "Sincronizar con la música (BPM)",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    val subText = when {
                                        !state.prefs.syncBeatToMusic ->
                                            "Ritmo libre usando la velocidad inferior (sin micrófono)"
                                        state.playback.track?.isPlaying == true && state.playback.detectedBpm != null ->
                                            "Latido exacto a ${kotlin.math.round(state.playback.detectedBpm).toInt()} BPM (${state.playback.beatSourceLabel ?: "Canción"})"
                                        state.playback.track != null ->
                                            "Leyendo ritmo de la canción sin usar micrófono…"
                                        else ->
                                            "Cuando suene Spotify latirá al compás sin usar micrófono"
                                    }
                                    Text(
                                        text = subText,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = TextSecondary,
                                    )
                                }
                                Switch(
                                    checked = state.prefs.syncBeatToMusic,
                                    onCheckedChange = onToggleSyncBeatToMusic,
                                    colors = SwitchDefaults.colors(checkedThumbColor = liveColor),
                                    modifier = Modifier.testTag("sync_beat_music_switch"),
                                )
                            }

                            if (state.prefs.syncBeatToMusic) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(
                                        selected = !state.prefs.beatHalfTime,
                                        onClick = { onToggleBeatHalfTime(false) },
                                        label = { Text("1x Cada Pulso", style = MaterialTheme.typography.labelSmall) },
                                        modifier = Modifier.testTag("beat_cadence_1x"),
                                    )
                                    FilterChip(
                                        selected = state.prefs.beatHalfTime,
                                        onClick = { onToggleBeatHalfTime(true) },
                                        label = { Text("½x Suave (2 Pulsos)", style = MaterialTheme.typography.labelSmall) },
                                        modifier = Modifier.testTag("beat_cadence_half"),
                                    )
                                }
                            }
                        }
                    }

                    Text("Curva del Latido:", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PulseWaveform.entries.forEach { wf ->
                            FilterChip(
                                selected = state.prefs.pulseWaveform == wf,
                                onClick = { onSelectPulseWaveform(wf) },
                                label = { Text(wf.label, style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier.testTag("pulse_waveform_${wf.id}"),
                            )
                        }
                    }

                    EffectSliderRow(
                        label = if (state.prefs.syncBeatToMusic) "Velocidad del Latido (sin canción)" else "Velocidad del Latido",
                        valueLabel = when {
                            state.prefs.transitionSpeed <= 30 -> "Lento (${state.prefs.transitionSpeed}%)"
                            state.prefs.transitionSpeed <= 70 -> "Medio (${state.prefs.transitionSpeed}%)"
                            else -> "Rápido (${state.prefs.transitionSpeed}%)"
                        },
                        value = state.prefs.transitionSpeed.toFloat(),
                        range = 5f..100f,
                        accent = liveColor,
                        onValueChange = { onTransitionSpeedChange(it.toInt()) },
                        testTag = "live_transition_slider",
                    )

                    EffectSliderRow(
                        label = "Intensidad Mínima (Bajada)",
                        valueLabel = "${state.prefs.pulseMinBrightness}%",
                        value = state.prefs.pulseMinBrightness.toFloat(),
                        range = 0f..75f,
                        accent = liveColor,
                        onValueChange = { onPulseMinChange(it.toInt()) },
                        testTag = "live_pulse_min_slider",
                    )
                }

                if (state.prefs.coverSyncStyle == CoverSyncStyle.FLUJO_SUAVE) {
                    Text("Colores en Flujo:", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = !state.prefs.flowThreeColors,
                            onClick = { onSelectFlowThreeColors(false) },
                            label = { Text("2 Colores (P ↔ S)", style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.testTag("flow_two_colors_chip"),
                        )
                        FilterChip(
                            selected = state.prefs.flowThreeColors,
                            onClick = { onSelectFlowThreeColors(true) },
                            label = { Text("3 Colores (P ↔ S ↔ A)", style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.testTag("flow_three_colors_chip"),
                        )
                    }

                    EffectSliderRow(
                        label = "Velocidad del Flujo",
                        valueLabel = "${state.prefs.transitionSpeed}%",
                        value = state.prefs.transitionSpeed.toFloat(),
                        range = 5f..100f,
                        accent = liveColor,
                        onValueChange = { onTransitionSpeedChange(it.toInt()) },
                        testTag = "live_transition_slider",
                    )

                    EffectSliderRow(
                        label = "Respiración en Flujo",
                        valueLabel = if (state.prefs.flowPulseDepth == 0) "Brillo fijo" else "${state.prefs.flowPulseDepth}%",
                        value = state.prefs.flowPulseDepth.toFloat(),
                        range = 0f..65f,
                        accent = liveColor,
                        onValueChange = { onFlowPulseDepthChange(it.toInt()) },
                        testTag = "flow_pulse_depth_slider",
                    )
                }

                EffectSliderRow(
                    label = "Suavidad al Cambiar Color / Canción",
                    valueLabel = run {
                        val secs = SyncEngine.computeTransitionDurationMs(state.prefs.colorSmoothingSpeed) / 1000f
                        val fmt = String.format(java.util.Locale.US, "%.1fs", secs)
                        when {
                            state.prefs.colorSmoothingSpeed <= 30 -> "Seda · $fmt"
                            state.prefs.colorSmoothingSpeed <= 65 -> "Suave · $fmt"
                            else -> "Rápido · $fmt"
                        }
                    },
                    value = state.prefs.colorSmoothingSpeed.toFloat(),
                    range = 5f..100f,
                    accent = liveColor,
                    onValueChange = { onColorSmoothingChange(it.toInt()) },
                    testTag = "color_smoothing_slider",
                )
            }
        }

        // Brightness Card
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = CockpitSurface,
            border = BorderStroke(1.dp, CockpitBorder),
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.BrightnessHigh, contentDescription = null, tint = liveColor, modifier = Modifier.size(20.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Brillo Máximo Interior", style = MaterialTheme.typography.titleMedium)
                    }
                    Text("${state.prefs.brightness}%", style = MaterialTheme.typography.labelLarge, color = liveColor)
                }
                Slider(
                    value = state.prefs.brightness.toFloat(),
                    onValueChange = { onBrightnessChange(it.toInt()) },
                    valueRange = 10f..100f,
                    colors = SliderDefaults.colors(thumbColor = liveColor, activeTrackColor = liveColor),
                    modifier = Modifier.testTag("live_brightness_slider"),
                )
            }
        }

        // Quick Neon Direct Colors
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = CockpitSurface,
            border = BorderStroke(1.dp, CockpitBorder),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Colores Neón Directos (Desactiva Sync)",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary,
                )
                QuickColorSwatches(
                    activeArgb = if (state.prefs.syncEnabled) 0 else state.prefs.manualColorArgb,
                    onSelectColor = onManualColor,
                )
            }
        }
    }
}

@Composable
private fun EffectSliderRow(
    label: String,
    valueLabel: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    accent: Color,
    onValueChange: (Float) -> Unit,
    testTag: String,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(valueLabel, style = MaterialTheme.typography.labelMedium, color = accent)
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = range,
            colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent),
            modifier = Modifier.testTag(testTag),
        )
    }
}
