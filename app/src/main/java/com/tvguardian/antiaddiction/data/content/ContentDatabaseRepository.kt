package com.tvguardian.antiaddiction.data.content

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.tvguardian.antiaddiction.domain.policy.QuestionType
import com.tvguardian.antiaddiction.domain.policy.SubjectCode
import com.tvguardian.antiaddiction.nativebridge.NativeCandidateDto
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

data class ContentOption(
    val optionId: Long,
    val text: String,
    val isCorrect: Boolean
)

data class ContentQuestion(
    val questionId: Long,
    val subjectCode: SubjectCode = SubjectCode.ENGLISH,
    val type: QuestionType,
    val gradeMin: Int,
    val gradeMax: Int,
    val stem: String,
    val explanation: String,
    val promptAudioPath: String,
    val options: List<ContentOption>
)

data class ContentVerificationStatus(
    val valid: Boolean,
    val contentVersion: String,
    val questionCount: Int,
    val message: String
)

class ContentDatabaseRepository(private val context: Context) {

    private val dbFile: File
        get() = File(context.filesDir, "content/content.db")

    fun installAndVerify(): ContentVerificationStatus {
        return try {
            val manifestText = context.assets.open("content/content_manifest.json")
                .bufferedReader()
                .use { it.readText() }
            val manifest = JSONObject(manifestText)
            val expectedSha = manifest.getString("databaseSha256")
            val version = manifest.getString("contentVersion")
            val expectedCount = manifest.getInt("questionCount")

            dbFile.parentFile?.mkdirs()
            if (!dbFile.exists() || sha256(dbFile) != expectedSha) {
                val tmp = File(dbFile.parentFile, "content.db.tmp")
                context.assets.open("content/content.db").use { input ->
                    tmp.outputStream().use { output -> input.copyTo(output) }
                }
                val actualSha = sha256(tmp)
                if (actualSha != expectedSha) {
                    tmp.delete()
                    return ContentVerificationStatus(
                        valid = false,
                        contentVersion = version,
                        questionCount = 0,
                        message = "Content DB SHA-256 verification failed"
                    )
                }
                if (dbFile.exists()) dbFile.delete()
                tmp.renameTo(dbFile)
            }

            ContentVerificationStatus(
                valid = true,
                contentVersion = version,
                questionCount = expectedCount,
                message = "Verified $version ($expectedCount questions)"
            )
        } catch (ex: Exception) {
            ContentVerificationStatus(
                valid = false,
                contentVersion = "unknown",
                questionCount = 0,
                message = ex.message ?: "Failed to install content database"
            )
        }
    }

    fun loadCandidatesForGrade(
        grade: Int,
        subject: SubjectCode = SubjectCode.ENGLISH
    ): List<NativeCandidateDto> {
        if (!dbFile.exists()) return emptyList()
        val db = SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READONLY)
        val result = ArrayList<NativeCandidateDto>()
        db.use { sqlite ->
            val qCursor = sqlite.rawQuery(
                """
                SELECT question_id, type_code, grade_min, grade_max
                FROM Question
                WHERE subject_code = ?
                  AND status = 'PUBLISHED'
                  AND grade_min <= ? AND grade_max >= ?
                """.trimIndent(),
                arrayOf(subject.code, grade.toString(), grade.toString())
            )
            qCursor.use { qc ->
                while (qc.moveToNext()) {
                    val qid = qc.getLong(0)
                    val type = QuestionType.fromCode(qc.getString(1)) ?: continue
                    val gmin = qc.getInt(2)
                    val gmax = qc.getInt(3)
                    val opts = ArrayList<Pair<Long, Boolean>>(4)
                    val oCursor = sqlite.rawQuery(
                        "SELECT option_id, is_correct FROM AnswerOption WHERE question_id = ?",
                        arrayOf(qid.toString())
                    )
                    oCursor.use { oc ->
                        while (oc.moveToNext()) {
                            opts.add(oc.getLong(0) to (oc.getInt(1) == 1))
                        }
                    }
                    result.add(
                        NativeCandidateDto(
                            questionId = qid,
                            type = type,
                            gradeMin = gmin,
                            gradeMax = gmax,
                            published = true,
                            recentlyUsed = false,
                            matchesTextbook = true,
                            options = opts
                        )
                    )
                }
            }
        }
        return result
    }

    fun loadQuestionById(questionId: Long): ContentQuestion? {
        if (!dbFile.exists()) return null
        val db = SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READONLY)
        db.use { sqlite ->
            val qCursor = sqlite.rawQuery(
                """
                SELECT q.question_id, q.subject_code, q.type_code, q.grade_min, q.grade_max, q.stem, q.explanation, a.relative_path
                FROM Question q
                LEFT JOIN AudioAsset a ON a.audio_id = q.prompt_audio_id
                WHERE q.question_id = ?
                LIMIT 1
                """.trimIndent(),
                arrayOf(questionId.toString())
            )
            qCursor.use { qc ->
                if (!qc.moveToFirst()) return null
                val subject = SubjectCode.fromCode(qc.getString(1) ?: "ENGLISH")
                val type = QuestionType.fromCode(qc.getString(2)) ?: return null
                val opts = ArrayList<ContentOption>(4)
                val oCursor = sqlite.rawQuery(
                    "SELECT option_id, option_text, is_correct FROM AnswerOption WHERE question_id = ?",
                    arrayOf(questionId.toString())
                )
                oCursor.use { oc ->
                    while (oc.moveToNext()) {
                        opts.add(
                            ContentOption(
                                optionId = oc.getLong(0),
                                text = oc.getString(1),
                                isCorrect = oc.getInt(2) == 1
                            )
                        )
                    }
                }
                return ContentQuestion(
                    questionId = qc.getLong(0),
                    subjectCode = subject,
                    type = type,
                    gradeMin = qc.getInt(3),
                    gradeMax = qc.getInt(4),
                    stem = qc.getString(5),
                    explanation = qc.getString(6),
                    promptAudioPath = qc.getString(7) ?: "",
                    options = opts
                )
            }
        }
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(16_384)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
