package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ble.ColorOrder
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CockpitBorder
import com.example.ui.theme.CockpitSurface
import com.example.ui.theme.NeonCyan
import com.example.ui.theme.TextSecondary

/**
 * Integrates the documented ELK / LEDCAR-01 hardware pin-order command (7E 00 08 [01..06] ... EF)
 * used by the original LED LAMP app, paired with an immediate pure-Red check so mismatched strips
 * (e.g. GRB swapping Red/Green while keeping Blue and White identical) can be verified live.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HardwareLedLampConfigCard(
    isConnected: Boolean,
    isBusy: Boolean,
    onApplyHardwareColorOrder: (ColorOrder) -> Unit,
    onRunRgbPrimaryTest: () -> Unit,
) {
    var lastSentOrder by remember { mutableStateOf<ColorOrder?>(null) }

    Surface(
        shape = MaterialTheme.shapes.large,
        color = CockpitSurface,
        border = BorderStroke(
            1.dp,
            if (isConnected) NeonCyan.copy(alpha = 0.5f) else CockpitBorder,
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Build,
                    contentDescription = "Ajustes hardware LED",
                    tint = NeonCyan,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Ajuste Hardware (como LED LAMP)",
                    style = MaterialTheme.typography.titleLarge,
                )
            }

            Text(
                text = "Envía el comando hardware 7E 00 08 a la caja LED para corregir el orden de pines (RGB / GRB / etc.) y pone Rojo Puro al instante para comprobarlo.",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary,
            )

            val hwOrders = listOf(
                ColorOrder.RGB,
                ColorOrder.RBG,
                ColorOrder.GRB,
                ColorOrder.GBR,
                ColorOrder.BRG,
                ColorOrder.BGR,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                hwOrders.forEach { order ->
                    FilterChip(
                        selected = lastSentOrder == order,
                        enabled = isConnected && !isBusy,
                        onClick = {
                            lastSentOrder = order
                            onApplyHardwareColorOrder(order)
                        },
                        label = {
                            Text(
                                text = "HW ${order.label}",
                                fontWeight = FontWeight.SemiBold,
                            )
                        },
                        modifier = Modifier.testTag("hw_order_${order.id}"),
                    )
                }
            }

            OutlinedButton(
                onClick = onRunRgbPrimaryTest,
                enabled = isConnected && !isBusy,
                border = BorderStroke(1.dp, NeonCyan.copy(alpha = 0.75f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("hw_rgb_primary_test_button"),
            ) {
                if (isBusy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = NeonCyan,
                        strokeWidth = 2.dp,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Enviando comando…", color = NeonCyan, fontWeight = FontWeight.SemiBold)
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Palette,
                        contentDescription = "Test Rojo Verde Azul",
                        tint = NeonCyan,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Comprobar Rojo → Verde → Azul puros",
                        color = NeonCyan,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            Text(
                text = "Nota: la animación de bienvenida multicolor (al dar 12V) y el número de píxeles/chip IC de las tiras 7B no tienen comandos públicos documentados; para no desconfigurar los píxeles, no enviamos tramas 7B a ciegas.",
                style = MaterialTheme.typography.bodySmall,
                color = AmberWarn,
            )
        }
    }
}
