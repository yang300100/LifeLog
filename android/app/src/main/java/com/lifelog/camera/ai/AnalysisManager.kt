package com.lifelog.camera.ai

import com.lifelog.camera.data.local.entity.ActivityLabelEntity
import com.lifelog.camera.data.local.entity.CharacterStatsEntity
import com.lifelog.camera.data.local.entity.DiscoveredSkillEntity
import com.lifelog.camera.data.local.entity.SkillProficiencyEntity
import com.lifelog.camera.data.local.entity.VideoClipEntity
import com.lifelog.camera.data.repository.VideoRepository
import com.lifelog.camera.util.CrashLogger
import com.lifelog.camera.util.TimeUtils
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AnalysisManager @Inject constructor(
    private val repository: VideoRepository,
    private val keyframeExtractor: KeyframeExtractor,
    private val aiClient: AIClient,
    private val apiPreferences: ApiPreferences
) {
    companion object {
        private const val TAG = "AnalysisMgr"
        private const val BATCH_SIZE = 10
        private const val SKILL_COOLDOWN = 30 * 60 * 1000L
    }

    sealed class AnalysisState {
        data object Idle : AnalysisState()
        data class Extracting(val current: Int, val total: Int) : AnalysisState()
        data object Analyzing : AnalysisState()
        data class Done(val activities: Int) : AnalysisState()
        data class Error(val msg: String) : AnalysisState()
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var job: Job? = null
    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()
    private val _lastResult = MutableStateFlow<AnalysisState?>(null)
    val lastResult: StateFlow<AnalysisState?> = _lastResult.asStateFlow()

    suspend fun getUnanalyzedCount(): Int =
        repository.getUnanalyzedClips(Int.MAX_VALUE).size

    /** One in-flight job across UI and foreground service. */
    @Synchronized
    private fun launchAnalysis(
        onState: (AnalysisState) -> Unit,
        block: suspend (AIClient.ApiConfig, (AnalysisState) -> Unit) -> Unit
    ) {
        if (job?.isActive == true) {
            onState(AnalysisState.Error("分析正在进行中，请稍后重试"))
            return
        }
        _isRunning.value = true
        _lastResult.value = null
        val notify = safeStateCallback(onState)
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val config = apiPreferences.get()
                if (!config.isValid) {
                    notify(AnalysisState.Error("请先配置 API"))
                    return@launch
                }
                block(config, notify)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger.w(TAG, "分析失败: ${e.javaClass.simpleName}")
                notify(AnalysisState.Error("分析失败，请稍后重试"))
            } finally {
                _isRunning.value = false
            }
        }
        job?.start()
    }

    fun runAnalysis(onState: (AnalysisState) -> Unit = {}) =
        launchAnalysis(onState) { config, notify ->
            val clips = repository.getUnanalyzedClips(Int.MAX_VALUE)
            runPipeline(clips, config, notify, rpg = false, limit = BATCH_SIZE)
        }

    fun analyzeSingleClip(clipId: Long, onState: (AnalysisState) -> Unit = {}) =
        launchAnalysis(onState) { config, notify ->
            val clip = repository.getClipById(clipId)
            if (clip == null) notify(AnalysisState.Error("视频不存在"))
            else runPipeline(listOf(clip), config, notify, rpg = false)
        }

    /** Analyze pending RPG clips independently of diary mode. */
    fun runRpgAnalysis(onState: (AnalysisState) -> Unit = {}) =
        launchAnalysis(onState) { config, notify ->
            runPipeline(repository.getRpgUnanalyzedClips(Int.MAX_VALUE), config, notify, rpg = true, limit = BATCH_SIZE)
        }

    /** Reanalysis is incremental: already applied RPG events must never grant XP again. */
    fun reanalyzeAllRpg(onState: (AnalysisState) -> Unit = {}) =
        launchAnalysis(onState) { config, notify ->
            val clips = repository.getRpgUnanalyzedClips(Int.MAX_VALUE)
            runPipeline(clips, config, notify, rpg = true, limit = BATCH_SIZE)
        }

    fun reanalyzeAll(onState: (AnalysisState) -> Unit = {}) =
        launchAnalysis(onState) { config, notify ->
            val (start, end) = TimeUtils.getTodayRange()
            // Keep existing labels and flags intact until each replacement succeeds.
            runPipeline(repository.getTodayClips(start, end).filterNot { it.sourceDeleted }, config, notify, rpg = false)
        }

    private fun makeInput(clip: VideoClipEntity): AIClient.VideoInput? {
        val file = File(clip.localPath)
        if (!file.isFile || file.length() <= 0L) return null
        return if (file.extension.equals("mp4", ignoreCase = true)) {
            AIClient.VideoInput.VideoFile(file.absolutePath)
        } else {
            val frames = keyframeExtractor.readAllFrames(file)
            if (frames.isEmpty() || frames.any { it.isEmpty() }) null
            else AIClient.VideoInput.Frames(frames)
        }
    }

    private suspend fun runPipeline(
        clips: List<VideoClipEntity>,
        config: AIClient.ApiConfig,
        notify: (AnalysisState) -> Unit,
        rpg: Boolean,
        limit: Int = Int.MAX_VALUE
    ) {
        // A request contains exactly one clip: malformed, missing or extra results can
        // never shift the mapping of later videos. Limit actual requests, not stale files.
        var attempted = 0
        var completed = 0
        var failed = 0
        for ((idx, clip) in clips.sortedWith(compareBy({ it.capturedAt }, { it.id })).withIndex()) {
            if (attempted >= limit) break
            if (rpg && repository.hasRpgAnalysis(clip.id)) continue
            notify(AnalysisState.Extracting(idx + 1, clips.size))
            try {
                val input = makeInput(clip)
                if (input == null) {
                    failed++
                    continue
                }
                attempted++
                notify(AnalysisState.Analyzing)
                val time = TimeUtils.formatTime(clip.capturedAt)
                if (rpg) {
                    val result = singleValidResult(
                        aiClient.analyzeRpg(listOf(input), listOf(time), config).getOrThrow()
                    ) { it.activity.isNotBlank() }
                    if (result == null) {
                        failed++
                        continue
                    }
                    if (commitRpg(clip, result)) completed++
                } else {
                    val result = singleValidResult(
                        aiClient.analyzeActivity(listOf(input), listOf(time), config).getOrThrow()
                    ) { it.description.isNotBlank() && it.confidence.isFinite() && it.confidence in 0f..1f }
                    if (result == null) {
                        failed++
                        continue
                    }
                    if (commitDiary(clip, result)) completed++
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed++
                CrashLogger.w(TAG, "clip ${clip.id} 分析失败: ${e.javaClass.simpleName}")
            }
        }
        if (failed > 0) {
            notify(AnalysisState.Error("已完成 ${completed} 条，${failed} 条未成功（原记录保留，可重试）"))
        } else {
            notify(AnalysisState.Done(completed))
        }
    }

    private suspend fun commitDiary(clip: VideoClipEntity, result: AIClient.ActivityResult): Boolean =
        repository.inTransaction {
            val current = repository.getClipById(clip.id) ?: return@inTransaction false
            if (!File(current.localPath).isFile) return@inTransaction false
            // Timestamp is from the local capture record, never a model prediction.
            repository.replaceLabels(clip.id, listOf(ActivityLabelEntity(
                clipId = clip.id, timestamp = current.capturedAt,
                category = result.category, behavior = result.behavior,
                description = result.description, confidence = result.confidence
            )))
            repository.markAnalyzed(listOf(clip.id))
            true
        }

    private suspend fun commitRpg(clip: VideoClipEntity, result: RpgAnalysisResult): Boolean =
        repository.inTransaction {
            val current = repository.getClipById(clip.id) ?: return@inTransaction false
            if (!File(current.localPath).isFile || repository.hasRpgAnalysis(clip.id)) return@inTransaction false
            val latest = repository.getLatestCharacterStats()
            val stats = result.stats
            fun adjust(value: Int?, delta: Int): Int = ((value ?: 50) + delta.coerceIn(-100, 100)).coerceIn(10, 100)
            repository.saveCharacterStats(CharacterStatsEntity(
                timestamp = current.capturedAt, clipId = clip.id,
                hp = adjust(latest?.hp, stats.hp), mp = adjust(latest?.mp, stats.mp),
                mood = adjust(latest?.mood, stats.mood), mastery = adjust(latest?.mastery, stats.mastery)
            ))
            val now = System.currentTimeMillis()
            RpgAnalyzer.mergeSkillGains(listOf(result)).values.filter { it.name.isNotBlank() }.forEach { skill ->
                val existing = repository.getSkillByName(skill.name)
                val gain = skill.expGain.coerceIn(0, 100)
                if (existing == null) {
                    repository.upsertSkill(SkillProficiencyEntity(
                        skillName = skill.name, displayName = skill.display, exp = gain,
                        practiceMinutes = 2, lastExpGainAt = now, lastUsedAt = now
                    ))
                } else {
                    val canGainExp = now - existing.lastExpGainAt >= SKILL_COOLDOWN
                    repository.upsertSkill(existing.copy(
                        exp = (existing.exp.toLong() + if (canGainExp) gain else 0).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                        displayName = skill.display.ifBlank { existing.displayName },
                        practiceMinutes = (existing.practiceMinutes.toLong() + 2).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                        lastExpGainAt = if (canGainExp) now else existing.lastExpGainAt,
                        lastUsedAt = now
                    ))
                }
            }
            val knownSkills = repository.getTodayDiscoveredSkills(TimeUtils.getDayStart(), TimeUtils.getDayEnd())
                .map { it.skillName }.toMutableSet()
            result.newSkills.filter { it.isNotBlank() }.distinct().forEach { name ->
                if (knownSkills.add(name)) repository.insertDiscoveredSkill(DiscoveredSkillEntity(
                    skillName = name, displayName = name, discoveredAt = now, clipId = clip.id
                ))
            }
            // The diary label is richer; never replace its existing result with RPG output.
            if (!current.analyzed) repository.replaceLabels(clip.id, listOf(ActivityLabelEntity(
                clipId = clip.id, timestamp = current.capturedAt, category = result.category,
                behavior = result.activity.lowercase().replace(" ", "_"),
                description = result.activity, confidence = 0.8f
            )))
            // This durable marker, stats, XP and labels commit together or roll back.
            repository.markRpgAnalyzed(clip.id)
            true
        }

    private fun safeStateCallback(original: (AnalysisState) -> Unit): (AnalysisState) -> Unit = { state ->
        _lastResult.value = state
        _isRunning.value = state !is AnalysisState.Done && state !is AnalysisState.Error
        try { original(state) } catch (e: Exception) {
            CrashLogger.w(TAG, "状态回调异常: ${e.javaClass.simpleName}")
        }
    }

    suspend fun generateDailyReport(): Result<String> {
        val (start, end) = TimeUtils.getTodayRange()
        return generateDailyReport(repository.getLabelsByDate(start, end))
    }

    suspend fun generateDailyReport(labels: List<ActivityLabelEntity>): Result<String> {
        val config = apiPreferences.get()
        if (!config.isValid) return Result.failure(Exception("请先配置 API"))
        if (labels.isEmpty()) return Result.success("暂无今日活动记录。")
        val activities = labels.sortedBy { it.timestamp }.map { label ->
            AIClient.ActivityResult(
                TimeUtils.formatTime(label.timestamp), label.category, label.behavior, label.description, label.confidence
            )
        }
        return aiClient.generateReport(activities, config)
    }
}
