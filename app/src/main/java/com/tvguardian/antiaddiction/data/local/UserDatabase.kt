package com.tvguardian.antiaddiction.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction

@Entity(tableName = "quiz_session")
data class QuizSessionEntity(
    @PrimaryKey(autoGenerate = true) val sessionId: Long = 0,
    val subjectCode: String,
    val grade: Int,
    val policyVersion: Int,
    val state: String, // ACTIVE, COMPLETED
    val createdAtEpochMs: Long,
    val completedAtEpochMs: Long? = null,
    val seed: Long
)

@Entity(
    tableName = "quiz_session_question",
    indices = [Index(value = ["sessionId", "sequenceNo"], unique = true)]
)
data class QuizSessionQuestionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    val questionId: Long,
    val sequenceNo: Int,
    val optionOrderCsv: String,
    val state: String, // PENDING, CORRECT, WRONG, TIMEOUT
    val selectedOptionId: Long? = null,
    val answeredAtEpochMs: Long? = null,
    val deadlineElapsedMs: Long = 0L
)

@Entity(tableName = "mistake_entry")
data class MistakeEntryEntity(
    @PrimaryKey val questionId: Long,
    val firstWrongAtEpochMs: Long,
    val lastWrongAtEpochMs: Long,
    val wrongCount: Int,
    val sourceType: String
)

@Entity(tableName = "review_run")
data class ReviewRunEntity(
    @PrimaryKey val weekKey: String,
    val startedAtEpochMs: Long,
    val completedAtEpochMs: Long? = null,
    val state: String // ACTIVE, COMPLETED
)

@Entity(
    tableName = "time_ledger",
    indices = [Index(value = ["eventType", "sourceId"], unique = true)]
)
data class TimeLedgerEntity(
    @PrimaryKey(autoGenerate = true) val ledgerId: Long = 0,
    val eventType: String,
    val deltaSeconds: Int,
    val sourceId: String,
    val eventAtEpochMs: Long,
    val dayKey: String
)

@Entity(tableName = "watch_session")
data class WatchSessionEntity(
    @PrimaryKey val watchId: String,
    val startedAtEpochMs: Long,
    val deadlineEpochMs: Long,
    val initialSeconds: Int,
    val state: String, // ACTIVE, EXPIRED, FINALIZED, SUSPENDED_BY_PARENT
    val targetPackage: String?,
    val mode: String
)

@Entity(tableName = "parent_config")
data class ParentConfigEntity(
    @PrimaryKey val configKey: String,
    val value: String,
    val updatedAtEpochMs: Long
)

@Dao
interface QuizDao {
    @Insert
    suspend fun insertSession(session: QuizSessionEntity): Long

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSessionQuestions(items: List<QuizSessionQuestionEntity>)

    @Query("SELECT * FROM quiz_session WHERE state = 'ACTIVE' ORDER BY createdAtEpochMs DESC LIMIT 1")
    suspend fun findActiveSession(): QuizSessionEntity?

    @Query("SELECT * FROM quiz_session WHERE state = 'ACTIVE' AND subjectCode = :subjectCode AND grade = :grade ORDER BY createdAtEpochMs DESC LIMIT 1")
    suspend fun findActiveSessionFor(subjectCode: String, grade: Int): QuizSessionEntity?

    @Query("SELECT * FROM quiz_session_question WHERE sessionId = :sessionId ORDER BY sequenceNo ASC")
    suspend fun getSessionQuestions(sessionId: Long): List<QuizSessionQuestionEntity>

    @Query(
        """
        UPDATE quiz_session_question
        SET state = :newState, selectedOptionId = :selectedOptionId, answeredAtEpochMs = :answeredAt
        WHERE id = :rowId AND state = 'PENDING'
        """
    )
    suspend fun commitAnswerIfPending(
        rowId: Long,
        newState: String,
        selectedOptionId: Long?,
        answeredAt: Long
    ): Int

    @Query("UPDATE quiz_session SET state = 'COMPLETED', completedAtEpochMs = :completedAt WHERE sessionId = :sessionId")
    suspend fun markSessionCompleted(sessionId: Long, completedAt: Long)
}

@Dao
interface MistakeDao {
    @Query("SELECT * FROM mistake_entry ORDER BY lastWrongAtEpochMs DESC")
    suspend fun getAllMistakes(): List<MistakeEntryEntity>

    @Query("SELECT COUNT(*) FROM mistake_entry")
    suspend fun countMistakes(): Int

    @Query("SELECT * FROM mistake_entry WHERE questionId = :questionId LIMIT 1")
    suspend fun findById(questionId: Long): MistakeEntryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: MistakeEntryEntity)

    @Query("DELETE FROM mistake_entry WHERE questionId = :questionId")
    suspend fun deleteByQuestionId(questionId: Long)

    @Transaction
    suspend fun recordWrong(questionId: Long, nowEpochMs: Long, sourceType: String) {
        val existing = findById(questionId)
        if (existing == null) {
            upsert(
                MistakeEntryEntity(
                    questionId = questionId,
                    firstWrongAtEpochMs = nowEpochMs,
                    lastWrongAtEpochMs = nowEpochMs,
                    wrongCount = 1,
                    sourceType = sourceType
                )
            )
        } else {
            upsert(
                existing.copy(
                    lastWrongAtEpochMs = nowEpochMs,
                    wrongCount = existing.wrongCount + 1,
                    sourceType = sourceType
                )
            )
        }
    }
}

@Dao
interface LedgerAndWatchDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertLedgerIdempotent(entry: TimeLedgerEntity): Long

    @Query("SELECT COALESCE(SUM(deltaSeconds), 0) FROM time_ledger WHERE dayKey = :dayKey")
    suspend fun sumDayBalance(dayKey: String): Int

    @Query("SELECT COALESCE(SUM(deltaSeconds), 0) FROM time_ledger WHERE dayKey = :dayKey AND eventType = 'ANSWER_REWARD'")
    suspend fun sumDayRewards(dayKey: String): Int

    @Query("SELECT COUNT(*) FROM time_ledger WHERE eventType = 'SATURDAY_REVIEW_PENALTY' AND sourceId = :sourceId")
    suspend fun countPenaltyBySource(sourceId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertWatchSession(session: WatchSessionEntity)

    @Query("SELECT * FROM watch_session WHERE state = 'ACTIVE' ORDER BY startedAtEpochMs DESC LIMIT 1")
    suspend fun findActiveWatchSession(): WatchSessionEntity?

    @Query("UPDATE watch_session SET state = :state WHERE watchId = :watchId")
    suspend fun updateWatchSessionState(watchId: String, state: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertReviewRun(run: ReviewRunEntity)

    @Query("SELECT * FROM review_run WHERE weekKey = :weekKey LIMIT 1")
    suspend fun findReviewRun(weekKey: String): ReviewRunEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConfig(config: ParentConfigEntity)

    @Query("SELECT value FROM parent_config WHERE configKey = :key LIMIT 1")
    suspend fun getConfigValue(key: String): String?
}

@Database(
    entities = [
        QuizSessionEntity::class,
        QuizSessionQuestionEntity::class,
        MistakeEntryEntity::class,
        ReviewRunEntity::class,
        TimeLedgerEntity::class,
        WatchSessionEntity::class,
        ParentConfigEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class UserDatabase : RoomDatabase() {
    abstract fun quizDao(): QuizDao
    abstract fun mistakeDao(): MistakeDao
    abstract fun ledgerAndWatchDao(): LedgerAndWatchDao

    companion object {
        @Volatile
        private var instance: UserDatabase? = null

        fun getInstance(context: Context): UserDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    UserDatabase::class.java,
                    "tvguardian_user.db"
                ).build().also { instance = it }
            }
        }
    }
}
