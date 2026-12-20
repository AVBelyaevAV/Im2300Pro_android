package ru.prom.im2300pro.data.local

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation

@Entity(tableName = "facilities")
data class FacilityEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val address: String = "",
    val contractNumber: String = ""
)

@Entity(
    tableName = "devices",
    foreignKeys = [
        ForeignKey(
            entity = FacilityEntity::class,
            parentColumns = ["id"],
            childColumns = ["facilityId"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [Index("facilityId")]
)
data class DeviceEntity(
    @PrimaryKey val serialNumber: String,
    val facilityId: Long? = null,
    val modelCode: String,
    val firmwareVersion: String,
    val modbusAddress: Int,
    val byteOrderName: String,
    val epochBaseYear: Int,
    val channelsJson: String,
    val lastSyncEpoch: Long
)

@Entity(
    tableName = "archive_records",
    primaryKeys = ["deviceSerial", "archiveType", "timestampEpoch", "recordNumber"],
    foreignKeys = [
        ForeignKey(
            entity = DeviceEntity::class,
            parentColumns = ["serialNumber"],
            childColumns = ["deviceSerial"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("deviceSerial")]
)
data class ArchiveRecordEntity(
    val deviceSerial: String,
    val archiveType: String,
    val recordNumber: Int,
    val timestampEpoch: Long,
    val valuesJson: String,
    val eventText: String? = null
)

data class DeviceWithFacility(
    @Embedded val device: DeviceEntity,
    @Relation(parentColumn = "facilityId", entityColumn = "id")
    val facility: FacilityEntity?
)
