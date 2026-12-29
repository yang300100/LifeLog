package com.lifelog.camera.ui.report

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lifelog.camera.ai.AnalysisManager
import com.lifelog.camera.data.local.entity.ActivityLabelEntity
import com.lifelog.camera.data.repository.VideoRepository
import com.lifelog.camera.util.TimeUtils
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import java.security.MessageDigest
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.util.*
import javax.inject.Inject

@HiltViewModel
class ReportViewModel @Inject constructor(
    private val repository: VideoRepository,
    private val analysisManager: AnalysisManager,
    @ApplicationContext context: Context
) : ViewModel() {

    data class DailyReport(
        val date: String,
        val summary: String,
        val activities: List<ActivityLabelEntity>
    )

    private val reportPrefs = context.getSharedPreferences("daily_ai_reports", Context.MODE_PRIVATE)

    private fun fingerprint(labels: List<ActivityLabelEntity>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        // Length-prefixed canonical elements prevent concatenation ambiguities.
        labels.sortedWith(compareBy({ it.timestamp }, { it.clipId }, { it.id })).forEach { label ->
            listOf(label.clipId.toString(), label.timestamp.toString(), label.category,
                label.behavior, label.description, label.confidence.toString()).forEach { value ->
                val bytes = value.toByteArray(Charsets.UTF_8)
                digest.update(bytes.size.toString().toByteArray(Charsets.UTF_8))
                digest.update(0.toByte())
                digest.update(bytes)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    val report = MutableStateFlow<DailyReport?>(null)
    val isAnalyzing = MutableStateFlow(false)
    val analysisState = MutableStateFlow<String?>(null)
    val unanalyzedCount = MutableStateFlow(0)

    init {
        viewModelScope.launch {
            unanalyzedCount.value = analysisManager.getUnanalyzedCount()
            loadTodayReport()
        }
    }

    fun runAnalysis() {
        if (isAnalyzing.value) return
        isAnalyzing.value = true

        analysisManager.runAnalysis { state ->
            analysisState.value = when (state) {
                is AnalysisManager.AnalysisState.Idle -> null
                is AnalysisManager.AnalysisState.Extracting ->
                    "提取关键帧... ${state.current}/${state.total}"
                is AnalysisManager.AnalysisState.Analyzing ->
                    "AI 分析中..."
                is AnalysisManager.AnalysisState.Done -> {
                    isAnalyzing.value = false
                    loadTodayReport()
                    "分析完成: ${state.activities} 个活动"
                }
                is AnalysisManager.AnalysisState.Error -> {
                    isAnalyzing.value = false
                    "错误: ${state.msg}"
                }
            }
        }
    }

    fun generateReport() {
        if (isAnalyzing.value) return
        isAnalyzing.value = true
        viewModelScope.launch {
            analysisState.value = "生成日报中..."
            try {
                val (start, end) = TimeUtils.getTodayRange()
                val labels = repository.getLabelsByDate(start, end)
                val result = analysisManager.generateDailyReport(labels)
                val summary = result.getOrThrow()
                check(summary.isNotBlank()) { "AI 返回空日报" }
                // Persist before reporting success. Keep the exact label snapshot fingerprint
                // so newly added activities never silently invalidate an existing AI report.
                withContext(Dispatchers.IO) {
                    check(reportPrefs.edit().putString("summary_$start", summary)
                        .putString("labels_$start", fingerprint(labels)).commit()) { "日报保存失败" }
                }
                refreshTodayReport()
                analysisState.value = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                analysisState.value = "日报生成失败: ${e.message}"
            } finally {
                isAnalyzing.value = false
            }
        }
    }

    private fun loadTodayReport() {
        viewModelScope.launch { refreshTodayReport() }
    }

    private suspend fun refreshTodayReport() {
        val (start, end) = TimeUtils.getTodayRange()
        val labels = repository.getLabelsByDate(start, end)
        val persisted = withContext(Dispatchers.IO) {
            reportPrefs.getString("summary_$start", null) to reportPrefs.getString("labels_$start", null)
        }
        val cached = persisted.first
        val summary = when {
            cached != null && persisted.second != fingerprint(labels) ->
                "$cached\n\n（活动记录已有变化，可重新生成日报。）"
            cached != null -> cached
            labels.isNotEmpty() -> buildLocalSummary(labels)
            else -> null
        }
        report.value = summary?.let {
            DailyReport(
                date = TimeUtils.formatDate(Calendar.getInstance().apply { timeInMillis = start }),
                summary = it,
                activities = labels
            )
        }
        unanalyzedCount.value = analysisManager.getUnanalyzedCount()
    }

    private fun buildLocalSummary(labels: List<ActivityLabelEntity>): String {
        if (labels.isEmpty()) return "暂无今日活动记录。"
        val sb = StringBuilder("我今天")
        val seen = mutableSetOf<String>()
        labels.forEach { label ->
            val time = TimeUtils.formatTime(label.timestamp)
            val desc = label.description
            if (seen.add(desc)) {
                sb.append(" ${time}${desc}，")
            }
        }
        sb.append("以上就是今天的活动摘要。")
        return sb.toString()
    }
}
