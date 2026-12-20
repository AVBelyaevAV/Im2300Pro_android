package ru.prom.im2300pro.data.local

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface ImDao {

    @Upsert
    suspend fun upsertFacility(facility: FacilityEntity): Long

    @Delete
    suspend fun deleteFacility(facility: FacilityEntity)

    @Query("SELECT * FROM facilities ORDER BY name ASC")
    fun observeFacilities(): Flow<List<FacilityEntity>>

    @Query("SELECT * FROM facilities WHERE name = :name LIMIT 1")
    suspend fun getFacilityByName(name: String): FacilityEntity?

    @Upsert
    suspend fun upsertDevice(device: DeviceEntity)

    @Query("SELECT * FROM devices WHERE serialNumber = :serial LIMIT 1")
    suspend fun getDeviceBySerial(serial: String): DeviceEntity?

    @Query("SELECT * FROM devices WHERE modbusAddress = :address ORDER BY lastSyncEpoch DESC LIMIT 1")
    suspend fun getDeviceByAddress(address: Int): DeviceEntity?

    @Transaction
    @Query("SELECT * FROM devices ORDER BY lastSyncEpoch DESC")
    fun observeDevicesWithFacilities(): Flow<List<DeviceWithFacility>>

    @Query("UPDATE devices SET facilityId = :facilityId WHERE serialNumber = :serial")
    suspend fun assignDeviceToFacility(serial: String, facilityId: Long?)

    @Upsert
    suspend fun upsertArchiveRecords(records: List<ArchiveRecordEntity>)

    @Query("DELETE FROM archive_records WHERE deviceSerial = :serial AND archiveType = :type")
    suspend fun deleteArchiveForDevice(serial: String, type: String)

    @Query(
        """
        SELECT * FROM archive_records
        WHERE deviceSerial = :serial AND archiveType = :type
        ORDER BY timestampEpoch DESC
        """
    )
    fun observeArchive(serial: String, type: String): Flow<List<ArchiveRecordEntity>>

    @Query(
        """
        SELECT * FROM archive_records
        WHERE deviceSerial = :serial
          AND archiveType = :type
          AND timestampEpoch BETWEEN :fromEpoch AND :toEpoch
        ORDER BY timestampEpoch ASC
        """
    )
    suspend fun getRecordsInPeriod(
        serial: String,
        type: String,
        fromEpoch: Long,
        toEpoch: Long
    ): List<ArchiveRecordEntity>

    @Query("SELECT MIN(timestampEpoch) FROM archive_records WHERE deviceSerial = :serial AND archiveType = :type")
    suspend fun getMinTimestamp(serial: String, type: String): Long?

    @Query("SELECT MAX(timestampEpoch) FROM archive_records WHERE deviceSerial = :serial AND archiveType = :type")
    suspend fun getMaxTimestamp(serial: String, type: String): Long?
}
