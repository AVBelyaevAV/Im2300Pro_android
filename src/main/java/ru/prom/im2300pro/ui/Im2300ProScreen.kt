package ru.prom.im2300pro.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.prom.im2300pro.protocol.ArchiveRow
import ru.prom.im2300pro.protocol.DevicePassport
import ru.prom.im2300pro.protocol.ImArchiveType
import java.time.format.DateTimeFormatter

@Composable
internal fun LiveMonitorGrid(
    passport: DevicePassport?,
    liveValues: Map<String, Float>,
    onRefresh: () -> Unit
) {
    if (passport == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Подключитесь к прибору ИМ2300 или выберите узел из офлайн-базы", color = Color.Gray)
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "Мгновенные значения (${passport.channels.size} кан.)",
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onRefresh) {
                Icon(Icons.Default.Refresh, contentDescription = null)
                Spacer(Modifier.width(4.dp))
                Text("Обновить")
            }
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            items(passport.channels) { ch ->
                val value = liveValues[ch.symbol]
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color.White),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(ch.symbol, fontWeight = FontWeight.Bold, color = Color(0xFF1B4965))
                        Text(ch.description, fontSize = 11.sp, color = Color.Gray, maxLines = 1)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = if (value != null) String.format("%.3f %s", value, ch.unit) else "—",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ArchiveDataTable(
    passport: DevicePassport?,
    rows: List<ArchiveRow>,
    selectedArchive: ImArchiveType,
    depthInput: String,
    isBusy: Boolean,
    onSelectArchive: (ImArchiveType) -> Unit,
    onDepthChange: (String) -> Unit,
    onStartRead: () -> Unit
) {
    val hScroll = rememberScrollState()
    val dtFormatter = remember { DateTimeFormatter.ofPattern("dd.MM.yy HH:mm") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf(ImArchiveType.HOURLY, ImArchiveType.DAILY, ImArchiveType.MONTHLY).forEach { type ->
                FilterChip(
                    selected = selectedArchive == type,
                    onClick = { onSelectArchive(type) },
                    label = { Text(type.title, fontSize = 12.sp) }
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = depthInput,
                onValueChange = onDepthChange,
                label = { Text("Глубина (записей)") },
                modifier = Modifier.weight(1f),
                singleLine = true
            )
            Button(
                onClick = onStartRead,
                enabled = passport != null && !isBusy,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0077B6))
            ) {
                Icon(Icons.Default.Download, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Считать")
            }
        }

        if (passport != null && rows.isNotEmpty()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color.White),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                Column(modifier = Modifier.horizontalScroll(hScroll)) {
                    Row(
                        modifier = Modifier
                            .background(Color(0xFFE0E7EF))
                            .padding(8.dp)
                    ) {
                        Text(
                            text = "Дата / Время",
                            modifier = Modifier.width(120.dp),
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )
                        passport.channels.forEach { ch ->
                            Text(
                                text = "${ch.symbol}\n(${ch.unit})",
                                modifier = Modifier.width(95.dp),
                                fontWeight = FontWeight.Bold,
                                fontSize = 11.sp
                            )
                        }
                    }

                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(rows) { row ->
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = row.timestamp.format(dtFormatter),
                                    modifier = Modifier.width(120.dp),
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                                passport.channels.forEach { ch ->
                                    val v = row.values[ch.symbol]
                                    Text(
                                        text = if (v != null) String.format("%.3f", v) else "-",
                                        modifier = Modifier.width(95.dp),
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                            }
                            HorizontalDivider(thickness = 0.5.dp)
                        }
                    }
                }
            }
        } else {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Нет загруженных записей. Нажмите «Считать»", color = Color.Gray)
            }
        }
    }
}

@Composable
internal fun EventsLogList(rows: List<ArchiveRow>) {
    val dtFormatter = remember { DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss") }
    if (rows.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Журнал нештатных ситуаций пуст", color = Color.Gray)
        }
        return
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        items(rows) { row ->
            Card(
                colors = CardDefaults.cardColors(containerColor = Color.White),
                shape = RoundedCornerShape(10.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFD90429))
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(
                            text = row.eventText ?: "Системное событие",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp
                        )
                        Text(
                            text = row.timestamp.format(dtFormatter),
                            fontSize = 12.sp,
                            color = Color.Gray
                        )
                    }
                }
            }
        }
    }
}