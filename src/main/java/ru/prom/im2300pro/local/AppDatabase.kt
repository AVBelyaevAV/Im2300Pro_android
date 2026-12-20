package ru.prom.im2300pro.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.RoomDatabase.JournalMode
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [FacilityEntity::class, DeviceEntity::class, ArchiveRecordEntity::class],
    version = 2,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun imDao(): ImDao   // <-- единственный абстрактный метод, возвращает ImDao (НЕ Unit)

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `archive_records_new` (
                        `deviceSerial` TEXT NOT NULL,
                        `archiveType` TEXT NOT NULL,
                        `recordNumber` INTEGER NOT NULL,
                        `timestampEpoch` INTEGER NOT NULL,
                        `valuesJson` TEXT NOT NULL,
                        `eventText` TEXT,
                        PRIMARY KEY(`deviceSerial`, `archiveType`, `timestampEpoch`, `recordNumber`),
                        FOREIGN KEY(`deviceSerial`) REFERENCES `devices`(`serialNumber`)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT OR IGNORE INTO `archive_records_new`
                        (`deviceSerial`, `archiveType`, `recordNumber`, `timestampEpoch`, `valuesJson`, `eventText`)
                    SELECT `deviceSerial`, `archiveType`, `recordNumber`, `timestampEpoch`, `valuesJson`, `eventText`
                    FROM `archive_records`
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE `archive_records`")
                db.execSQL("ALTER TABLE `archive_records_new` RENAME TO `archive_records`")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_archive_records_deviceSerial` ON `archive_records` (`deviceSerial`)"
                )
            }
        }

        fun getInstance(context: Context): AppDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "im2300_pro_enterprise.db"
                )
                    .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { INSTANCE = it }
            }
    }
}