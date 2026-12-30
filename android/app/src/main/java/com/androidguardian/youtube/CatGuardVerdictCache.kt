package com.androidguardian.youtube

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import uniffi.guardian_bridge.CatGuardVerdictDto
import java.util.concurrent.atomic.AtomicInteger

/**
 * Persistent 7-day SQLite cache for CatGuard video verdicts (matches bundle.json cache_ttl_secs = 604800).
 */
class CatGuardVerdictCache(
    context: Context,
    private val ttlSeconds: Long = DEFAULT_TTL_SECONDS
) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    private val writesSincePrune = AtomicInteger(0)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_VERDICTS (
                video_id TEXT PRIMARY KEY,
                block INTEGER NOT NULL,
                score REAL NOT NULL,
                reason TEXT NOT NULL,
                matched_rule TEXT,
                detected_language TEXT,
                was_translated INTEGER NOT NULL,
                cached_at_sec INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS $INDEX_CACHED_AT ON $TABLE_VERDICTS(cached_at_sec)")
    }

    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        runCatching {
            db.execSQL("CREATE INDEX IF NOT EXISTS $INDEX_CACHED_AT ON $TABLE_VERDICTS(cached_at_sec)")
        }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS $TABLE_VERDICTS")
        onCreate(db)
    }

    fun get(videoId: String, nowSec: Long = System.currentTimeMillis() / 1000L): CatGuardVerdictDto? {
        return runCatching {
            val db = readableDatabase
            db.query(
                TABLE_VERDICTS,
                arrayOf("block", "score", "reason", "matched_rule", "detected_language", "was_translated", "cached_at_sec"),
                "video_id = ?",
                arrayOf(videoId),
                null,
                null,
                null
            ).use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val cachedAt = cursor.getLong(6)
                if (nowSec - cachedAt > ttlSeconds) {
                    writableDatabase.delete(TABLE_VERDICTS, "video_id = ?", arrayOf(videoId))
                    return@use null
                }
                CatGuardVerdictDto(
                    block = cursor.getInt(0) != 0,
                    score = cursor.getFloat(1),
                    reason = cursor.getString(2),
                    matchedRule = if (cursor.isNull(3)) null else cursor.getString(3),
                    detectedLanguage = if (cursor.isNull(4)) null else cursor.getString(4),
                    wasTranslated = cursor.getInt(5) != 0
                )
            }
        }.getOrNull()
    }

    fun put(
        videoId: String,
        verdict: CatGuardVerdictDto,
        nowSec: Long = System.currentTimeMillis() / 1000L
    ) {
        runCatching {
            val db = writableDatabase
            val values = ContentValues().apply {
                put("video_id", videoId)
                put("block", if (verdict.block) 1 else 0)
                put("score", verdict.score)
                put("reason", verdict.reason)
                if (verdict.matchedRule != null) put("matched_rule", verdict.matchedRule) else putNull("matched_rule")
                if (verdict.detectedLanguage != null) put("detected_language", verdict.detectedLanguage) else putNull("detected_language")
                put("was_translated", if (verdict.wasTranslated) 1 else 0)
                put("cached_at_sec", nowSec)
            }
            db.insertWithOnConflict(TABLE_VERDICTS, null, values, SQLiteDatabase.CONFLICT_REPLACE)
            if (writesSincePrune.incrementAndGet() % PRUNE_EVERY_N_WRITES == 0) {
                db.delete(TABLE_VERDICTS, "cached_at_sec < ?", arrayOf((nowSec - ttlSeconds).toString()))
            }
        }
    }

    fun clearExpired(nowSec: Long = System.currentTimeMillis() / 1000L): Int {
        return runCatching {
            writableDatabase.delete(TABLE_VERDICTS, "cached_at_sec < ?", arrayOf((nowSec - ttlSeconds).toString()))
        }.getOrDefault(0)
    }

    companion object {
        const val DB_NAME = "catguard_verdicts.db"
        const val DB_VERSION = 1
        const val TABLE_VERDICTS = "verdicts"
        const val INDEX_CACHED_AT = "idx_verdicts_cached_at"
        const val PRUNE_EVERY_N_WRITES = 25
        const val DEFAULT_TTL_SECONDS = 604_800L // 7 days
    }
}
