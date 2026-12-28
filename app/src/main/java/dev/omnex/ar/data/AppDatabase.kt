/*
 * OMNEX AR — local persistence.
 * Room stores completed matches (history + career totals); DataStore stores lightweight
 * preferences. Neither touches the network, and offline play never requires an account.
 */
package dev.omnex.ar.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase

@Entity(tableName = "matches")
data class MatchRecord(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val mode: String,
    val cyanScore: Int,
    val magentaScore: Int,
    val soloScore: Int,
    val myKills: Int,
    val myDeaths: Int,
    val durationSeconds: Int,
    val trackingKind: String,
    val playedAtMillis: Long,
)

@Dao
interface MatchDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(record: MatchRecord): Long

    @Query("SELECT * FROM matches ORDER BY playedAtMillis DESC LIMIT :limit")
    suspend fun recent(limit: Int = 20): List<MatchRecord>

    @Query("SELECT COUNT(*) FROM matches")
    suspend fun count(): Int

    @Query("SELECT COALESCE(SUM(myKills), 0) FROM matches")
    suspend fun totalKills(): Int

    @Query("SELECT COALESCE(SUM(myDeaths), 0) FROM matches")
    suspend fun totalDeaths(): Int
}

@Database(entities = [MatchRecord::class], version = 1, exportSchema = true)
abstract class AppDatabase : RoomDatabase() {
    abstract fun matchDao(): MatchDao

    companion object {
        @Volatile
        private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "lightwars.db",
                ).fallbackToDestructiveMigration().build().also { instance = it }
            }
    }
}
