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

@Dao
interface CrownDao {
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
    entities = [LogEntry::class, QValue::class, ActionRecord::class, StatEntry::class],
    version = 1,
    exportSchema = false,
)
abstract class CrownDatabase : RoomDatabase() {
    abstract fun dao(): CrownDao

    companion object {
        fun create(ctx: Context): CrownDatabase =
            Room.databaseBuilder(ctx, CrownDatabase::class.java, "crown.db")
                .fallbackToDestructiveMigration()
                .allowMainThreadQueries()
                .build()
    }
}
