package com.lifelog.camera.data.local

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import com.lifelog.camera.data.local.entity.CharacterStatsEntity

@RunWith(AndroidJUnit4::class)
class Migration3To4Test {
    @Test fun preservesExistingDiaryMediaAndRpgAndOrdersNewSnapshots() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val name = "lifelog-v3-migration-test.db"
        context.deleteDatabase(name)
        val path = context.getDatabasePath(name)
        path.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(path, null).use { old ->
            old.execSQL("CREATE TABLE video_clips (id INTEGER NOT NULL PRIMARY KEY, fileName TEXT NOT NULL, capturedAt INTEGER NOT NULL, fileSize INTEGER NOT NULL, durationMs INTEGER NOT NULL, localPath TEXT NOT NULL, syncedAt INTEGER NOT NULL, analyzed INTEGER NOT NULL)")
            old.execSQL("CREATE TABLE activity_labels (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, clipId INTEGER NOT NULL, timestamp INTEGER NOT NULL, category TEXT NOT NULL, behavior TEXT NOT NULL, description TEXT NOT NULL, confidence REAL NOT NULL)")
            old.execSQL("CREATE TABLE character_stats (timestamp INTEGER NOT NULL PRIMARY KEY, hp INTEGER NOT NULL, mp INTEGER NOT NULL, mood INTEGER NOT NULL, mastery INTEGER NOT NULL, clipId INTEGER NOT NULL)")
            old.execSQL("CREATE TABLE skill_proficiency (skillName TEXT NOT NULL PRIMARY KEY, displayName TEXT NOT NULL, exp INTEGER NOT NULL, practiceMinutes INTEGER NOT NULL, lastExpGainAt INTEGER NOT NULL, lastUsedAt INTEGER NOT NULL)")
            old.execSQL("CREATE TABLE discovered_skills (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, skillName TEXT NOT NULL, displayName TEXT NOT NULL, discoveredAt INTEGER NOT NULL, clipId INTEGER NOT NULL)")
            old.execSQL("INSERT INTO video_clips VALUES(101,'clip_000101.mjpg',1000,124,5000,'/test/disposable',2000,1)")
            old.execSQL("INSERT INTO activity_labels VALUES(1,101,1000,'work','coding','fixture',0.9)")
            old.execSQL("INSERT INTO character_stats VALUES(1000,41,42,43,44,101)")
            old.execSQL("INSERT INTO skill_proficiency VALUES('coding','Coding',77,12,1000,1000)")
            old.execSQL("INSERT INTO discovered_skills VALUES(1,'coding','Coding',1000,101)")
            old.version = 3
        }
        val db = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(AppDatabase.MIGRATION_3_4)
            .build()
        try {
            val clip = db.videoClipDao().getById(101)!!
            assertEquals("/test/disposable", clip.localPath)
            assertTrue(clip.analyzed)
            assertTrue(clip.captureTimeEstimated)
            assertFalse(clip.sourceDeleted)
            assertEquals("fixture", db.activityLabelDao().getByClipId(101).single().description)
            assertTrue(db.videoClipDao().hasRpgAnalysis(101))
            assertEquals(77, db.skillProficiencyDao().getByName("coding")!!.exp)
            assertEquals(41, db.characterStatsDao().getLatest()!!.hp)
            db.characterStatsDao().insert(CharacterStatsEntity(1000, 49, 42, 43, 44, 102))
            db.characterStatsDao().insert(CharacterStatsEntity(900, 51, 42, 43, 44, 103))
            assertEquals(51, db.characterStatsDao().getLatest()!!.hp)
            assertEquals(3, db.characterStatsDao().getByDateRange(0, 2000).size)
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }
}
