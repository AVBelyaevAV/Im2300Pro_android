package ru.prom.im2300pro

import android.Manifest
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Business
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.moxa.mxuportapi.MxUPortService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import ru.prom.im2300pro.export.ReportExporter
import ru.prom.im2300pro.protocol.ByteOrderMode
import ru.prom.im2300pro.protocol.ImArchiveType
import ru.prom.im2300pro.protocol.ProtocolLogger
import ru.prom.im2300pro.transport.MoxaFirmwareLoader
import ru.prom.im2300pro.transport.MoxaSerialInterface
import ru.prom.im2300pro.ui.ArchiveDataTable
import ru.prom.im2300pro.ui.EventsLogList
import ru.prom.im2300pro.ui.Im2300ViewModel
import ru.prom.im2300pro.ui.LiveMonitorGrid
import ru.prom.im2300pro.ui.OfflineAndCompareTab

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            prewarmMoxaFirmwareOnly()
        }

        setContent {
            MaterialTheme(
                colorScheme = lightColorScheme(
                    primary = Color(0xFF0D1B2A),
                    secondary = Color(0xFF1B4965),
                    tertiary = Color(0xFF0077B6)
                )
            ) {
                Im2300MainHost()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            prewarmMoxaFirmwareOnly()
        }
    }

    private fun prewarmMoxaFirmwareOnly() {
        lifecycleScope.launch(Dispatchers.IO) {
            val usbManager = getSystemService(Context.USB_SERVICE) as UsbManager
            val ports = MxUPortService.getPortInfoList(usbManager) ?: return@launch
            val dev = ports.firstOrNull()?.usbDevice ?: return@launch
            if (MoxaFirmwareLoader.isColdBootloader(dev) && usbManager.hasPermission(dev)) {
                MoxaFirmwareLoader.downloadFirmwareDirect(usbManager, dev)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Im2300MainHost(vm: Im2300ViewModel = viewModel()) {
    val state by vm.uiState.collectAsState()
    val context = LocalContext.current

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_SCAN
                )
            )
        }
    }

    var connectionMode by remember { mutableIntStateOf(2) }

    var hostInput by remember { mutableStateOf("192.168.4.1") }
    var portInput by remember { mutableStateOf("8888") }
    var btMacInput by remember { mutableStateOf("AA:BB:CC:11:22:33") }

    val availableBaudRates = remember { listOf(9600, 19200, 38400, 57600) }
    var selectedBaudRate by remember { mutableIntStateOf(57600) }
    var baudDropdownExpanded by remember { mutableStateOf(false) }

    var byteOrderDropdownExpanded by remember { mutableStateOf(false) }
    var stopBitsDropdownExpanded by remember { mutableStateOf(false) }
    var moxaInterfaceDropdownExpanded by remember { mutableStateOf(false) }

    var modbusAddr by remember { mutableStateOf("147") }

    var selectedTab by remember { mutableIntStateOf(4) }
    var selectedArchive by remember { mutableStateOf(ImArchiveType.DAILY) }
    var depthInput by remember { mutableStateOf("30") }
    var showFacilityDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "ИМ2300 PRO",
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.sp
                            )
                            if (state.isOfflineMode) {
                                Spacer(Modifier.width(8.dp))
                                Badge(containerColor = Color(0xFFFFB703)) {
                                    Text(
                                        text = "ОФЛАЙН БД",
                                        color = Color.Black,
                                        fontSize = 10.sp
                                    )
                                }
                            }
                        }
                        Text(
                            text = state.statusMessage,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.85f),
                            maxLines = 2
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xFF0D1B2A),
                    titleContentColor = Color.White
                ),
                actions = {
                    if (state.activePassport != null) {
                        IconButton(onClick = { showFacilityDialog = true }) {
                            Icon(
                                imageVector = Icons.Default.Business,
                                contentDescription = "Привязать объект",
                                tint = Color.White
                            )
                        }
                    }
                    if (state.activePassport != null && state.archiveRows.isNotEmpty()) {
                        IconButton(onClick = {
                            ReportExporter.exportAndShareCsv(
                                context = context,
                                passport = state.activePassport!!,
                                archiveType = selectedArchive,
                                rows = state.archiveRows
                            )
                        }) {
                            Icon(
                                imageVector = Icons.Default.Share,
                                contentDescription = "Экспорт CSV",
                                tint = Color(0xFF00E5FF)
                            )
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .background(Color(0xFFF4F6F9))
        ) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                elevation = CardDefaults.cardElevation(2.dp)
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(
                            selected = connectionMode == 0,
                            onClick = { connectionMode = 0 },
                            label = { Text("Wi-Fi Мост", fontSize = 12.sp) },
                            leadingIcon = {
                                Icon(Icons.Default.Wifi, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                        )
                        FilterChip(
                            selected = connectionMode == 1,
                            onClick = { connectionMode = 1 },
                            label = { Text("Bluetooth", fontSize = 12.sp) },
                            leadingIcon = {
                                Icon(Icons.Default.Bluetooth, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                        )
                        FilterChip(
                            selected = connectionMode == 2,
                            onClick = { connectionMode = 2 },
                            label = { Text("USB MOXA", fontSize = 12.sp) },
                            leadingIcon = {
                                Icon(Icons.Default.Usb, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        when (connectionMode) {
                            0 -> {
                                OutlinedTextField(
                                    value = hostInput,
                                    onValueChange = { hostInput = it },
                                    label = { Text("IP ESP32") },
                                    modifier = Modifier.weight(1.4f),
                                    singleLine = true
                                )
                                OutlinedTextField(
                                    value = portInput,
                                    onValueChange = { portInput = it },
                                    label = { Text("Порт") },
                                    modifier = Modifier.weight(0.8f),
                                    singleLine = true
                                )
                            }
                            1 -> {
                                OutlinedTextField(
                                    value = btMacInput,
                                    onValueChange = { btMacInput = it },
                                    label = { Text("MAC ESP32") },
                                    modifier = Modifier.weight(2.2f),
                                    singleLine = true
                                )
                            }
                            2 -> {
                                ExposedDropdownMenuBox(
                                    expanded = baudDropdownExpanded,
                                    onExpandedChange = { baudDropdownExpanded = !baudDropdownExpanded },
                                    modifier = Modifier.weight(2.2f)
                                ) {
                                    OutlinedTextField(
                                        value = "$selectedBaudRate бод",
                                        onValueChange = {},
                                        readOnly = true,
                                        label = { Text("Скорость MOXA") },
                                        trailingIcon = {
                                            ExposedDropdownMenuDefaults.TrailingIcon(expanded = baudDropdownExpanded)
                                        },
                                        modifier = Modifier
                                            .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                                            .fillMaxWidth(),
                                        singleLine = true
                                    )
                                    ExposedDropdownMenu(
                                        expanded = baudDropdownExpanded,
                                        onDismissRequest = { baudDropdownExpanded = false }
                                    ) {
                                        availableBaudRates.forEach { baud ->
                                            DropdownMenuItem(
                                                text = { Text("$baud бод") },
                                                onClick = {
                                                    selectedBaudRate = baud
                                                    baudDropdownExpanded = false
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        OutlinedTextField(
                            value = modbusAddr,
                            onValueChange = { modbusAddr = it },
                            label = { Text("Адрес") },
                            modifier = Modifier.width(72.dp),
                            singleLine = true
                        )
                        Button(
                            onClick = {
                                val addr = modbusAddr.toIntOrNull() ?: 147
                                when (connectionMode) {
                                    0 -> vm.connectWifiAndIdentify(
                                        host = hostInput.trim(),
                                        port = portInput.toIntOrNull() ?: 8888,
                                        modbusAddr = addr,
                                        byteOrder = state.selectedByteOrder
                                    )
                                    1 -> vm.connectBluetoothAndIdentify(
                                        macAddress = btMacInput.trim(),
                                        modbusAddr = addr,
                                        byteOrder = state.selectedByteOrder
                                    )
                                    2 -> vm.connectUsbMoxaAndIdentify(
                                        activity = context as android.app.Activity,
                                        baudRate = selectedBaudRate,
                                        modbusAddr = addr,
                                        byteOrder = state.selectedByteOrder,
                                        stopBits = state.selectedStopBits,
                                        serialInterface = state.selectedMoxaInterface
                                    )
                                }
                            },
                            enabled = !state.isBusy,
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1B4965))
                        ) {
                            Text("Опрос")
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ExposedDropdownMenuBox(
                            expanded = byteOrderDropdownExpanded,
                            onExpandedChange = { byteOrderDropdownExpanded = !byteOrderDropdownExpanded },
                            modifier = Modifier.weight(1.3f)
                        ) {
                            OutlinedTextField(
                                value = state.selectedByteOrder.label,
                                onValueChange = {},
                                readOnly = true,
                                label = { Text("Байты") },
                                trailingIcon = {
                                    ExposedDropdownMenuDefaults.TrailingIcon(expanded = byteOrderDropdownExpanded)
                                },
                                modifier = Modifier
                                    .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                                    .fillMaxWidth(),
                                singleLine = true,
                                textStyle = LocalTextStyle.current.copy(fontSize = 11.sp)
                            )
                            ExposedDropdownMenu(
                                expanded = byteOrderDropdownExpanded,
                                onDismissRequest = { byteOrderDropdownExpanded = false }
                            ) {
                                ByteOrderMode.entries.forEach { mode ->
                                    DropdownMenuItem(
                                        text = { Text(mode.label, fontSize = 13.sp) },
                                        onClick = {
                                            vm.updateByteOrder(mode)
                                            byteOrderDropdownExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                        ExposedDropdownMenuBox(
                            expanded = stopBitsDropdownExpanded,
                            onExpandedChange = { stopBitsDropdownExpanded = !stopBitsDropdownExpanded },
                            modifier = Modifier.weight(0.9f)
                        ) {
                            OutlinedTextField(
                                value = "${state.selectedStopBits} стоп",
                                onValueChange = {},
                                readOnly = true,
                                label = { Text("Стоп") },
                                trailingIcon = {
                                    ExposedDropdownMenuDefaults.TrailingIcon(expanded = stopBitsDropdownExpanded)
                                },
                                modifier = Modifier
                                    .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                                    .fillMaxWidth(),
                                singleLine = true,
                                textStyle = LocalTextStyle.current.copy(fontSize = 11.sp)
                            )
                            ExposedDropdownMenu(
                                expanded = stopBitsDropdownExpanded,
                                onDismissRequest = { stopBitsDropdownExpanded = false }
                            ) {
                                listOf(1, 2).forEach { sb ->
                                    DropdownMenuItem(
                                        text = { Text("$sb стоп-бит", fontSize = 13.sp) },
                                        onClick = {
                                            vm.updateStopBits(sb)
                                            stopBitsDropdownExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                        if (connectionMode == 2) {
                            ExposedDropdownMenuBox(
                                expanded = moxaInterfaceDropdownExpanded,
                                onExpandedChange = { moxaInterfaceDropdownExpanded = !moxaInterfaceDropdownExpanded },
                                modifier = Modifier.weight(1.1f)
                            ) {
                                OutlinedTextField(
                                    value = state.selectedMoxaInterface.label,
                                    onValueChange = {},
                                    readOnly = true,
                                    label = { Text("Линия") },
                                    trailingIcon = {
                                        ExposedDropdownMenuDefaults.TrailingIcon(expanded = moxaInterfaceDropdownExpanded)
                                    },
                                    modifier = Modifier
                                        .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                                        .fillMaxWidth(),
                                    singleLine = true,
                                    textStyle = LocalTextStyle.current.copy(fontSize = 11.sp)
                                )
                                ExposedDropdownMenu(
                                    expanded = moxaInterfaceDropdownExpanded,
                                    onDismissRequest = { moxaInterfaceDropdownExpanded = false }
                                ) {
                                    MoxaSerialInterface.entries.forEach { iface ->
                                        DropdownMenuItem(
                                            text = { Text(iface.label, fontSize = 13.sp) },
                                            onClick = {
                                                vm.updateMoxaInterface(iface)
                                                moxaInterfaceDropdownExpanded = false
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                    state.activePassport?.let { pass ->
                        HorizontalDivider()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(pass.modelCode, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                if (pass.taskName.isNotBlank()) {
                                    Text(
                                        text = "Задача: ${pass.taskName}",
                                        fontSize = 11.sp,
                                        color = Color(0xFF1B4965),
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                                Text(
                                    text = "Зав. № ${pass.serialNumber} • Каналов: ${pass.channels.size}",
                                    fontSize = 11.sp,
                                    color = Color.Gray
                                )
                            }
                            if (!state.isOfflineMode) {
                                TextButton(
                                    onClick = {
                                        val addr = modbusAddr.toIntOrNull() ?: 147
                                        when (connectionMode) {
                                            0 -> vm.connectWifiAndIdentify(
                                                host = hostInput.trim(),
                                                port = portInput.toIntOrNull() ?: 8888,
                                                modbusAddr = addr,
                                                byteOrder = state.selectedByteOrder,
                                                forceReinstallPassport = true
                                            )
                                            1 -> vm.connectBluetoothAndIdentify(
                                                macAddress = btMacInput.trim(),
                                                modbusAddr = addr,
                                                byteOrder = state.selectedByteOrder,
                                                forceReinstallPassport = true
                                            )
                                            2 -> vm.connectUsbMoxaAndIdentify(
                                                activity = context as android.app.Activity,
                                                baudRate = selectedBaudRate,
                                                modbusAddr = addr,
                                                byteOrder = state.selectedByteOrder,
                                                stopBits = state.selectedStopBits,
                                                serialInterface = state.selectedMoxaInterface,
                                                forceReinstallPassport = true
                                            )
                                        }
                                    },
                                    enabled = !state.isBusy
                                ) {
                                    Text("Переинсталлировать", fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
            }
            if (state.isBusy) {
                LinearProgressIndicator(
                    progress = { state.progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                )
            }
            ScrollableTabRow(
                selectedTabIndex = selectedTab,
                containerColor = Color.White,
                edgePadding = 8.dp
            ) {
                Tab(
                    selected = selectedTab == 0,
                    enabled = state.isPassportInstalled,
                    onClick = {
                        selectedTab = 0
                        vm.refreshLiveValues()
                    },
                    text = { Text("Онлайн") }
                )
                Tab(
                    selected = selectedTab == 1,
                    enabled = state.isPassportInstalled,
                    onClick = { selectedTab = 1 },
                    text = { Text("Архивы") }
                )
                Tab(
                    selected = selectedTab == 2,
                    enabled = state.isPassportInstalled,
                    onClick = {
                        selectedTab = 2
                        vm.readAndCacheArchive(ImArchiveType.EVENTS, 50)
                    },
                    text = { Text("Журнал НС") }
                )
                Tab(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    text = { Text("Объекты и Сравнение") }
                )
                Tab(
                    selected = selectedTab == 4,
                    onClick = { selectedTab = 4 },
                    text = { Text("Лог") }
                )
            }
            when (selectedTab) {
                0 -> LiveMonitorGrid(
                    passport = state.activePassport,
                    liveValues = state.liveValues,
                    onRefresh = { vm.refreshLiveValues() }
                )
                1 -> ArchiveDataTable(
                    passport = state.activePassport,
                    rows = state.archiveRows,
                    selectedArchive = selectedArchive,
                    depthInput = depthInput,
                    isBusy = state.isBusy,
                    onSelectArchive = {
                        selectedArchive = it
                        if (state.isOfflineMode) vm.readAndCacheArchive(it, 0)
                    },
                    onDepthChange = { depthInput = it },
                    onStartRead = {
                        vm.readAndCacheArchive(selectedArchive, depthInput.toIntOrNull() ?: 30)
                    }
                )
                2 -> EventsLogList(rows = state.archiveRows)
                3 -> OfflineAndCompareTab(
                    savedDevices = state.savedDevices,
                    comparisonResults = state.comparisonResults,
                    onSelectOfflineDevice = { dev ->
                        vm.openOfflineDevice(dev, selectedArchive)
                        selectedTab = 1
                    },
                    onRunComparison = { serA, serB ->
                        vm.compareArchiveData(serA, serB, selectedArchive)
                    }
                )
                4 -> {
                    val logLines by ProtocolLogger.lines.collectAsState()
                    val clipboard = LocalClipboardManager.current
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(12.dp)
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                clipboard.setText(AnnotatedString(logLines.joinToString("\n")))
                            }) {
                                Text("Скопировать лог")
                            }
                            OutlinedButton(onClick = { ProtocolLogger.clear() }) {
                                Text("Очистить")
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color(0xFF0D1B2A), RoundedCornerShape(8.dp))
                                .padding(8.dp)
                        ) {
                            items(logLines.size) { idx ->
                                Text(
                                    text = logLines[idx],
                                    color = Color(0xFF00E5FF),
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    if (showFacilityDialog && state.activePassport != null) {
        var facilityName by remember { mutableStateOf("") }
        var facilityAddress by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showFacilityDialog = false },
            title = { Text("Объект учета для №${state.activePassport!!.serialNumber}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = facilityName,
                        onValueChange = { facilityName = it },
                        label = { Text("Название объекта (напр. Котельная №1)") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = facilityAddress,
                        onValueChange = { facilityAddress = it },
                        label = { Text("Адрес / Узел") },
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    if (facilityName.isNotBlank()) {
                        vm.createFacilityAndAssign(
                            name = facilityName.trim(),
                            address = facilityAddress.trim(),
                            deviceSerial = state.activePassport!!.serialNumber
                        )
                        showFacilityDialog = false
                    }
                }) {
                    Text("Сохранить")
                }
            },
            dismissButton = {
                TextButton(onClick = { showFacilityDialog = false }) {
                    Text("Отмена")
                }
            }
        )
    }
}