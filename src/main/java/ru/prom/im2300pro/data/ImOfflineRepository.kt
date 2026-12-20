package ru.prom.im2300pro.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import ru.prom.im2300pro.data.local.ArchiveRecordEntity
import ru.prom.im2300pro.data.local.DeviceEntity
import ru.prom.im2300pro.data.local.DeviceWithFacility
import ru.prom.im2300pro.data.local.FacilityEntity
import ru.prom.im2300pro.data.local.ImDao
import ru.prom.im2300pro.protocol.ArchiveRow
import ru.prom.im2300pro.protocol.ByteOrderMode
import ru.prom.im2300pro.protocol.ChannelInfo
import ru.prom.im2300pro.protocol.DevicePassport
import ru.prom.im2300pro.protocol.EpochMode
import ru.prom.im2300pro.protocol.ImArchiveType
import ru.prom.im2300pro.protocol.ImChannelKind
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlin.math.abs

data class ChannelComparisonResult(
    val symbol: String,
    val description: String,
    val unit: String,
    val isIntegral: Boolean,
    val samplesCountA: Int,
    val samplesCountB: Int,
    val valueA: Double,
    val valueB: Double,
    val delta: Double,
    val deltaPercent: Double
)

class ImOfflineRepository(private val dao: ImDao) {

    fun observeFacilities(): Flow<List<FacilityEntity>> = dao.observeFacilities()

    fun observeSavedDevices(): Flow<List<DeviceWithFacility>> = dao.observeDevicesWithFacilities()

    suspend fun saveFacility(facility: FacilityEntity): Long = withContext(Dispatchers.IO) {
        dao.upsertFacility(facility)
    }

    suspend fun findOrCreateFacility(name: String, address: String): Long = withContext(Dispatchers.IO) {
        val existing = dao.getFacilityByName(name)
        existing?.id ?: dao.upsertFacility(FacilityEntity(name = name, address = address))
    }

    suspend fun assignDeviceToFacility(serial: String, facilityId: Long?) = withContext(Dispatchers.IO) {
        dao.assignDeviceToFacility(serial, facilityId)
    }

    suspend fun findInstalledPassportByAddress(address: Int): DevicePassport? = withContext(Dispatchers.IO) {
        val entity = dao.getDeviceByAddress(address) ?: return@withContext null
        val restored = restorePassportFromEntity(entity)
        if (restored.channels.isEmpty()) null else restored
    }

    suspend fun saveOrUpdatePassport(passport: DevicePassport, modbusAddr: Int) = withContext(Dispatchers.IO) {
        val existing = dao.getDeviceBySerial(passport.serialNumber)
        val channelsArr = JSONArray()
        passport.channels.forEach { ch ->
            channelsArr.put(
                JSONObject().apply {
                    put("index", ch.index)
                    put("symbol", ch.symbol)
                    put("description", ch.description)
                    put("unit", ch.unit)
                    put("kind", ch.kind.name)
                    put("slotIndex", ch.slotIndex)
                    put("archiveSlotIndex", ch.archiveSlotIndex)
                }
            )
        }
        dao.upsertDevice(
            DeviceEntity(
                serialNumber = passport.serialNumber,
                facilityId = existing?.facilityId,
                modelCode = passport.modelCode,
                firmwareVersion = passport.firmwareVersion,
                modbusAddress = modbusAddr,
                byteOrderName = passport.byteOrder.name,
                epochBaseYear = passport.epochMode.baseYear,
                channelsJson = channelsArr.toString(),
                lastSyncEpoch = Instant.now().epochSecond
            )
        )
    }

    fun restorePassportFromEntity(entity: DeviceEntity): DevicePassport {
        val channels = ArrayList<ChannelInfo>()
        val arr = JSONArray(entity.channelsJson)
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val idx = obj.getInt("index")
            val kindName = obj.optString("kind", ImChannelKind.INSTANT_FLOAT.name)
            val kind = runCatching { ImChannelKind.valueOf(kindName) }
                .getOrDefault(ImChannelKind.INSTANT_FLOAT)
            channels.add(
                ChannelInfo(
                    index = idx,
                    symbol = obj.getString("symbol"),
                    description = obj.optString("description", ""),
                    unit = obj.optString("unit", ""),
                    kind = kind,
                    slotIndex = obj.optInt("slotIndex", idx - 1),
                    archiveSlotIndex = obj.optInt("archiveSlotIndex", idx - 1)
                )
            )
        }
        return DevicePassport(
            serialNumber = entity.serialNumber,
            modelCode = entity.modelCode,
            firmwareVersion = entity.firmwareVersion,
            byteOrder = runCatching { ByteOrderMode.valueOf(entity.byteOrderName) }
                .getOrDefault(ByteOrderMode.LITTLE_ENDIAN),
            epochMode = if (entity.epochBaseYear == 1970) EpochMode.EPOCH_1970 else EpochMode.EPOCH_2000,
            channels = channels,
            encodingAutoDetected = true,
            detectionNote = "Паспорт из БД (${channels.size} кан.)"
        )
    }

    suspend fun clearArchive(serial: String, type: ImArchiveType) = withContext(Dispatchers.IO) {
        dao.deleteArchiveForDevice(serial, type.name)
    }

    suspend fun saveArchiveRecords(serial: String, type: ImArchiveType, rows: List<ArchiveRow>) =
        withContext(Dispatchers.IO) {
            if (rows.isEmpty()) return@withContext
            val entities = rows.map { row ->
                val arr = JSONArray()
                row.values.forEach { (k, v) ->
                    if (v.isFinite()) arr.put(JSONArray().put(k).put(v.toDouble()))
                }
                ArchiveRecordEntity(
                    deviceSerial = serial,
                    archiveType = type.name,
                    recordNumber = row.recordNumber,
                    timestampEpoch = row.timestamp.toEpochSecond(ZoneOffset.UTC),
                    valuesJson = arr.toString(),
                    eventText = row.eventText
                )
            }
            dao.upsertArchiveRecords(entities)
        }

    private fun parseValues(jsonStr: String): LinkedHashMap<String, Float> {
        val map = linkedMapOf<String, Float>()
        val trimmed = jsonStr.trim()
        if (trimmed.startsWith("[")) {
            val arr = JSONArray(trimmed)
            for (i in 0 until arr.length()) {
                val pair = arr.getJSONArray(i)
                map[pair.getString(0)] = pair.optDouble(1, 0.0).toFloat()
            }
        } else {
            val obj = JSONObject(trimmed)
            obj.keys().forEach { key -> map[key] = obj.optDouble(key, 0.0).toFloat() }
        }
        return map
    }

    fun observeOfflineArchive(serial: String, type: ImArchiveType): Flow<List<ArchiveRow>> =
        dao.observeArchive(serial, type.name).map { list ->
            list.map { entity ->
                ArchiveRow(
                    recordNumber = entity.recordNumber,
                    timestamp = LocalDateTime.ofEpochSecond(entity.timestampEpoch, 0, ZoneOffset.UTC),
                    values = parseValues(entity.valuesJson),
                    eventText = entity.eventText
                )
            }
        }

    private val counterPrefixes = listOf("Go", "Gm", "Gn", "Wt", "Ge")
    private val incrementPrefixes = listOf("dGo", "dGm", "dGn", "dQt")

    private fun metric(values: List<Double>, symbol: String): Double {
        if (values.isEmpty()) return 0.0
        return when {
            incrementPrefixes.any { symbol.startsWith(it) } -> values.sum()
            counterPrefixes.any { symbol.startsWith(it) } -> values.last() - values.first()
            else -> values.average()
        }
    }

    private fun isIntegralSymbol(symbol: String): Boolean =
        incrementPrefixes.any { symbol.startsWith(it) } || counterPrefixes.any { symbol.startsWith(it) }

    suspend fun compareDevicesOrPeriods(
        serialA: String,
        periodA: Pair<LocalDateTime, LocalDateTime>? = null,
        serialB: String,
        periodB: Pair<LocalDateTime, LocalDateTime>? = null,
        archiveType: ImArchiveType
    ): List<ChannelComparisonResult> = withContext(Dispatchers.IO) {
        val devA = dao.getDeviceBySerial(serialA) ?: return@withContext emptyList()
        val devB = dao.getDeviceBySerial(serialB) ?: return@withContext emptyList()

        val minA = dao.getMinTimestamp(serialA, archiveType.name)
        val maxA = dao.getMaxTimestamp(serialA, archiveType.name)
        val minB = dao.getMinTimestamp(serialB, archiveType.name)
        val maxB = dao.getMaxTimestamp(serialB, archiveType.name)
        if (minA == null || maxA == null || minB == null || maxB == null) {
            return@withContext emptyList()
        }

        val rangeA = periodA ?: (LocalDateTime.ofEpochSecond(minA, 0, ZoneOffset.UTC) to
                LocalDateTime.ofEpochSecond(maxA, 0, ZoneOffset.UTC))
        val rangeB = periodB ?: (LocalDateTime.ofEpochSecond(minB, 0, ZoneOffset.UTC) to
                LocalDateTime.ofEpochSecond(maxB, 0, ZoneOffset.UTC))

        val recordsA = dao.getRecordsInPeriod(
            serialA, archiveType.name,
            rangeA.first.toEpochSecond(ZoneOffset.UTC), rangeA.second.toEpochSecond(ZoneOffset.UTC)
        )
        val recordsB = dao.getRecordsInPeriod(
            serialB, archiveType.name,
            rangeB.first.toEpochSecond(ZoneOffset.UTC), rangeB.second.toEpochSecond(ZoneOffset.UTC)
        )
        if (recordsA.isEmpty() && recordsB.isEmpty()) return@withContext emptyList()

        val channelsA = restorePassportFromEntity(devA).channels.associateBy { it.symbol }
        val channelsB = restorePassportFromEntity(devB).channels.associateBy { it.symbol }
        val allSymbols = (channelsA.keys + channelsB.keys).toList()
        val parsedA = recordsA.map { parseValues(it.valuesJson) }
        val parsedB = recordsB.map { parseValues(it.valuesJson) }
        allSymbols.mapNotNull { symbol ->
            val info = channelsA[symbol] ?: channelsB[symbol] ?: return@mapNotNull null
            val valsA = parsedA.mapNotNull { it[symbol]?.toDouble() }
            val valsB = parsedB.mapNotNull { it[symbol]?.toDouble() }
            if (valsA.isEmpty() && valsB.isEmpty()) return@mapNotNull null
            val metricA = metric(valsA, symbol)
            val metricB = metric(valsB, symbol)
            val delta = metricB - metricA
            val percent = if (abs(metricA) > 1e-6) (delta / metricA) * 100.0 else 0.0
            ChannelComparisonResult(
                symbol = symbol,
                description = info.description,
                unit = info.unit,
                isIntegral = isIntegralSymbol(symbol),
                samplesCountA = valsA.size,
                samplesCountB = valsB.size,
                valueA = metricA,
                valueB = metricB,
                delta = delta,
                deltaPercent = percent
            )
        }
    }
}