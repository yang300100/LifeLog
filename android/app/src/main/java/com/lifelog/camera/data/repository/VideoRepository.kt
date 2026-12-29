package com.lifelog.camera.data.repository

import androidx.room.withTransaction
import com.lifelog.camera.data.local.AppDatabase
import com.lifelog.camera.data.local.StorageDayStats
import com.lifelog.camera.data.local.entity.VideoClipEntity
import com.lifelog.camera.data.local.entity.ActivityLabelEntity
import com.lifelog.camera.data.local.entity.CharacterStatsEntity
import com.lifelog.camera.data.local.entity.SkillProficiencyEntity
import com.lifelog.camera.data.local.entity.DiscoveredSkillEntity
import com.lifelog.camera.data.local.entity.RpgAppliedClipEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class VideoRepository @Inject constructor(
    private val db: AppDatabase,
    private val videoDir: File
) {
    private val clipDao = db.videoClipDao()
    private val labelDao = db.activityLabelDao()
    private val phoneIdLock = Mutex()
    private var lastReservedPhoneId = 0L

    suspend fun <T> inTransaction(block: suspend () -> T): T = db.withTransaction { block() }

    /** Phone-generated clips use negative IDs; camera IDs stay positive. */
    suspend fun allocatePhoneClipId(): Long = phoneIdLock.withLock {
        lastReservedPhoneId = minOf(lastReservedPhoneId, clipDao.getMinPhoneId() ?: 0L) - 1L
        lastReservedPhoneId
    }

    /** Commit only once; caller must reject an existing row for a different source. */
    suspend fun registerSyncedClipIfAbsent(clip: VideoClipEntity): Boolean = db.withTransaction {
        if (clipDao.insertIfAbsent(clip) != -1L) true
        else clipDao.getById(clip.id)?.let { it.localPath == clip.localPath && it.fileName == clip.fileName && it.fileSize == clip.fileSize } == true
    }

    suspend fun replaceLabels(clipId: Long, labels: List<ActivityLabelEntity>) = db.withTransaction {
        require(labels.all { it.clipId == clipId })
        labelDao.deleteByClipId(clipId)
        labelDao.insertAll(labels)
    }

    suspend fun hasRpgAnalysis(clipId: Long): Boolean = clipDao.hasRpgAnalysis(clipId)

    suspend fun getRpgUnanalyzedClips(limit: Int): List<VideoClipEntity> = clipDao.getRpgUnanalyzedClips(limit)

    suspend fun markRpgAnalyzed(clipId: Long) {
        clipDao.markRpgApplied(RpgAppliedClipEntity(clipId))
    }

    // ── 视频片段 ──

    fun getAllClipsFlow(): Flow<List<VideoClipEntity>> = clipDao.getAllFlow()

    suspend fun getMaxId(): Long = clipDao.getMaxId() ?: 0

    suspend fun saveClip(clip: VideoClipEntity) = clipDao.insert(clip)

    suspend fun saveClips(clips: List<VideoClipEntity>) = clipDao.insertAll(clips)

    suspend fun getClipsByDate(dayStartMs: Long, dayEndMs: Long): List<VideoClipEntity> =
        clipDao.getByDateRange(dayStartMs, dayEndMs)

    /** 获取今日全部视频（含已分析），用于重新分析 */
    suspend fun getTodayClips(dayStartMs: Long, dayEndMs: Long): List<VideoClipEntity> =
        clipDao.getTodayClips(dayStartMs, dayEndMs)

    /** 重置视频的分析状态 */
    suspend fun resetAnalyzed(ids: List<Long>) = clipDao.resetAnalyzed(ids)

    /** 删除视频：文件 + MJPEG预览 + 标签 + 数据库记录 */
    suspend fun getClipById(id: Long): VideoClipEntity? = clipDao.getById(id)

    suspend fun deleteClip(clipId: Long, localPath: String) {
        deleteSourceFilesOnly(listOf(clipId))
        db.withTransaction {
            labelDao.deleteByClipId(clipId)
            clipDao.deleteById(clipId)
        }
    }

    // ── 存储管理 ──

    private fun sourceFiles(clip: VideoClipEntity): Set<File> {
        val base = clip.localPath.removeSuffix(".mjpg").removeSuffix(".mp4")
        return setOf(File("$base.mjpg"), File("$base.mp4"))
    }

    /** Physical bytes of both original and playback derivative. DB size is historical metadata. */
    suspend fun getClipSourceBytes(clip: VideoClipEntity): Long = withContext(Dispatchers.IO) {
        sourceFiles(clip).sumOf { if (it.isFile) it.length() else 0L }
    }

    suspend fun getStorageStatsByDay(): List<StorageDayStats> = withContext(Dispatchers.IO) {
        val zone = ZoneId.systemDefault()
        clipDao.getAll().groupBy { Instant.ofEpochMilli(it.capturedAt).atZone(zone).toLocalDate().toString() }
            .map { (date, clips) ->
                StorageDayStats(date, clips.flatMap { sourceFiles(it) }.toSet().sumOf { if (it.isFile) it.length() else 0L }, clips.size)
            }.sortedByDescending { it.dateStr }
    }

    suspend fun getClipsInRange(start: Long, end: Long): List<VideoClipEntity> =
        clipDao.getClipsInRange(start, end)

    /** Remove actual local sources but retain diary and analysis records. Missing is not a failure. */
    suspend fun deleteSourceFilesOnly(clipIds: List<Long>): Int = withContext(Dispatchers.IO) {
        var deleted = 0
        val failures = mutableListOf<String>()
        for (id in clipIds.distinct()) {
            val clip = clipDao.getById(id) ?: continue
            var changed = false
            for (file in sourceFiles(clip)) {
                if (file.exists()) {
                    if (file.delete()) changed = true
                    else if (file.exists()) failures += file.name
                }
            }
            if (sourceFiles(clip).none { it.exists() }) clipDao.markSourceDeleted(id)
            if (changed) deleted++
        }
        if (failures.isNotEmpty()) throw IOException("部分文件未能删除：${failures.joinToString()}")
        deleted
    }

    suspend fun getTotalStorageBytes(): Long = getStorageStatsByDay().sumOf { it.totalBytes }

    // ── AI 分析 ──

    suspend fun getUnanalyzedClips(limit: Int = 10) = clipDao.getUnanalyzed(limit)

    suspend fun markAnalyzed(ids: List<Long>) = clipDao.markAnalyzed(ids)

    suspend fun saveLabels(labels: List<ActivityLabelEntity>) = labelDao.insertAll(labels)

    suspend fun getLabelsByDate(dayStartMs: Long, dayEndMs: Long): List<ActivityLabelEntity> =
        labelDao.getByDateRange(dayStartMs, dayEndMs)

    fun getLabelsByDateFlow(dayStartMs: Long, dayEndMs: Long): Flow<List<ActivityLabelEntity>> =
        labelDao.getByDateRangeFlow(dayStartMs, dayEndMs)

    // ── 文件存储 ──

    fun getVideoFile(fileName: String): File = File(videoDir, fileName)

    fun getVideoDir(): File = videoDir

    /** 用精确时间戳回填旧记录的 capturedAt（同步后拿到固件给的 age 时调用） */
    suspend fun fixTimestamps(capturedAtMap: Map<Long, Long>) {
        capturedAtMap.forEach { (id, ts) ->
            try { clipDao.updateCapturedAt(id, ts) } catch (_: Exception) {}
        }
    }

    // ── RPG 模式 ──

    suspend fun saveCharacterStats(stats: CharacterStatsEntity) =
        db.characterStatsDao().insert(stats)

    suspend fun getLatestCharacterStats(): CharacterStatsEntity? =
        db.characterStatsDao().getLatest()

    fun getLatestStatsFlow(): Flow<CharacterStatsEntity?> =
        db.characterStatsDao().getLatestFlow()

    fun getTodayStatsFlow(start: Long, end: Long): Flow<List<CharacterStatsEntity>> =
        db.characterStatsDao().getTodayStatsFlow(start, end)

    suspend fun getSkillByName(name: String): SkillProficiencyEntity? =
        db.skillProficiencyDao().getByName(name)

    suspend fun upsertSkill(skill: SkillProficiencyEntity) =
        db.skillProficiencyDao().upsert(skill)

    suspend fun deleteSkill(skillName: String) =
        db.skillProficiencyDao().deleteByName(skillName)

    fun getAllSkillsFlow(): Flow<List<SkillProficiencyEntity>> =
        db.skillProficiencyDao().getAllFlow()

    suspend fun getTodayDiscoveredSkills(start: Long, end: Long): List<DiscoveredSkillEntity> =
        db.discoveredSkillDao().getTodayDiscovered(start, end)

    fun getTodayDiscoveredSkillsFlow(start: Long, end: Long): Flow<List<DiscoveredSkillEntity>> =
        db.discoveredSkillDao().getTodayDiscoveredFlow(start, end)

    suspend fun insertDiscoveredSkill(skill: DiscoveredSkillEntity) =
        db.discoveredSkillDao().insert(skill)
}
