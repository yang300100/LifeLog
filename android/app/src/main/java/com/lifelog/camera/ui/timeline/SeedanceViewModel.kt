package com.lifelog.camera.ui.timeline

import android.content.Context
import android.util.Base64
import android.media.MediaMetadataRetriever
import android.media.MediaExtractor
import android.media.MediaFormat
import com.lifelog.camera.media.MjpegTranscoder
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lifelog.camera.ai.seedance.*
import com.lifelog.camera.data.local.CompanionStorage
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

@HiltViewModel
class SeedanceViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val storage: CompanionStorage,
    private val transcoder: MjpegTranscoder
) : ViewModel() {
    companion object { private val globalRunning = java.util.concurrent.atomic.AtomicBoolean(false) }
    private val preferences = runCatching { SeedancePreferences(context) }.getOrNull()
    private val client = SeedanceClient()
    private val resultDir = File(context.filesDir, "seedance-videos").apply { mkdirs() }
    val state = MutableStateFlow("请选择视频及角色参考图")
    val busy = MutableStateFlow(false)
    val pending = MutableStateFlow(preferences?.pendingId())
    val results = MutableStateFlow<List<File>>(emptyList())
    val prepared = MutableStateFlow<File?>(null)
    val preparedSource = MutableStateFlow<String?>(null)
    val uploadedReference = MutableStateFlow<String?>(null)
    private val tempDir = File(context.cacheDir, "seedance-prepared").apply {
        mkdirs()
        listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86400000L }?.forEach { it.delete() }
    }

    fun resetPrepared() { if (!busy.value) { prepared.value = null; preparedSource.value = null; uploadedReference.value = null } }

    fun prepare(scenePath: String, durationMs: Int) {
        if (busy.value) return
        prepared.value = null
        preparedSource.value = null
        uploadedReference.value = null
        runJob {
            state.value = "正在准备合规视频…"
            val file = withContext(Dispatchers.IO) {
                val source = File(scenePath)
                if (source.extension.equals("mjpg", true)) {
                    require(durationMs in 2000..15000) { "Seedance 2.0 需要 2–15 秒参考视频" }
                    val result = File(tempDir, "seedance-${java.util.UUID.randomUUID()}.mp4")
                    try {
                        check(transcoder.transcode(source, result, durationMs, targetFps = 24, maxDimension = 1280)) { "视频转换失败" }
                        validateVideo(result)
                        result
                    } catch (e: Exception) { result.delete(); throw e }
                } else {
                    validateVideo(source)
                    source
                }
            }
            prepared.value = file
            preparedSource.value = scenePath
            state.value = "已准备参考视频。现在可导出或上传到已授权存储。"
        }
    }

    private fun validateVideo(file: File) {
        require(file.isFile && file.length() in 13L..(200L * 1024 * 1024)) { "视频不存在或超过 200 MB" }
        require(file.extension.equals("mp4", true)) { "请选择 MP4 视频" }
        val extractor = MediaExtractor()
        val retriever = MediaMetadataRetriever()
        try {
            extractor.setDataSource(file.absolutePath)
            retriever.setDataSource(file.absolutePath)
            val format = (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }
                .firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                ?: throw IllegalArgumentException("没有视频轨道")
            val fps = if (format.containsKey(MediaFormat.KEY_FRAME_RATE)) format.getInteger(MediaFormat.KEY_FRAME_RATE)
                else {
                    val frames = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toLongOrNull() ?: 0L
                    val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    if (ms <= 0) 0 else (frames * 1000 / ms).toInt()
                }
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val w = format.getInteger(MediaFormat.KEY_WIDTH)
            val h = format.getInteger(MediaFormat.KEY_HEIGHT)
            require(duration in 2000L..15000L && fps in 24..60) { "视频需为 2–15 秒、24–60 FPS" }
            require(w in 300..6000 && h in 300..6000 && w.toDouble()/h in 0.4..2.5 &&
                w.toLong()*h in 407696L..8295044L) { "视频分辨率不符合 Seedance 2.0 要求" }
            require(format.getString(MediaFormat.KEY_MIME) in listOf("video/avc", "video/hevc")) { "仅支持 H.264/H.265 视频" }
        } finally { extractor.release(); retriever.release() }
    }

    fun uploadPrepared(putUrl: String, getUrl: String) {
        val source = prepared.value ?: return
        if (busy.value) return
        uploadedReference.value = null
        runJob {
            require(putUrl.startsWith("https://") && SeedanceProtocol.isVideoReference(putUrl) &&
                getUrl.startsWith("https://") && SeedanceProtocol.isVideoReference(getUrl)) { "请输入 HTTPS PUT / GET 签名链接" }
            val put = java.net.URI(putUrl)
            val get = java.net.URI(getUrl)
            require(put.host.equals(get.host, ignoreCase = true) && put.port == get.port && put.rawPath == get.rawPath) {
                "PUT 和 GET 网址须对应同一存储对象"
            }
            withContext(Dispatchers.IO) { validateVideo(source) }
            state.value = "上传已授权存储…"
            client.uploadVideo(putUrl, source)
            uploadedReference.value = getUrl
            state.value = "上传完成；请确认下方素材链接，然后提交生成。"
        }
    }

    private var job: Job? = null

    init { refresh() }
    fun config() = preferences?.config() ?: SeedanceConfig("", "", "")
    fun refs(): List<File> = storage.getCharacterRefFiles()
    fun refresh() {
        if (!busy.value) pending.value = preferences?.pendingId()
        results.value = resultDir.listFiles()?.filter { it.extension == "mp4" && it.length() > 12 }
            ?.sortedByDescending { it.lastModified() } ?: emptyList()
    }

    fun saveConfig(config: SeedanceConfig) {
        runCatching { checkNotNull(preferences) { "设备安全存储不可用" }.save(config) }
            .onSuccess { state.value = "Seedance 配置已保存" }
            .onFailure { state.value = "无法安全保存配置" }
    }

    fun submit(config: SeedanceConfig, video: String, refs: List<File>, prompt: String) {
        refresh()
        if (busy.value || pending.value != null) return
        val prefs = preferences ?: run { state.value = "设备安全存储不可用"; return }
        runJob {
            require(SeedanceProtocol.isVideoReference(video)) { "请输入 HTTPS 视频链接或 asset:// 素材 ID" }
            require(refs.size in 1..9) { "请选择 1–9 张角色参考图" }
            val images = withContext(Dispatchers.IO) {
                require(refs.sumOf { it.length() } <= 24L * 1024 * 1024) { "参考图总大小请小于 24 MB" }
                refs.map { f ->
                    require(f.isFile && f.length() > 0) { "参考图无法读取" }
                    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeFile(f.absolutePath, bounds)
                    require(bounds.outWidth in 300..6000 && bounds.outHeight in 300..6000 &&
                        bounds.outWidth.toDouble() / bounds.outHeight in 0.4..2.5) {
                        "参考图尺寸不符合平台要求（300–6000 px、宽高比 0.4–2.5）"
                    }
                    val mime = when (bounds.outMimeType) {
                        "image/png" -> "png"
                        "image/jpeg" -> "jpeg"
                        else -> throw IllegalArgumentException("参考图需为 PNG 或 JPEG")
                    }
                    "data:image/$mime;base64," + Base64.encodeToString(f.readBytes(), Base64.NO_WRAP)
                }
            }
            state.value = "正在创建任务，请勿重复提交…"
            val result = client.submit(config, video.trim(), images, prompt)
            pending.value = result.id
            prefs.savePending(result.id, config.baseUrl.trim().trimEnd('/'))
            poll(config, result.id)
        }
    }

    fun resume(config: SeedanceConfig) {
        refresh()
        val id = pending.value ?: return
        if (busy.value) return
        if (preferences?.pendingBase() != config.baseUrl.trim().trimEnd('/')) {
            state.value = "请恢复任务创建时的 API 地址"; return
        }
        runJob { poll(config, id) }
    }

    /** Cancels local polling only. The provider may continue and bill the task. */
    fun pause() {
        job?.cancel()
        state.value = "已停止本地等待，平台任务可能仍在运行"
    }
    private fun runJob(block: suspend () -> Unit) {
        if (!globalRunning.compareAndSet(false, true)) {
            state.value = "已有融合视频任务正在运行，请稍后查看"
            return
        }
        busy.value = true
        job = viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: IllegalArgumentException) { state.value = e.message ?: "输入无效" }
            catch (e: Exception) {
                // Never expose response bodies/URLs or credentials.
                state.value = "操作未完成；请检查配置或网络。若提交中断，请先在平台检查任务，避免重复计费。"
            } finally { busy.value = false; globalRunning.set(false) }
        }
    }
    private suspend fun poll(config: SeedanceConfig, id: String) {
        repeat(120) {
            val task = client.query(config, id)
            when (task.status) {
                "succeeded" -> {
                    state.value = "生成完成，正在下载"
                    client.download(task.videoUrl ?: error("缺少结果"), File(resultDir, "$id.mp4"))
                    preferences?.clearPending()
                    pending.value = null
                    refresh()
                    state.value = "融合视频已保存"
                    return
                }
                "failed", "cancelled", "expired", "canceled" -> {
                    preferences?.clearPending()
                    pending.value = null
                    state.value = "平台任务已结束（${task.status}），请检查素材和模型配置"
                    return
                }
                "queued" -> state.value = "平台排队中…"
                "running" -> state.value = "正在生成融合视频…"
                else -> { state.value = "平台任务状态未识别；可稍后继续查询"; return }
            }
            delay(15_000)
        }
        state.value = "等待超时；任务 ID 已保存，可继续查询"
    }

    fun remove(file: File) {
        if (file.parentFile == resultDir && file.extension == "mp4") file.delete()
        refresh()
    }
}
