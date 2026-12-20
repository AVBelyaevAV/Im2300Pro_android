package ru.prom.im2300pro.ui

import android.app.Activity
import android.app.Application
import android.bluetooth.BluetoothManager
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ru.prom.im2300pro.data.ChannelComparisonResult
import ru.prom.im2300pro.data.ImOfflineRepository
import ru.prom.im2300pro.data.local.AppDatabase
import ru.prom.im2300pro.data.local.DeviceWithFacility
import ru.prom.im2300pro.data.local.FacilityEntity
import ru.prom.im2300pro.protocol.ArchiveRow
import ru.prom.im2300pro.protocol.BridgeTransport
import ru.prom.im2300pro.protocol.ByteOrderMode
import ru.prom.im2300pro.protocol.DevicePassport
import ru.prom.im2300pro.protocol.ImArchiveType
import ru.prom.im2300pro.protocol.UniversalIm2300Driver
import ru.prom.im2300pro.transport.BluetoothBridgeTransport
import ru.prom.im2300pro.transport.MoxaSerialInterface
import ru.prom.im2300pro.transport.TcpBridgeTransport
import ru.prom.im2300pro.transport.UsbMoxaOfficialTransport

data class Im2300UiState(
    val activePassport: DevicePassport? = null,
    val isPassportInstalled: Boolean = false,
    val isOfflineMode: Boolean = false,
    val liveValues: Map<String, Float> = emptyMap(),
    val archiveRows: List<ArchiveRow> = emptyList(),
    val savedDevices: List<DeviceWithFacility> = emptyList(),
    val facilities: List<FacilityEntity> = emptyList(),
    val comparisonResults: List<ChannelComparisonResult> = emptyList(),
    val comparisonEmptyWarning: Boolean = false,
    val isBusy: Boolean = false,
    val progress: Float = 0f,
    val statusMessage: String = "Паспорт не инсталлирован. Выполните опрос паспорта.",
    val selectedByteOrder: ByteOrderMode = ByteOrderMode.LITTLE_ENDIAN,
    val selectedStopBits: Int = 2,
    val selectedMoxaInterface: MoxaSerialInterface = MoxaSerialInterface.RS232
)

class Im2300ViewModel(application: Application) : AndroidViewModel(application) {

    private val dao = AppDatabase.getInstance(application).imDao()
    private val repository = ImOfflineRepository(dao)

    private val _uiState = MutableStateFlow(Im2300UiState())
    val uiState: StateFlow<Im2300UiState> = _uiState.asStateFlow()

    private var activeTransport: BridgeTransport? = null
    private var moxaTransportRef: UsbMoxaOfficialTransport? = null
    private var activeDriver: UniversalIm2300Driver? = null
    private var currentTaskJob: Job? = null
    private var offlineObserverJob: Job? = null

    init {
        viewModelScope.launch {
            repository.observeSavedDevices().collect { list ->
                _uiState.update { it.copy(savedDevices = list) }
            }
        }
        viewModelScope.launch {
            repository.observeFacilities().collect { list ->
                _uiState.update { it.copy(facilities = list) }
            }
        }
    }

    fun updateByteOrder(mode: ByteOrderMode) {
        _uiState.update { state ->
            state.copy(
                selectedByteOrder = mode,
                activePassport = state.activePassport?.copy(byteOrder = mode)
            )
        }
        activeDriver?.setByteOrder(mode)
    }

    fun updateStopBits(stopBits: Int) {
        _uiState.update { it.copy(selectedStopBits = stopBits) }
        moxaTransportRef?.updateStopBits(stopBits)
    }

    fun updateMoxaInterface(newInterface: MoxaSerialInterface) {
        _uiState.update { it.copy(selectedMoxaInterface = newInterface) }
        moxaTransportRef?.updateSerialInterface(newInterface)
    }

    fun connectWifiAndIdentify(
        host: String,
        port: Int,
        modbusAddr: Int,
        byteOrder: ByteOrderMode = _uiState.value.selectedByteOrder,
        forceReinstallPassport: Boolean = false
    ) {
        startExclusiveTask("Подключение по Wi-Fi ($host:$port)...") {
            activeTransport?.disconnect()
            moxaTransportRef = null
            val transport = TcpBridgeTransport(host, port)
            transport.connect()
            activeTransport = transport

            val driver = UniversalIm2300Driver(transport, modbusAddr, byteOrder)
            activeDriver = driver

            installOrRestorePassport(driver, modbusAddr, byteOrder, forceReinstallPassport, "Wi-Fi")
        }
    }

    fun connectBluetoothAndIdentify(
        macAddress: String,
        modbusAddr: Int,
        byteOrder: ByteOrderMode = _uiState.value.selectedByteOrder,
        forceReinstallPassport: Boolean = false
    ) {
        startExclusiveTask("Подключение по Bluetooth ($macAddress)...") {
            val btManager = getApplication<Application>().getSystemService(BluetoothManager::class.java)
            val adapter = btManager?.adapter ?: throw IllegalStateException("Bluetooth недоступен")

            activeTransport?.disconnect()
            moxaTransportRef = null
            val transport = BluetoothBridgeTransport(adapter, macAddress)
            transport.connect()
            activeTransport = transport

            val driver = UniversalIm2300Driver(transport, modbusAddr, byteOrder)
            activeDriver = driver

            installOrRestorePassport(driver, modbusAddr, byteOrder, forceReinstallPassport, "BT")
        }
    }

    fun connectUsbMoxaAndIdentify(
        activity: Activity?,
        baudRate: Int,
        modbusAddr: Int,
        byteOrder: ByteOrderMode = _uiState.value.selectedByteOrder,
        stopBits: Int = _uiState.value.selectedStopBits,
        serialInterface: MoxaSerialInterface = _uiState.value.selectedMoxaInterface,
        forceReinstallPassport: Boolean = false
    ) {
        startExclusiveTask("Подключение MOXA (${serialInterface.label}, $baudRate бод)...") {
            if (activity == null) {
                throw IllegalStateException("Не удалось получить Activity из Compose-контекста. USB-разрешение не может быть запрошено.")
            }

            activeTransport?.disconnect()
            val moxaTransport = UsbMoxaOfficialTransport(
                context = getApplication(),
                activity = activity,
                baudRate = baudRate,
                stopBitsCount = stopBits,
                serialInterface = serialInterface
            )
            moxaTransport.connect()
            moxaTransportRef = moxaTransport
            activeTransport = moxaTransport

            val driver = UniversalIm2300Driver(moxaTransport, modbusAddr, byteOrder)
            activeDriver = driver

            installOrRestorePassport(
                driver = driver,
                modbusAddr = modbusAddr,
                byteOrder = byteOrder,
                forceReinstall = forceReinstallPassport,
                transportTag = "MOXA [${serialInterface.label}]"
            )
        }
    }

    private suspend fun installOrRestorePassport(
        driver: UniversalIm2300Driver,
        modbusAddr: Int,
        byteOrder: ByteOrderMode,
        forceReinstall: Boolean,
        transportTag: String
    ) {
        val savedPassport = if (!forceReinstall) {
            repository.findInstalledPassportByAddress(modbusAddr)
        } else {
            null
        }

        if (savedPassport != null) {
            val restored = savedPassport.copy(byteOrder = byteOrder)
            driver.installSavedPassport(restored)
            _uiState.update {
                it.copy(
                    activePassport = restored,
                    isPassportInstalled = true,
                    isOfflineMode = false,
                    liveValues = emptyMap(),
                    archiveRows = emptyList(),
                    statusMessage = "$transportTag: паспорт №${restored.serialNumber} загружен из БД (${restored.channels.size} кан.). Можно читать данные."
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                activePassport = null,
                isPassportInstalled = false,
                isOfflineMode = false,
                liveValues = emptyMap(),
                archiveRows = emptyList(),
                statusMessage = "$transportTag: считывание и расшифровка паспорта прибора..."
            )
        }

        val freshPassport = driver.identifyDevice().copy(byteOrder = byteOrder)
        repository.saveOrUpdatePassport(freshPassport, modbusAddr)

        _uiState.update {
            it.copy(
                activePassport = freshPassport,
                isPassportInstalled = true,
                isOfflineMode = false,
                liveValues = emptyMap(),
                archiveRows = emptyList(),
                statusMessage = "$transportTag: паспорт ${freshPassport.modelCode} №${freshPassport.serialNumber} проинсталлирован и сохранён (${freshPassport.channels.size} кан.)."
            )
        }
    }

    fun refreshLiveValues() {
        val passport = _uiState.value.activePassport
        val driver = activeDriver
        if (passport == null || !_uiState.value.isPassportInstalled || driver == null || !driver.isPassportInstalled()) {
            _uiState.update { it.copy(statusMessage = "Паспорт не инсталлирован. Сначала считайте и сохраните паспорт прибора.") }
            return
        }
        startExclusiveTask("Чтение текущих показаний по паспорту №${passport.serialNumber}...") {
            val values = driver.readLiveValues(passport.channels)
            _uiState.update {
                it.copy(
                    liveValues = values,
                    statusMessage = "Текущие показания обновлены (по паспорту №${passport.serialNumber})"
                )
            }
        }
    }
    fun readAndCacheArchive(type: ImArchiveType, depth: Int) {
        val passport = _uiState.value.activePassport
        if (passport == null || !_uiState.value.isPassportInstalled) {
            _uiState.update { it.copy(statusMessage = "Паспорт не инсталлирован. Сначала считайте и сохраните паспорт прибора.") }
            return
        }
        val driver = activeDriver
        if (driver == null || _uiState.value.isOfflineMode) {
            loadFromOfflineDatabase(passport.serialNumber, type)
            return
        }
        if (!driver.isPassportInstalled()) {
            _uiState.update { it.copy(statusMessage = "Паспорт не инсталлирован в драйвере. Выполните инсталляцию паспорта.") }
            return
        }
        startExclusiveTask("Формирование архива (${type.title}) по паспорту №${passport.serialNumber}...") {
            repository.clearArchive(passport.serialNumber, type)
            val accumulated = ArrayList<ArchiveRow>()
            val batchBuffer = ArrayList<ArchiveRow>()
            driver.streamArchive(type, passport.channels, depth).collect { row ->
                accumulated.add(row)
                batchBuffer.add(row)
                if (batchBuffer.size >= 10) {
                    repository.saveArchiveRecords(passport.serialNumber, type, batchBuffer.toList())
                    batchBuffer.clear()
                    _uiState.update {
                        it.copy(
                            archiveRows = accumulated.toList(),
                            progress = accumulated.size.toFloat() / depth.coerceAtLeast(1),
                            statusMessage = "Считано и сохранено в БД: ${accumulated.size} из $depth"
                        )
                    }
                }
            }
            if (batchBuffer.isNotEmpty()) {
                repository.saveArchiveRecords(passport.serialNumber, type, batchBuffer)
            }
            _uiState.update {
                it.copy(
                    archiveRows = accumulated.toList(),
                    progress = 1f,
                    statusMessage = "Архив сформирован по паспорту и сохранен в БД (${accumulated.size} зап.)"
                )
            }
        }
    }
    fun openOfflineDevice(item: DeviceWithFacility, defaultArchive: ImArchiveType = ImArchiveType.DAILY) {
        val passport = repository.restorePassportFromEntity(item.device)
        _uiState.update {
            it.copy(
                activePassport = passport,
                isPassportInstalled = passport.channels.isNotEmpty(),
                isOfflineMode = true,
                liveValues = emptyMap(),
                statusMessage = "Офлайн-просмотр: ${item.facility?.name ?: "Без объекта"} (№${passport.serialNumber})"
            )
        }
        loadFromOfflineDatabase(passport.serialNumber, defaultArchive)
    }
    private fun loadFromOfflineDatabase(serial: String, type: ImArchiveType) {
        offlineObserverJob?.cancel()
        offlineObserverJob = viewModelScope.launch {
            repository.observeOfflineArchive(serial, type).collect { rows ->
                _uiState.update {
                    it.copy(
                        archiveRows = rows,
                        statusMessage = "Загружено из офлайн-базы: ${rows.size} записей (${type.title})"
                    )
                }
            }
        }
    }
    fun createFacilityAndAssign(name: String, address: String, deviceSerial: String) {
        safeLaunch {
            val id = repository.findOrCreateFacility(name, address)
            repository.assignDeviceToFacility(deviceSerial, id)
            _uiState.update { it.copy(statusMessage = "Объект «$name» привязан к №$deviceSerial") }
        }
    }
    fun compareArchiveData(serialA: String, serialB: String, type: ImArchiveType = ImArchiveType.DAILY) {
        safeLaunch {
            val results = repository.compareDevicesOrPeriods(
                serialA = serialA,
                serialB = serialB,
                archiveType = type
            )
            _uiState.update {
                it.copy(
                    comparisonResults = results,
                    comparisonEmptyWarning = results.isEmpty(),
                    statusMessage = if (results.isEmpty()) {
                        "Нет сохраненных записей (${type.title}) для сравнения"
                    } else {
                        "Сравнение завершено (${results.size} каналов)"
                    }
                )
            }
        }
    }
    private fun safeLaunch(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e("Im2300ViewModel", "Ошибка: ${t::class.java.simpleName}: ${t.message}", t)
                _uiState.update { it.copy(statusMessage = "Ошибка [${t::class.java.simpleName}]: ${t.message ?: "без сообщения"}") }
            }
        }
    }
    private fun startExclusiveTask(initialStatus: String, block: suspend () -> Unit) {
        val prev = currentTaskJob
        currentTaskJob = viewModelScope.launch {
            prev?.cancelAndJoin()
            _uiState.update { it.copy(isBusy = true, progress = 0f, statusMessage = initialStatus) }
            try {
                block()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val type = t::class.java.simpleName
                val msg = t.message ?: "без сообщения"
                Log.e("Im2300ViewModel", "Ошибка задачи: $type: $msg", t)
                _uiState.update { it.copy(statusMessage = "Ошибка [$type]: $msg") }
            } finally {
                _uiState.update { it.copy(isBusy = false, progress = 0f) }
            }
        }
    }
    override fun onCleared() {
        val transportToClose = activeTransport
        activeTransport = null
        moxaTransportRef = null
        activeDriver = null
        CoroutineScope(Dispatchers.IO + NonCancellable).launch {
            runCatching { transportToClose?.disconnect() }
        }
        super.onCleared()
    }
}