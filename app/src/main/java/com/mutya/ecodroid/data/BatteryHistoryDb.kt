package com.mutya.ecodroid.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "battery_records")
data class BatteryRecord(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestampMillis: Long,
    val soc: Int,
    val wattsIn: Int,
    val wattsOut: Int,
    val remainMinutes: Int,
)

@Dao
abstract class BatteryHistoryDao {
    @Insert
    abstract suspend fun insert(record: BatteryRecord)

    @Query("SELECT * FROM battery_records WHERE timestampMillis >= :sinceMillis ORDER BY timestampMillis ASC, id ASC")
    abstract fun getRecordsSince(sinceMillis: Long): Flow<List<BatteryRecord>>

    @Query("SELECT * FROM battery_records ORDER BY timestampMillis DESC, id DESC LIMIT 1")
    abstract suspend fun getLatestRecord(): BatteryRecord?

    @Query("DELETE FROM battery_records WHERE timestampMillis < :cutoffMillis")
    abstract suspend fun deleteOlderThan(cutoffMillis: Long)

    @Transaction
    open suspend fun recordAndPrune(record: BatteryRecord) {
        val latest = getLatestRecord()
        if (latest == null || record.timestampMillis - latest.timestampMillis >= TWO_MINUTES_MILLIS) {
            insert(record)
        }
        deleteOlderThan(record.timestampMillis - THIRTY_DAYS_MILLIS)
    }

    private companion object {
        const val TWO_MINUTES_MILLIS = 2 * 60 * 1000L
        const val THIRTY_DAYS_MILLIS = 30 * 24 * 60 * 60 * 1000L
    }
}

@Database(entities = [BatteryRecord::class], version = 1, exportSchema = false)
abstract class BatteryHistoryDb : RoomDatabase() {
    abstract fun batteryHistoryDao(): BatteryHistoryDao

    companion object {
        @Volatile
        private var instance: BatteryHistoryDb? = null

        fun getInstance(context: Context): BatteryHistoryDb =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    BatteryHistoryDb::class.java,
                    "battery_history.db",
                ).build().also { instance = it }
            }
    }
}
