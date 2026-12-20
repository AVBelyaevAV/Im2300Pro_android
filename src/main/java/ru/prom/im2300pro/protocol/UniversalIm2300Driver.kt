package ru.prom.im2300pro.protocol

import android.util.Log
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset
import kotlin.math.abs

object ProtocolLogger {
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines

    fun log(msg: String) {
        val ts = LocalTime.now().toString().take(8)
        Log.i("Im2300Proto", msg)
        _lines.value = (_lines.value + "[$ts] $msg").takeLast(200)
    }

    fun clear() {
        _lines.value = emptyList()
    }
}

enum class ByteOrderMode(val label: String) {
    LITTLE_ENDIAN("DCBA (Little-Endian / ImReport)"),
    BIG_ENDIAN("ABCD (Big-Endian)"),
    WORD_SWAP("CDAB (Word-Swap)"),
    BYTE_SWAP("BADC (Byte-Swap)")
}

enum class EpochMode(val baseYear: Int) {
    EPOCH_2000(2000),
    EPOCH_1970(1970)
}

enum class ImArchiveType(
    val code2000: Int,
    val code1970: Int,
    val title: String,
    val imReportCmds: List<Int>
) {
    HOURLY(0x8100, 0x0100, "Почасовой", listOf(0xCB, 0x9B, 0x92, 0x82)),
    DAILY(0x8101, 0x0101, "Посуточный", listOf(0xD4, 0xA4)),
    MONTHLY(0x8102, 0x0102, "Помесячный", listOf(0xD5, 0xA5)),
    EVENTS(0x8103, 0x0103, "Журнал событий (НС)", listOf(0xCF, 0x9F, 0xD0)),
    CONFIG_LOG(0x8104, 0x0104, "Журнал констант", listOf(0xCD, 0x94))
}

enum class ImChannelKind {
    INSTANT_FLOAT,
    INTEGRATOR_FLOAT,
    TIME_COUNTER
}

data class DevicePassport(
    val serialNumber: String,
    val modelCode: String,
    val taskName: String = "",
    val firmwareVersion: String,
    val byteOrder: ByteOrderMode,
    val epochMode: EpochMode,
    val channels: List<ChannelInfo>,
    val encodingAutoDetected: Boolean = true,
    val detectionNote: String = ""
)

data class ChannelInfo(
    val index: Int,
    val symbol: String,
    val description: String,
    val unit: String,
    val kind: ImChannelKind = ImChannelKind.INSTANT_FLOAT,
    val slotIndex: Int = index - 1,
    val archiveSlotIndex: Int = index - 1
)

data class ArchiveRow(
    val recordNumber: Int,
    val timestamp: LocalDateTime,
    val values: Map<String, Float>,
    val eventText: String? = null
)

interface BridgeTransport {
    val name: String
    suspend fun connect()
    suspend fun disconnect()
    suspend fun sendAndReceive(request: ByteArray, timeoutMs: Long = 2000L): ByteArray
}

interface ImReportTransport : BridgeTransport {
    suspend fun executeImReportCommand(
        deviceAddr: Int,
        cmd: Int,
        payload: ByteArray? = null,
        timeoutMs: Long = 1500L
    ): ByteArray
}
class UniversalIm2300Driver(
    private val transport: BridgeTransport,
    private val deviceAddr: Int,
    initialByteOrder: ByteOrderMode = ByteOrderMode.LITTLE_ENDIAN
) {
    private var byteOrder: ByteOrderMode = initialByteOrder
    private var installedPassport: DevicePassport? = null
    private var rawPassportBytes: ByteArray? = null

    fun setByteOrder(mode: ByteOrderMode) {
        byteOrder = mode
    }

    fun installSavedPassport(passport: DevicePassport) {
        installedPassport = passport
        byteOrder = passport.byteOrder
        ProtocolLogger.log(
            "Паспорт загружен из БД: Зав.№=${passport.serialNumber}, Модель=${passport.modelCode}, Каналов=${passport.channels.size}"
        )
    }

    fun isPassportInstalled(): Boolean = installedPassport != null

    private fun requireInstalledPassport(): DevicePassport {
        return installedPassport
            ?: throw IllegalStateException("Паспорт прибора не инсталлирован. Сначала выполните чтение и сохранение паспорта.")
    }

    private suspend fun sendImReportCmd(
        cmd: Int,
        payload: ByteArray? = null,
        timeoutMs: Long = 2000L
    ): ByteArray {
        val imTransport = transport as? ImReportTransport
            ?: throw IllegalStateException("Транспорт ${transport.name} не поддерживает протокол ImReport")
        return imTransport.executeImReportCommand(deviceAddr, cmd, payload, timeoutMs)
    }

    suspend fun identifyDevice(): DevicePassport {
        ProtocolLogger.log("=== Инсталляция паспорта прибора (адрес=$deviceAddr) ===")

        val hwConfigResp = runCatching { sendImReportCmd(0xCC, null, 1800L) }.getOrNull()

        val passportResp = runCatching { sendImReportCmd(0xC8, null, 2500L) }
            .getOrElse { sendImReportCmd(0x98, null, 2500L) }
        rawPassportBytes = passportResp

        val taskResp = runCatching { sendImReportCmd(0x9A, null, 2000L) }.getOrNull()
            ?: runCatching { sendImReportCmd(0xC6, null, 2200L) }.getOrNull()

        val serial = extractSerialNumber(hwConfigResp, passportResp)
        val taskName = extractTaskName(taskResp, passportResp)
        val parsedChannels = installChannelsFromPassport(passportResp)

        if (parsedChannels.isEmpty()) {
            throw IllegalStateException("Не удалось расшифровать каналы из паспорта (${passportResp.size} байт).")
        }

        val modelLetter = extractModelLetter(hwConfigResp, passportResp)

        val passport = DevicePassport(
            serialNumber = serial,
            modelCode = "ИМ2300-$modelLetter (ImReport 9-bit)",
            taskName = taskName,
            firmwareVersion = "Паспорт ${passportResp.size}B • 9-bit",
            byteOrder = ByteOrderMode.LITTLE_ENDIAN,
            epochMode = EpochMode.EPOCH_2000,
            channels = parsedChannels,
            encodingAutoDetected = true,
            detectionNote = "Задача: $taskName • Каналов: ${parsedChannels.size}"
        )
        installedPassport = passport

        ProtocolLogger.log(
            "Паспорт расшифрован и инсталлирован: Зав.№=$serial, Модель=${passport.modelCode}, Задача='$taskName', " +
                    "Каналы (${parsedChannels.size}): " +
                    parsedChannels.joinToString { "${it.symbol}[${it.unit}](${it.kind.name})" }
        )
        return passport
    }

    private fun extractSerialNumber(hwConfig: ByteArray?, passport: ByteArray): String {
        val cp1251 = Charset.forName("windows-1251")
        val asciiRegex = Regex("(DA|IM|ИМ)[0-9]{2,7}")

        if (hwConfig != null) {
            val hwText = String(hwConfig, cp1251)
            val m = asciiRegex.find(hwText)
            if (m != null) return m.value
        }

        val passText = String(passport, cp1251)
        val mPass = asciiRegex.find(passText)
        if (mPass != null) return mPass.value

        return deviceAddr.toString()
    }

    private fun extractModelLetter(hwConfig: ByteArray?, passport: ByteArray): Char {
        val allowed = listOf('A', 'T', 'W', 'G', 'F', 'P', 'M')
        if (hwConfig != null && hwConfig.size >= 3) {
            val c1 = (hwConfig[1].toInt() and 0xFF).toChar()
            if (c1 in allowed) return c1
            val c2 = (hwConfig[2].toInt() and 0xFF).toChar()
            if (c2 in allowed) return c2
        }
        return passport.drop(1).firstOrNull {
            ((it.toInt() and 0xFF).toChar()) in allowed
        }?.toInt()?.toChar() ?: 'A'
    }
    private fun extractTaskName(taskBlock: ByteArray?, passport: ByteArray): String {
        val cp1251 = Charset.forName("windows-1251")
        val sources = listOfNotNull(taskBlock, passport)
        val cyrillicPhraseRegex = Regex("[А-ЯЁ][А-ЯЁа-яё0-9\\-.,()]+(?: [А-ЯЁа-яё0-9\\-.,()]+){1,8}")
        for (buf in sources) {
            val text = String(buf, cp1251).replace('\u0000', ' ')
            val matches = cyrillicPhraseRegex.findAll(text)
                .map { it.value.trim() }
                .filter { it.length >= 10 && !it.startsWith("Неопр") }
                .toList()
            if (matches.isNotEmpty()) {
                return matches.maxByOrNull { it.length } ?: "Стандартная задача учёта"
            }
        }
        return "Стандартная задача учёта"
    }

    private fun installChannelsFromPassport(passport: ByteArray): List<ChannelInfo> {
        val cp1251 = Charset.forName("windows-1251")
        val symbolPattern = Regex("^(Gn|Go|Gm|Gv|Qn|Qo|Qm|Qv|Qt|Wt|W|T|P|dP|dT|Gr|Vb|Vo|Ro|tm|ts)[0-9]{0,2}$")
        val foundMap = linkedMapOf<String, Pair<String, ImChannelKind>>()

        var i = 32
        while (i < passport.size - 2) {
            val b0 = passport[i].toInt() and 0xFF
            val isStartLetter = b0 in 0x41..0x5A || b0 == 0x74 || b0 == 0x64
            if (isStartLetter) {
                val windowLen = minOf(20, passport.size - i)
                val rawBytes = passport.copyOfRange(i, i + windowLen)
                val cleanChars = StringBuilder()
                for (b in rawBytes) {
                    val u = b.toInt() and 0xFF
                    if (u == 0x00) {
                        cleanChars.append(' ')
                    } else if (u >= 0x20) {
                        cleanChars.append(String(byteArrayOf(b), cp1251))
                    } else {
                        break
                    }
                }
                val slice = cleanChars.toString().trim()
                val tokens = slice.split(Regex("\\s+|/")).filter { it.isNotBlank() }
                var candidateSym = tokens.firstOrNull()?.trimEnd(':', ';', ',', '.') ?: ""

                if (symbolPattern.matches(candidateSym)) {
                    if (candidateSym.length >= 3 && candidateSym.last() == candidateSym[candidateSym.length - 2] && candidateSym.last().isDigit()) {
                        candidateSym = candidateSym.dropLast(1)
                    }
                    if (!foundMap.containsKey(candidateSym)) {
                        val rawUnit = tokens.drop(1).take(2).joinToString(" ")
                        val kind = classifyChannelKind(candidateSym, rawUnit)
                        val unit = normalizeUnit(rawUnit, candidateSym, kind)
                        foundMap[candidateSym] = unit to kind
                        i += candidateSym.length + 1
                        continue
                    }
                }
            }
            i++
        }

        val headerChannelCount = if (passport.size > 7 && (passport[7].toInt() and 0xFF) in 1..16) {
            passport[7].toInt() and 0xFF
        } else {
            8
        }

        val gridTemplates = listOf(
            Triple("Gn1", "тыс. н.м³", ImChannelKind.INTEGRATOR_FLOAT),
            Triple("Qn1", "н.м³/ч", ImChannelKind.INSTANT_FLOAT),
            Triple("T1", "°C", ImChannelKind.INSTANT_FLOAT),
            Triple("P1", "МПа", ImChannelKind.INSTANT_FLOAT),
            Triple("Qo1", "м³/ч", ImChannelKind.INSTANT_FLOAT),
            Triple("Go1", "тыс. м³", ImChannelKind.INTEGRATOR_FLOAT),
            Triple("Gr", "тыс. н.м³", ImChannelKind.INTEGRATOR_FLOAT),
            Triple("tm1", "ч:мин", ImChannelKind.TIME_COUNTER),
            Triple("ts1", "ч:мин", ImChannelKind.TIME_COUNTER)
        )

        val result = ArrayList<ChannelInfo>()
        var instantSlot = 0
        var totalSlot = 0

        for (idx in 0 until headerChannelCount) {
            val tpl = gridTemplates.getOrNull(idx)
            val sym = tpl?.first ?: "Канал ${idx + 1}"
            val parsedPair = foundMap[sym] ?: foundMap[sym.trimEnd('1')]
            val unit = parsedPair?.first?.ifBlank { tpl?.second ?: "" } ?: (tpl?.second ?: "")
            val kind = parsedPair?.second ?: (tpl?.third ?: ImChannelKind.INSTANT_FLOAT)

            val liveSlot = when {
                sym.startsWith("T") -> 0
                sym.startsWith("P") -> 1
                sym.startsWith("Qn") -> 2
                sym.startsWith("Qo") -> 3
                kind == ImChannelKind.INSTANT_FLOAT -> instantSlot++
                else -> totalSlot++
            }

            result.add(
                ChannelInfo(
                    index = idx + 1,
                    symbol = sym,
                    description = "Параметр $sym",
                    unit = unit,
                    kind = kind,
                    slotIndex = liveSlot,
                    archiveSlotIndex = idx
                )
            )
        }

        return result
    }

    private fun decodeIm2300EventCode(code: Int): String {
        val hex = String.format("0x%02X", code)
        return when (code) {
            0x01 -> "Включение питания прибора ($hex)"
            0x02 -> "Выключение питания прибора ($hex)"
            0x03 -> "Изменение констант / конфигурации ($hex)"
            0x04 -> "Коррекция системного времени ($hex)"
            0x05 -> "Сброс интеграторов / архива ($hex)"
            0x07 -> "Выход параметра за верхний/нижний предел ($hex)"
            0x1E -> "Отказ / обрыв датчика температуры ($hex)"
            0x1F -> "Отказ / обрыв датчика давления ($hex)"
            0x20 -> "Отказ / обрыв датчика расхода ($hex)"
            0x21 -> "Нештатная ситуация по расходу / отсечка ($hex)"
            0x26 -> "Восстановление штатного режима ($hex)"
            else -> "Системное событие / НС ($hex)"
        }
    }
    private fun classifyChannelKind(symbol: String, rawUnit: String): ImChannelKind {
        if (symbol.startsWith("ts") || symbol.startsWith("tm") || rawUnit.contains("hr")) {
            return ImChannelKind.TIME_COUNTER
        }
        if (symbol.startsWith("G") || symbol.startsWith("V") || symbol.startsWith("W") || symbol.startsWith("Qt")) {
            return ImChannelKind.INTEGRATOR_FLOAT
        }
        return ImChannelKind.INSTANT_FLOAT
    }

    private fun normalizeUnit(rawUnit: String, symbol: String, kind: ImChannelKind): String {
        if (kind == ImChannelKind.TIME_COUNTER) return "ч:мин"
        return when {
            rawUnit.contains("tnm") -> "тыс. н.м³"
            rawUnit.contains("nm") && (rawUnit.contains("h") || symbol.startsWith("Q")) -> "н.м³/ч"
            rawUnit.contains("nm") -> "н.м³"
            rawUnit.contains("tm") -> "тыс. м³"
            rawUnit.contains("m") && (rawUnit.contains("h") || symbol.startsWith("Q")) -> "м³/ч"
            rawUnit.contains("m") -> "м³"
            rawUnit.contains("C") || symbol.startsWith("T") -> "°C"
            rawUnit.contains("MPa") || symbol.startsWith("P") -> "МПа"
            rawUnit.contains("kPa") || symbol.startsWith("dP") -> "кПа"
            rawUnit.contains("Gcal") -> "Гкал"
            rawUnit.contains("GJ") -> "ГДж"
            else -> rawUnit
        }
    }

    suspend fun readLiveValues(channels: List<ChannelInfo>): Map<String, Float> {
        val passport = requireInstalledPassport()
        val activeChannels = passport.channels
        if (activeChannels.isEmpty()) return emptyMap()

        val liveResp = sendImReportCmd(0x91, null, 2000L)
        val result = linkedMapOf<String, Float>()

        val startOff = 10
        val stride = 5
        val availLiveSlots = ((liveResp.size - startOff) / stride).coerceAtLeast(0)

        val instantChannels = activeChannels.filter { it.kind == ImChannelKind.INSTANT_FLOAT }
        for (ch in instantChannels) {
            val slot = ch.slotIndex
            if (slot in 0 until availLiveSlots) {
                val off = startOff + slot * stride
                if (off + 4 <= liveResp.size) {
                    val rawUInt = parseUInt32(liveResp, off, byteOrder)
                    val asFloat = parsePicFloat(liveResp, off, byteOrder)
                    result[ch.symbol] = when {
                        rawUInt == 0L -> 0f
                        asFloat.isFinite() && abs(asFloat) in 1e-6f..1e9f -> asFloat
                        else -> 0f
                    }
                }
            }
        }

        val totalChannels = activeChannels.filter { it.kind != ImChannelKind.INSTANT_FLOAT }
        if (totalChannels.isNotEmpty()) {
            val latestHourResp = runCatching { sendImReportCmd(0xCB, null, 2000L) }.getOrNull()
            if (latestHourResp != null && latestHourResp.size >= 48) {
                val firstTs = parseUInt32(latestHourResp, 0, ByteOrderMode.LITTLE_ENDIAN)
                if (firstTs in 631152000L..946684800L) {
                    val slotFloats = ArrayList<Float>()
                    for (s in 0 until 11) {
                        val off = 4 + s * 4
                        if (off + 4 <= latestHourResp.size) {
                            slotFloats.add(parseFloat(latestHourResp, off, byteOrder))
                        }
                    }
                    for (ch in totalChannels) {
                        val matchedVal = slotFloats.getOrNull(ch.archiveSlotIndex)
                        if (matchedVal != null && matchedVal.isFinite()) {
                            result[ch.symbol] = matchedVal
                        }
                    }
                }
            }
        }

        delay(120)
        ProtocolLogger.log("Текущие значения по паспорту: $result")
        return result
    }

    fun streamArchive(
        type: ImArchiveType,
        channels: List<ChannelInfo>,
        depth: Int,
        startDate: LocalDateTime? = null
    ): Flow<ArchiveRow> = flow {
        val passport = requireInstalledPassport()
        val activeChannels = passport.channels
        ProtocolLogger.log("=== Чтение архива (${type.title}) по паспорту №${passport.serialNumber} (${activeChannels.size} каналов) ===")

        var selectedCmd = -1
        var firstBlock: ByteArray? = null
        var lastErr: Throwable? = null

        for (cmd in type.imReportCmds) {
            val attempt = runCatching { sendImReportCmd(cmd, null, 2500L) }
            if (attempt.isSuccess && attempt.getOrThrow().size >= 16) {
                selectedCmd = cmd
                firstBlock = attempt.getOrThrow()
                break
            } else {
                lastErr = attempt.exceptionOrNull()
            }
        }

        if (selectedCmd == -1 || firstBlock == null) {
            throw lastErr ?: IllegalStateException("Архив (${type.title}) не вернул данных")
        }

        if (type == ImArchiveType.EVENTS) {
            val epoch2000 = LocalDateTime.of(2000, 1, 1, 0, 0).toEpochSecond(ZoneOffset.UTC)
            var evCount = 0
            var off = 0
            while (off + 5 <= firstBlock.size && evCount < depth) {
                val ts = parseUInt32(firstBlock, off, ByteOrderMode.LITTLE_ENDIAN)
                val code = firstBlock[off + 4].toInt() and 0xFF
                if (ts == 0L) break
                if (ts in 31536000L..1262304000L) {
                    val dt = LocalDateTime.ofInstant(Instant.ofEpochSecond(epoch2000 + ts), ZoneOffset.UTC)
                    val eventDesc = decodeIm2300EventCode(code)
                    evCount++
                    emit(
                        ArchiveRow(
                            recordNumber = evCount,
                            timestamp = dt,
                            values = emptyMap(),
                            eventText = eventDesc
                        )
                    )
                    off += 5
                } else {
                    off += 1
                }
            }
            return@flow
        }

        val minValidRecLen = 4 + activeChannels.size * 4
        val epoch2000 = LocalDateTime.of(2000, 1, 1, 0, 0).toEpochSecond(ZoneOffset.UTC)
        val nowPlus1Day = LocalDateTime.now().plusDays(1)
        val recordOffsets = ArrayList<Int>()
        var firstValidDt: LocalDateTime? = null
        var scan = 0

        while (scan <= firstBlock.size - 16) {
            val ts = parseUInt32(firstBlock, scan, ByteOrderMode.LITTLE_ENDIAN)
            if (ts in 631152000L..946684800L) {
                val dt = LocalDateTime.ofInstant(Instant.ofEpochSecond(epoch2000 + ts), ZoneOffset.UTC)
                val matchesTypeGrid = when (type) {
                    ImArchiveType.HOURLY -> dt.minute == 0 && dt.second == 0
                    ImArchiveType.DAILY -> dt.hour == 12 && dt.minute == 0 && dt.second == 0
                    ImArchiveType.MONTHLY -> dt.dayOfMonth == 1 && dt.hour == 12 && dt.minute == 0 && dt.second == 0
                    else -> true
                }
                val isChronological = firstValidDt == null ||
                        (!dt.isAfter(firstValidDt) && dt.isAfter(firstValidDt.minusYears(2)))

                if (matchesTypeGrid && !dt.isAfter(nowPlus1Day) && isChronological) {
                    if (firstValidDt == null) firstValidDt = dt
                    recordOffsets.add(scan)
                    scan += minValidRecLen - 4
                    continue
                }
            }
            scan += 1
        }

        if (recordOffsets.isEmpty()) {
            recordOffsets.add(0)
        }

        val toEmit = minOf(depth, recordOffsets.size)
        var emittedCount = 0

        for (r in 0 until toEmit) {
            val base = recordOffsets[r]
            val nextBase = recordOffsets.getOrNull(r + 1) ?: firstBlock.size
            val recBytesLen = nextBase - base

            if (r < recordOffsets.size - 1 && recBytesLen < minValidRecLen) {
                ProtocolLogger.log("Пропущена неполная запись #$r (${recBytesLen}B < ${minValidRecLen}B)")
                continue
            }

            val tsRaw = parseUInt32(firstBlock, base, ByteOrderMode.LITTLE_ENDIAN)
            val dt = runCatching {
                LocalDateTime.ofInstant(Instant.ofEpochSecond(epoch2000 + tsRaw), ZoneOffset.UTC)
            }.getOrElse { LocalDateTime.now().minusDays(r.toLong()) }

            val map = linkedMapOf<String, Float>()
            val maxSlotsInRec = ((recBytesLen - 4) / 4).coerceAtLeast(0)
            val chCount = minOf(activeChannels.size, maxSlotsInRec)

            for (c in 0 until chCount) {
                val fOff = base + 4 + c * 4
                if (fOff + 4 <= nextBase) {
                    val rawUInt = parseUInt32(firstBlock, fOff, byteOrder)
                    val v = parseFloat(firstBlock, fOff, byteOrder)
                    val clean = when {
                        rawUInt == 0L -> 0f
                        v.isFinite() && abs(v) in 1e-5f..1e5f -> v
                        else -> 0f
                    }
                    map[activeChannels[c].symbol] = clean
                }
            }
            emittedCount++
            emit(ArchiveRow(recordNumber = emittedCount, timestamp = dt, values = map))
        }
    }

    companion object {
        private fun reorder(b: ByteArray, off: Int, mode: ByteOrderMode): ByteArray {
            if (mode == ByteOrderMode.BIG_ENDIAN) {
                return byteArrayOf(b[off], b[off + 1], b[off + 2], b[off + 3])
            }
            if (mode == ByteOrderMode.WORD_SWAP) {
                return byteArrayOf(b[off + 2], b[off + 3], b[off], b[off + 1])
            }
            if (mode == ByteOrderMode.LITTLE_ENDIAN) {
                return byteArrayOf(b[off + 3], b[off + 2], b[off + 1], b[off])
            }
            return byteArrayOf(b[off + 1], b[off], b[off + 3], b[off + 2])
        }
        fun parsePicFloat(b: ByteArray, off: Int, mode: ByteOrderMode): Float {
            val std = parseFloat(b, off, mode)
            return if (std.isFinite()) std / 2.0f else std
        }
        fun parseFloat(b: ByteArray, off: Int, mode: ByteOrderMode): Float =
            ByteBuffer.wrap(reorder(b, off, mode)).order(ByteOrder.BIG_ENDIAN).float
        fun parseUInt32(b: ByteArray, off: Int, mode: ByteOrderMode): Long =
            ByteBuffer.wrap(reorder(b, off, mode)).order(ByteOrder.BIG_ENDIAN).int.toLong() and 0xFFFFFFFFL
    }
}
