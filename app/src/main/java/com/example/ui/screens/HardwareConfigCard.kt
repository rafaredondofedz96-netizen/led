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
import androidx.compose.material3.HorizontalDivider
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
 * Provides zero-phone calibration straight on the head unit:
 * 1) Sends both documented ELK/LEDCAR 0x7E hardware pin-order commands (0x08 + 0x81).
 * 2) Allows independent per-channel software color order for 0x7B (addressable strips)
 *    vs 0x7E (door/footwell RGB) so mismatched channels immediately render identical colors.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HardwareLedLampConfigCard(
    isConnected: Boolean,
    isBusy: Boolean,
    strip7bColorOrder: ColorOrder?,
    footwell7eColorOrder: ColorOrder?,
    onApplyHardwareColorOrder: (ColorOrder) -> Unit,
    onSelectStrip7bColorOrder: (ColorOrder?) -> Unit,
    onSelectFootwell7eColorOrder: (ColorOrder?) -> Unit,
    onRunRgbPrimaryTest: () -> Unit,
) {
    var lastSentOrder by remember { mutableStateOf<ColorOrder?>(null) }
    val allOrders = listOf(
        ColorOrder.RGB,
        ColorOrder.GRB,
        ColorOrder.RBG,
        ColorOrder.BRG,
        ColorOrder.GBR,
        ColorOrder.BGR,
    )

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
                    text = "Igualar Tiras sin Móvil (como LED LAMP)",
                    style = MaterialTheme.typography.titleLarge,
                )
            }

            Text(
                text = "1. Pulsa cada chip hasta que Tiras (7B) y Puertas/Pies (7E) se pongan ambos en ROJO PURO al mismo tiempo.",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary,
            )

            Text(
                text = "Canal Tiras largas (7B):",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(
                    selected = strip7bColorOrder == null,
                    enabled = !isBusy,
                    onClick = { onSelectStrip7bColorOrder(null) },
                    label = { Text("Auto") },
                    modifier = Modifier.testTag("ch7b_order_AUTO"),
                )
                allOrders.forEach { order ->
                    FilterChip(
                        selected = strip7bColorOrder == order,
                        enabled = !isBusy,
                        onClick = { onSelectStrip7bColorOrder(order) },
                        label = { Text(order.label, fontWeight = FontWeight.SemiBold) },
                        modifier = Modifier.testTag("ch7b_order_${order.id}"),
                    )
                }
            }

            Text(
                text = "Canal Puertas / Reposapiés (7E):",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(
                    selected = footwell7eColorOrder == null,
                    enabled = !isBusy,
                    onClick = { onSelectFootwell7eColorOrder(null) },
                    label = { Text("Auto") },
                    modifier = Modifier.testTag("ch7e_order_AUTO"),
                )
                allOrders.forEach { order ->
                    FilterChip(
                        selected = footwell7eColorOrder == order,
                        enabled = !isBusy,
                        onClick = { onSelectFootwell7eColorOrder(order) },
                        label = { Text(order.label, fontWeight = FontWeight.SemiBold) },
                        modifier = Modifier.testTag("ch7e_order_${order.id}"),
                    )
                }
            }

            HorizontalDivider(color = CockpitBorder)

            Text(
                text = "2. Orden hardware directo a la caja (7E 00 08 + 7E 00 81):",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                allOrders.forEach { order ->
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
                text = "Nota: la intro multicolor de bienvenida (al dar 12V) va guardada en el firmware de cada caja y no existe trama pública segura para cambiarla sin ver lo que envía LED LAMP.",
                style = MaterialTheme.typography.bodySmall,
                color = AmberWarn,
            )
        }
    }
}
