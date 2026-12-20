package ru.prom.im2300pro.transport

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import com.moxa.mxuportapi.MxUPort
import com.moxa.mxuportapi.MxUPortService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import ru.prom.im2300pro.protocol.BridgeTransport
import ru.prom.im2300pro.protocol.ImReportTransport
import ru.prom.im2300pro.protocol.ProtocolLogger
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

enum class MoxaSerialInterface(val label: String, val moxaMode: Int) {
    RS232("RS-232", MxUPort.MODE_RS232),
    RS485_2W("RS-485 (2W)", MxUPort.MODE_RS485_2W),
    RS422("RS-422 / 485-4W", MxUPort.MODE_RS422)
}

class UsbMoxaOfficialTransport(
    context: Context,
    activity: Activity?,
    private val baudRate: Int = 57600,
    stopBitsCount: Int = 2,
    private var serialInterface: MoxaSerialInterface = MoxaSerialInterface.RS232
) : BridgeTransport, ImReportTransport {

    override val name: String
        get() = "USB-OTG MOXA SDK ($baudRate бод, ${serialInterface.label})"

    private val appContext: Context = context.applicationContext
    private var activityRef: Activity? = activity
    private var currentPort: MxUPort? = null
    private var stopBits: Int = if (stopBitsCount == 2) MxUPort.STOP_BITS_2 else MxUPort.STOP_BITS_1
    private val ioMutex = Mutex()

    fun updateStopBits(stopBitsCount: Int) {
        stopBits = if (stopBitsCount == 2) MxUPort.STOP_BITS_2 else MxUPort.STOP_BITS_1
        val port = currentPort ?: return
        runCatching {
            port.setIoctlMode(MxUPort.IoctlMode(baudRate, MxUPort.DATA_BITS_8, MxUPort.PARITY_NONE, stopBits))
            ProtocolLogger.log("Изменены стоп-биты: $stopBitsCount")
        }
    }

    fun updateSerialInterface(newInterface: MoxaSerialInterface) {
        serialInterface = newInterface
        val port = currentPort ?: return
        runCatching {
            port.setInterface(newInterface.moxaMode)
            port.setIoctlMode(MxUPort.IoctlMode(baudRate, MxUPort.DATA_BITS_8, MxUPort.PARITY_NONE, stopBits))
            ProtocolLogger.log("Изменён режим линии MOXA: ${newInterface.label}")
        }
    }

    override suspend fun connect(): Unit = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            closePortInternal()
            val sbNum = if (stopBits == MxUPort.STOP_BITS_2) 2 else 1
            ProtocolLogger.log("Подключение MOXA UPort ($baudRate бод, стоп-биты=$sbNum, линия=${serialInterface.label})")

            val usbManager = appContext.getSystemService(Context.USB_SERVICE) as UsbManager
            var ports: List<MxUPort> = MxUPortService.getPortInfoList(usbManager) ?: emptyList()
            if (ports.isEmpty()) {
                throw IllegalStateException("MOXA UPort не найден. Проверьте OTG-кабель и питание адаптера.")
            }

            // 1. Проверяем, "холодный" ли адаптер (светодиод не горит)
            val initialDev = ports.first().usbDevice
            if (MoxaFirmwareLoader.isColdBootloader(initialDev)) {
                ProtocolLogger.log("Обнаружен холодный MOXA UPort (PID=0x${initialDev.productId.toString(16)}), выполняем прямую прошивку...")
                if (!usbManager.hasPermission(initialDev)) {
                    val act = activityRef ?: throw IllegalStateException("Нет Activity для запроса USB-разрешения")
                    val granted = withTimeoutOrNull(60_000L) {
                        requestUsbPermissionOwn(usbManager, initialDev, act)
                    } ?: false
                    if (!granted) {
                        throw IllegalStateException("Не получено USB-разрешение для прошивки MOXA")
                    }
                }

                val flashed = MoxaFirmwareLoader.downloadFirmwareDirect(usbManager, initialDev)
                if (!flashed) {
                    throw IllegalStateException("Ошибка загрузки микрокода в MOXA UPort")
                }

                delay(1600)
                ports = MxUPortService.getPortInfoList(usbManager) ?: emptyList()
                if (ports.isEmpty()) {
                    throw IllegalStateException("MOXA UPort не определился после перезагрузки.")
                }
            }

            // 2. Получаем разрешение на рабочий ("горячий") порт
            var port = ports.firstOrNull { hasPermission(it) }
            var attempt = 0
            while (port == null && attempt < 2) {
                attempt++
                val act = activityRef ?: throw IllegalStateException("Нет Activity для запроса USB-разрешения")
                val device = ports.first().usbDevice
                ProtocolLogger.log("Запрос USB-разрешения MOXA (попытка #$attempt)...")
                val granted = withTimeoutOrNull(60_000L) {
                    requestUsbPermissionOwn(usbManager, device, act)
                } ?: false
                if (!granted) {
                    throw IllegalStateException("USB-разрешение не получено (попытка #$attempt)")
                }
                delay(500)
                ports = MxUPortService.getPortInfoList(usbManager) ?: emptyList()
                port = ports.firstOrNull { hasPermission(it) }
            }

            if (port == null) {
                throw IllegalStateException("Не удалось получить разрешение на MOXA UPort после 2 попыток.")
            }

            // 3. Открываем порт и настраиваем выбранный физический интерфейс (RS-232 / RS-485 2W / RS-422)
            try {
                port.open()
                val pid = port.usbDevice.productId
                val targetInterface = if ((pid == 0x1130 || pid == 0x1131) && serialInterface == MoxaSerialInterface.RS232) {
                    ProtocolLogger.log("UPort 1130 не поддерживает RS-232, автопереключение в RS-485 (2W)")
                    serialInterface = MoxaSerialInterface.RS485_2W
                    MoxaSerialInterface.RS485_2W
                } else {
                    serialInterface
                }
                port.setInterface(targetInterface.moxaMode)

                val flow = MxUPort.FlowCtrl().apply {
                    RtsCts = 0
                    XonXoff = 0
                    DtrDsr = 0
                }
                port.setFlowCtrl(flow)
                port.setIoctlMode(MxUPort.IoctlMode(baudRate, MxUPort.DATA_BITS_8, MxUPort.PARITY_NONE, stopBits))
                port.setRTS(MxUPort.RTS_ON)
                port.setDTR(MxUPort.DTR_ON)
                delay(80)
                ProtocolLogger.log("Порт MOXA открыт: PID=0x${pid.toString(16).uppercase()}, режим=${targetInterface.label}")
            } catch (t: Throwable) {
                runCatching { port.close() }
                throw IllegalStateException("Ошибка открытия порта MOXA: ${t.message}", t)
            }

            currentPort = port
            activityRef = null
        }
    }

    override suspend fun disconnect(): Unit = withContext(Dispatchers.IO) {
        ioMutex.withLock { closePortInternal() }
    }

    private fun closePortInternal() {
        val p = currentPort
        currentPort = null
        if (p != null) {
            runCatching { p.close() }
        }
    }

    private fun writeByteWith9thBit(port: MxUPort, byteVal: Int, bit9: Int) {
        val b = byteVal and 0xFF
        val ones = Integer.bitCount(b)
        val isEvenOnes = (ones % 2) == 0
        val parity = if (bit9 == 1) {
            if (isEvenOnes) MxUPort.PARITY_ODD else MxUPort.PARITY_EVEN
        } else {
            if (isEvenOnes) MxUPort.PARITY_EVEN else MxUPort.PARITY_ODD
        }
        port.setIoctlMode(MxUPort.IoctlMode(baudRate, MxUPort.DATA_BITS_8, parity, stopBits))
        port.write(byteArrayOf(b.toByte()), 1)
    }

    override suspend fun executeImReportCommand(
        deviceAddr: Int,
        cmd: Int,
        payload: ByteArray?,
        timeoutMs: Long
    ): ByteArray = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            val port = currentPort ?: throw IllegalStateException("MOXA порт не открыт")
            var lastError: Throwable? = null

            // Для полудуплексного RS-485 увеличиваем паузу переключения приём/передача (ADDC turnaround)
            val isHalfDuplex = serialInterface == MoxaSerialInterface.RS485_2W
            val interByteDelay = if (isHalfDuplex) 10L else 5L
            val turnaroundDelay = if (isHalfDuplex) 15L else 8L

            for (attempt in 1..3) {
                val rxTrace = StringBuilder()
                try {
                    val result = withTimeout(timeoutMs) {
                        runCatching { port.flush(MxUPort.FLUSH_INPUT or MxUPort.FLUSH_OUTPUT) }
                        delay(20)

                        val sbNum = if (stopBits == MxUPort.STOP_BITS_2) 2 else 1
                        ProtocolLogger.log(
                            "TX 9-bit [${serialInterface.label}] [попытка $attempt/3] ($baudRate, 8-x-$sbNum): " +
                                    "addr=$deviceAddr (0x${String.format("%02X", deviceAddr)}), cmd=0x${String.format("%02X", cmd)}"
                        )
                        writeByteWith9thBit(port, deviceAddr, 1)
                        delay(interByteDelay)
                        writeByteWith9thBit(port, cmd, 0)
                        delay(turnaroundDelay)

                        if (payload != null && payload.isNotEmpty()) {
                            val ackCmd = readAvailableMoxa(port, 120L, rxTrace)
                            val cs = calcCsMod256(payload)
                            val outBlock = payload + byteArrayOf(cs.toByte())
                            val txHex = outBlock.joinToString(" ") { "%02X".format(it) }
                            ProtocolLogger.log("TX PAYLOAD (bit9=0): $txHex (ack=${ackCmd.size}B)")
                            for (b in outBlock) {
                                writeByteWith9thBit(port, b.toInt() and 0xFF, 0)
                                delay(if (isHalfDuplex) 5L else 3L)
                            }
                            delay(turnaroundDelay)
                        }
// Переводим приёмник в 8-N-2 (9-й бит = 0 прибора принимается как 1-й стоп-бит без ошибок чётности)
                        port.setIoctlMode(MxUPort.IoctlMode(baudRate, MxUPort.DATA_BITS_8, MxUPort.PARITY_NONE, MxUPort.STOP_BITS_2))
                        val rxChunk = readAvailableMoxa(port, timeoutMs - 200L, rxTrace)
                        ProtocolLogger.log("RX (${rxChunk.size}B): ${if (rxTrace.isEmpty()) "ПУСТО" else rxTrace.toString().trim()}")
                        if (rxChunk.isEmpty()) {
                            throw IllegalStateException("Прибор не ответил (0 байт) на cmd=0x${cmd.toString(16).uppercase()}")
                        }
                        if (rxChunk.size >= 2) {
                            val body = rxChunk.copyOfRange(0, rxChunk.size - 1)
                            val rxCs = rxChunk.last().toInt() and 0xFF
                            if (rxCs == calcCsMod256(body)) {
                                writeByteWith9thBit(port, rxCs, 0)
                                delay(turnaroundDelay)
                                port.setIoctlMode(MxUPort.IoctlMode(baudRate, MxUPort.DATA_BITS_8, MxUPort.PARITY_NONE, MxUPort.STOP_BITS_2))
                            }
                        }
                        rxChunk
                    }
                    return@withContext result
                } catch (t: Throwable) {
                    lastError = t
                    ProtocolLogger.log("Повтор через 150 мс (${t.message})...")
                    delay(150)
                }
            }
            ProtocolLogger.log("ОШИБКА после 3 попыток: ${lastError?.message}")
            throw IllegalStateException("ImReport cmd=0x${cmd.toString(16).uppercase()}: ${lastError?.message}", lastError)
        }
    }
    override suspend fun sendAndReceive(request: ByteArray, timeoutMs: Long): ByteArray =
        withContext(Dispatchers.IO) {
            ioMutex.withLock {
                val port = currentPort ?: throw IllegalStateException("MOXA порт не открыт")
                try {
                    withTimeout(timeoutMs) {
                        port.setIoctlMode(MxUPort.IoctlMode(baudRate, MxUPort.DATA_BITS_8, MxUPort.PARITY_NONE, stopBits))
                        runCatching { port.flush(MxUPort.FLUSH_INPUT or MxUPort.FLUSH_OUTPUT) }
                        val txHex = request.joinToString(" ") { "%02X".format(it) }
                        ProtocolLogger.log("TX Modbus [${serialInterface.label}]: $txHex")
                        val written = port.write(request, request.size)
                        if (written != request.size) {
                            throw IllegalStateException("Записано только $written из ${request.size} байт")
                        }
                        val result = ByteArray(512)
                        var totalRead = 0
                        var expectedLen = -1
                        val chunk = ByteArray(128)
                        val rxTrace = StringBuilder()
                        while (true) {
                            val count = port.read(chunk, chunk.size, 100)
                            if (count > 0) {
                                if (totalRead + count > result.size) {
                                    throw IllegalStateException("Переполнение буфера ответа")
                                }
                                for (i in 0 until count) {
                                    rxTrace.append(String.format("%02X ", chunk[i]))
                                }
                                System.arraycopy(chunk, 0, result, totalRead, count)
                                totalRead += count
                                if (expectedLen == -1 && totalRead >= 3) {
                                    val func = result[1].toInt() and 0xFF
                                    expectedLen = when {
                                        (func and 0x80) != 0 -> 5
                                        func == 0x03 || func == 0x04 || func == 0x41 -> 3 + (result[2].toInt() and 0xFF) + 2
                                        else -> throw IllegalStateException("Неизвестный код функции ответа: 0x${func.toString(16)}")
                                    }
                                }
                                if (expectedLen != -1 && totalRead >= expectedLen) break
                            } else if (count < 0) {
                                throw IllegalStateException("Ошибка чтения из порта MOXA: $count")
                            }
                        }
                        if (expectedLen <= 0) throw IllegalStateException("Не определена длина ответа")
                        ProtocolLogger.log("RX Modbus ($expectedLen B): ${rxTrace.toString().trim()}")
                        result.copyOf(expectedLen)
                    }
                } catch (t: Throwable) {
                    throw IllegalStateException("Ошибка обмена Modbus с MOXA: ${t.message}", t)
                }
            }
        }
    private suspend fun readAvailableMoxa(
        port: MxUPort,
        idleTimeoutMs: Long,
        trace: StringBuilder
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        val deadline = System.currentTimeMillis() + idleTimeoutMs
        var gotAny = false
        while (System.currentTimeMillis() < deadline) {
            val remaining = (deadline - System.currentTimeMillis()).toInt().coerceAtLeast(50)
            val readTimeout = if (gotAny) 180 else minOf(remaining, 600)
            val n = runCatching { port.read(buf, buf.size, readTimeout) }.getOrDefault(0)
            if (n > 0) {
                gotAny = true
                for (i in 0 until n) {
                    trace.append(String.format("%02X ", buf[i]))
                }
                out.write(buf, 0, n)
                if (out.size() >= 480) break
            } else if (gotAny) {
                break
            }
        }
        return out.toByteArray()
    }
    private fun calcCsMod256(data: ByteArray): Int {
        var sum = 0
        for (b in data) {
            sum = (sum + (b.toInt() and 0xFF)) and 0xFF
        }
        return sum
    }
    private fun hasPermission(port: MxUPort): Boolean =
        runCatching { port.hasUsbPermission() }.getOrDefault(false)
    private suspend fun requestUsbPermissionOwn(manager: UsbManager, device: UsbDevice, activity: Activity): Boolean =
        suspendCancellableCoroutine { cont ->
            val action = "${appContext.packageName}.USB_PERMISSION_${System.nanoTime()}"
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    if (intent?.action == action) {
                        runCatching { appContext.unregisterReceiver(this) }
                        val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                        if (cont.isActive) cont.resume(granted)
                    }
                }
            }
            val filter = IntentFilter(action)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                appContext.registerReceiver(receiver, filter)
            }
            val piFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val pi = PendingIntent.getBroadcast(appContext, 0, Intent(action), piFlags)
            manager.requestPermission(device, pi)
            cont.invokeOnCancellation { runCatching { appContext.unregisterReceiver(receiver) } }
        }
}