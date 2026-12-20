package ru.prom.im2300pro.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CompareArrows
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.prom.im2300pro.data.ChannelComparisonResult
import ru.prom.im2300pro.data.local.DeviceWithFacility
import java.util.Locale
import kotlin.math.abs

@Composable
internal fun OfflineAndCompareTab(
    savedDevices: List<DeviceWithFacility>,
    comparisonResults: List<ChannelComparisonResult>,
    onSelectOfflineDevice: (DeviceWithFacility) -> Unit,
    onRunComparison: (serialA: String, serialB: String) -> Unit
) {
    var selectedA by remember { mutableStateOf<DeviceWithFacility?>(null) }
    var selectedB by remember { mutableStateOf<DeviceWithFacility?>(null) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Text(
                text = "Сохраненные узлы учета (Офлайн-база)",
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                color = Color(0xFF0D1B2A)
            )
        }

        if (savedDevices.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("Офлайн-база пуста. Выполните первый опрос прибора", color = Color.Gray)
                }
            }
        }

        items(savedDevices) { item ->
            Card(
                onClick = { onSelectOfflineDevice(item) },
                colors = CardDefaults.cardColors(containerColor = Color.White),
                shape = RoundedCornerShape(10.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Storage, contentDescription = null, tint = Color(0xFF1B4965))
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.facility?.name ?: "Объект не назначен",
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                        Text(
                            text = "${item.device.modelCode} • Зав. № ${item.device.serialNumber}",
                            fontSize = 12.sp,
                            color = Color.Gray
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        FilterChip(
                            selected = selectedA?.device?.serialNumber == item.device.serialNumber,
                            onClick = { selectedA = item },
                            label = { Text("База A", fontSize = 11.sp) }
                        )
                        FilterChip(
                            selected = selectedB?.device?.serialNumber == item.device.serialNumber,
                            onClick = { selectedB = item },
                            label = { Text("Сравн. B", fontSize = 11.sp) }
                        )
                    }
                }
            }
        }

        if (selectedA != null && selectedB != null) {
            item {
                Button(
                    onClick = {
                        onRunComparison(selectedA!!.device.serialNumber, selectedB!!.device.serialNumber)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0077B6))
                ) {
                    Icon(Icons.Default.CompareArrows, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Сравнить №${selectedA!!.device.serialNumber} и №${selectedB!!.device.serialNumber}")
                }
            }
        }

        if (comparisonResults.isNotEmpty()) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFFE0E7EF))
                                .padding(6.dp)
                        ) {
                            Text("Канал", Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            Text("Узел A", Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            Text("Узел B", Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            Text("Δ (%)", Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                        comparisonResults.forEach { res ->
                            val isAlert = abs(res.deltaPercent) > 5.0
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 6.dp, horizontal = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${res.symbol} (${res.unit})",
                                    modifier = Modifier.weight(1f),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = String.format(Locale.US, "%.2f", res.valueA),
                                    modifier = Modifier.weight(1f),
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                                Text(
                                    text = String.format(Locale.US, "%.2f", res.valueB),
                                    modifier = Modifier.weight(1f),
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                                Text(
                                    text = String.format(Locale.US, "%+.1f%%", res.deltaPercent),
                                    modifier = Modifier.weight(1f),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isAlert) Color(0xFFD90429) else Color(0xFF2B9348)
                                )
                            }
                            HorizontalDivider(thickness = 0.5.dp)
                        }
                    }
                }
            }
        }
    }
}
