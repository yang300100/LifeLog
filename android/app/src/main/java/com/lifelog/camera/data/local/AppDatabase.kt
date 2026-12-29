package com.lifelog.camera.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.lifelog.camera.data.local.entity.RpgAppliedClipEntity
import com.lifelog.camera.data.local.entity.VideoClipEntity
import com.lifelog.camera.data.local.entity.ActivityLabelEntity
import com.lifelog.camera.data.local.entity.CharacterStatsEntity
import com.lifelog.camera.data.local.entity.SkillProficiencyEntity
import com.lifelog.camera.data.local.entity.DiscoveredSkillEntity

@Database(
    entities = [
        VideoClipEntity::class,
        ActivityLabelEntity::class,
        CharacterStatsEntity::class,
        SkillProficiencyEntity::class,
        DiscoveredSkillEntity::class,
        RpgAppliedClipEntity::class
    ],
    version = 4,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun videoClipDao(): VideoClipDao
    abstract fun activityLabelDao(): ActivityLabelDao
    abstract fun characterStatsDao(): CharacterStatsDao
    abstract fun skillProficiencyDao(): SkillProficiencyDao
    abstract fun discoveredSkillDao(): DiscoveredSkillDao

    companion object {
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Historical rows did not record timestamp provenance.
                db.execSQL("ALTER TABLE video_clips ADD COLUMN captureTimeEstimated INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE video_clips ADD COLUMN sourceDeleted INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE TABLE IF NOT EXISTS rpg_applied_clips (clipId INTEGER NOT NULL PRIMARY KEY)")
                // Existing per-clip character snapshots are proof of earlier application.
                db.execSQL("INSERT OR IGNORE INTO rpg_applied_clips (clipId) SELECT DISTINCT clipId FROM character_stats WHERE clipId != 0")
                // Preserve all historical snapshots, then track new snapshots by application order.
                db.execSQL("CREATE TABLE character_stats_new (timestamp INTEGER NOT NULL, hp INTEGER NOT NULL, mp INTEGER NOT NULL, mood INTEGER NOT NULL, mastery INTEGER NOT NULL, clipId INTEGER NOT NULL, id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL)")
                db.execSQL("INSERT INTO character_stats_new (timestamp,hp,mp,mood,mastery,clipId) SELECT timestamp,hp,mp,mood,mastery,clipId FROM character_stats ORDER BY timestamp ASC")
                db.execSQL("DROP TABLE character_stats")
                db.execSQL("ALTER TABLE character_stats_new RENAME TO character_stats")
            }
        }
    }
}
