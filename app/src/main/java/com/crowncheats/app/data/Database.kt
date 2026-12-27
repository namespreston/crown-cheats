package com.crowncheats.app.data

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
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Entity(tableName = "logs")
data class LogEntry(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val time: Long,
    val level: String,
    val message: String,
)

/** One learned value per (game, screen context, grid cell/action). */
@Entity(tableName = "q_values", primaryKeys = ["game", "context", "action"])
data class QValue(
    val game: String,
    val context: String,
    val action: Int,
    val value: Float,
    val visits: Int,
)

/** Recorded gameplay: every action and its measured outcome, used for learning and review. */
@Entity(tableName = "action_records")
data class ActionRecord(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val time: Long,
    val game: String,
    val context: String,
    val action: Int,
    val reward: Float,
)

@Entity(tableName = "stats")
data class StatEntry(@PrimaryKey val key: String, val value: Long)

/** A close-button the user demonstrated: image template + where it was, so the AI can find it again. */
@Entity(tableName = "close_samples")
class CloseSample(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val game: String,
    val xFrac: Float,
    val yFrac: Float,
    val offX: Int,
    val offY: Int,
    val size: Int,
    val thumb: ByteArray,
    val cls: String,
    val isForeign: Boolean,
    val time: Long,
)

@Dao
interface CrownDao {
    @Insert fun insertSample(s: CloseSample)

    @Query("SELECT * FROM close_samples WHERE game = :game ORDER BY id DESC LIMIT 60")
    fun samples(game: String): List<CloseSample>

    @Query("DELETE FROM close_samples WHERE game = :game")
    fun deleteSamples(game: String)

    @Insert fun insertLog(e: LogEntry)

    @Query("DELETE FROM logs WHERE id NOT IN (SELECT id FROM logs ORDER BY id DESC LIMIT 500)")
    fun trimLogs()

    @Query("SELECT * FROM logs ORDER BY id DESC LIMIT 200")
    fun recentLogs(): List<LogEntry>

    @Insert(onConflict = OnConflictStrategy.REPLACE) fun upsertQ(q: QValue)

    @Query("SELECT * FROM q_values WHERE game = :game")
    fun qValues(game: String): List<QValue>

    @Insert fun insertAction(r: ActionRecord)

    @Query("DELETE FROM action_records WHERE id NOT IN (SELECT id FROM action_records ORDER BY id DESC LIMIT 5000)")
    fun trimActions()

    @Insert(onConflict = OnConflictStrategy.REPLACE) fun upsertStat(s: StatEntry)

    @Query("SELECT * FROM stats")
    fun allStats(): List<StatEntry>
}

@Database(
    entities = [LogEntry::class, QValue::class, ActionRecord::class, StatEntry::class, CloseSample::class],
    version = 2,
    exportSchema = false,
)
abstract class CrownDatabase : RoomDatabase() {
    abstract fun dao(): CrownDao

    companion object {
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `close_samples` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`game` TEXT NOT NULL, `xFrac` REAL NOT NULL, `yFrac` REAL NOT NULL, `offX` INTEGER NOT NULL, " +
                        "`offY` INTEGER NOT NULL, `size` INTEGER NOT NULL, `thumb` BLOB NOT NULL, `cls` TEXT NOT NULL, " +
                        "`isForeign` INTEGER NOT NULL, `time` INTEGER NOT NULL)"
                )
            }
        }

        fun create(ctx: Context): CrownDatabase =
            Room.databaseBuilder(ctx, CrownDatabase::class.java, "crown.db")
                .addMigrations(MIGRATION_1_2)
                .fallbackToDestructiveMigration()
                .allowMainThreadQueries()
                .build()
    }
}
