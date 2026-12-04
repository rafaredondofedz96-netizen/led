package com.example.ui.components

import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.core.DiagnosticLogger
import com.example.core.DiagnosticStats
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
fun DiagnosticReportDialog(
    stats: DiagnosticStats,
    onBuildReport: () -> String,
    onClearLogs: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val reportText = remember(stats.eventCount, stats.txCount) { onBuildReport() }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CockpitSurface,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.BugReport,
                    contentDescription = null,
                    tint = if (stats.errorCount > 0) AmberWarn else NeonCyan,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Reportador de Fallos BLE")
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Si ves un flash azul o un corte, copia este reporte justo después y pégalo en el chat para ver exactamente qué paquete BLE se envió.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
                Text(
                    text = "TX: ${stats.txCount} • Fallos: ${stats.errorCount} • Eventos: ${stats.eventCount}",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (stats.errorCount > 0) CoralError else SpotifyGreen,
                )
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = CockpitSurfaceElevated,
                    border = BorderStroke(1.dp, CockpitBorder),
                ) {
                    Text(
                        text = reportText,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            lineHeight = 14.sp,
                        ),
                        color = Color(0xFFDCE6F2),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(10.dp),
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    clipboard.setText(AnnotatedString(reportText))
                    Toast.makeText(
                        context,
                        "Reporte copiado al portapapeles. Pégalo aquí.",
                        Toast.LENGTH_LONG,
                    ).show()
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(containerColor = NeonCyan),
                modifier = Modifier.testTag("dialog_copy_report_btn"),
            ) {
                Icon(Icons.Rounded.ContentCopy, contentDescription = null, tint = Color.Black, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Copiar Reporte", color = Color.Black, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onClearLogs) {
                    Text("Limpiar", color = TextSecondary)
                }
                TextButton(
                    onClick = {
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, "SymphonySync Reporte BLE")
                            putExtra(Intent.EXTRA_TEXT, reportText)
                        }
                        runCatching { context.startActivity(Intent.createChooser(send, "Compartir reporte")) }
                    }
                ) {
                    Text("Compartir", color = NeonCyan)
                }
                TextButton(onClick = onDismiss) {
                    Text("Cerrar", color = TextMuted)
                }
            }
        },
    )
}

@Composable
fun DiagnosticReporterCard(
    stats: DiagnosticStats,
    onBuildReport: () -> String,
    onClearLogs: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var showPreview by remember { mutableStateOf(false) }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = CockpitSurface,
        border = BorderStroke(
            1.dp,
            if (stats.errorCount > 0) AmberWarn.copy(alpha = 0.65f) else CockpitBorder,
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Icon(
                        imageVector = Icons.Rounded.BugReport,
                        contentDescription = null,
                        tint = if (stats.errorCount > 0) AmberWarn else NeonCyan,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Reportador de Fallos / Flashes BLE", style = MaterialTheme.typography.titleLarge)
                }
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = (if (stats.errorCount > 0) CoralError else SpotifyGreen).copy(alpha = 0.16f),
                ) {
                    Text(
                        text = "${stats.txCount} TX • ${stats.errorCount} err",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (stats.errorCount > 0) CoralError else SpotifyGreen,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }

            Text(
                text = "Registra paquetes HEX enviados a Tiras/Pies, códigos GATT y eventos de arranque TS10. Si parpadea el azul o no arranca, cópialo y pégalo en el chat.",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary,
            )

            Text(
                text = stats.lastLine,
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = TextMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = {
                        val txt = onBuildReport()
                        clipboard.setText(AnnotatedString(txt))
                        Toast.makeText(context, "Reporte copiado. Pégalo aquí.", Toast.LENGTH_LONG).show()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = NeonCyan),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("copy_diag_report_btn"),
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, tint = Color.Black, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Copiar Reporte", color = Color.Black, fontWeight = FontWeight.Bold)
                }

                OutlinedButton(
                    onClick = {
                        val txt = onBuildReport()
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, "SymphonySync Reporte BLE")
                            putExtra(Intent.EXTRA_TEXT, txt)
                        }
                        runCatching { context.startActivity(Intent.createChooser(send, "Enviar reporte")) }
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("share_diag_report_btn"),
                ) {
                    Icon(Icons.Rounded.Share, contentDescription = "Compartir reporte", tint = NeonCyan, modifier = Modifier.size(16.dp))
                }

                OutlinedButton(
                    onClick = onClearLogs,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("clear_diag_report_btn"),
                ) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Limpiar registro", tint = CoralError, modifier = Modifier.size(16.dp))
                }
            }

            TextButton(
                onClick = { showPreview = !showPreview },
                modifier = Modifier.testTag("toggle_diag_preview_btn"),
            ) {
                Text(
                    text = if (showPreview) "Ocultar últimas tramas" else "Ver últimas tramas en vivo",
                    color = NeonCyan,
                )
            }

            AnimatedVisibility(visible = showPreview) {
                val recent = remember(stats.eventCount, stats.txCount, showPreview) {
                    DiagnosticLogger.getRecentLines(25).joinToString("\n")
                }
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = CockpitSurfaceElevated,
                    border = BorderStroke(1.dp, CockpitBorder),
                ) {
                    Text(
                        text = recent.ifBlank { "(Sin tramas aún)" },
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            lineHeight = 14.sp,
                        ),
                        color = Color(0xFFDCE6F2),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(10.dp),
                    )
                }
            }
        }
    }
}
