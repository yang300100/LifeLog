package com.lifelog.camera.ai.seedance

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

data class SeedanceConfig(val baseUrl: String, val apiKey: String, val model: String)

data class SeedanceTask(val id: String, val status: String, val videoUrl: String? = null)

object SeedanceProtocol {
    fun isVideoReference(value: String): Boolean =
        value.startsWith("asset://") && value.length > 8 ||
            runCatching { java.net.URI(value).let { it.scheme == "https" && !it.host.isNullOrBlank() && it.userInfo == null } }.getOrDefault(false)

    fun createBody(model: String, video: String, images: List<String>, prompt: String): JsonObject {
        require(model.isNotBlank() && isVideoReference(video))
        require(images.size in 1..9 && images.all { it.startsWith("data:image/") || isVideoReference(it) })
        require(prompt.isNotBlank() && prompt.length <= 500)
        val content = JsonArray().apply {
            add(JsonObject().apply { addProperty("type", "text"); addProperty("text", prompt) })
            images.forEach { image ->
                add(JsonObject().apply {
                    addProperty("type", "image_url")
                    add("image_url", JsonObject().apply { addProperty("url", image) })
                    addProperty("role", "reference_image")
                })
            }
            add(JsonObject().apply {
                addProperty("type", "video_url")
                add("video_url", JsonObject().apply { addProperty("url", video) })
                addProperty("role", "reference_video")
            })
        }
        return JsonObject().apply {
            addProperty("model", model)
            add("content", content)
            addProperty("generate_audio", false)
            addProperty("ratio", "adaptive")
            addProperty("duration", 5)
            addProperty("watermark", true)
        }
    }

    fun decodeTask(raw: String): SeedanceTask {
        val obj = JsonParser.parseString(raw).asJsonObject
        val id = obj.get("id")?.asString ?: error("平台未返回任务 ID")
        require(id.matches(Regex("[A-Za-z0-9_-]{1,128}"))) { "无效任务 ID" }
        val status = obj.get("status")?.asString ?: "queued"
        val video = obj.getAsJsonObject("content")?.get("video_url")?.takeUnless { it.isJsonNull }?.asString
        return SeedanceTask(id, status, video)
    }
}

class SeedanceClient(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).build()
) {
    private fun endpoint(config: SeedanceConfig, id: String? = null): String {
        val uri = java.net.URI(config.baseUrl.trim())
        require(uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null &&
            uri.query == null && uri.fragment == null) { "API 地址必须为 HTTPS Base URL" }
        require(config.apiKey.isNotBlank()) { "请填写 Seedance API Key" }
        if (id != null) require(id.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        return config.baseUrl.trim().trimEnd('/') + "/contents/generations/tasks" + if (id == null) "" else "/$id"
    }

    suspend fun submit(config: SeedanceConfig, video: String, images: List<String>, prompt: String): SeedanceTask {
        val json = SeedanceProtocol.createBody(config.model, video, images, prompt).toString()
        require(json.length < 60 * 1024 * 1024) { "参考图过大" }
        val request = Request.Builder().url(endpoint(config))
            .header("Authorization", "Bearer ${config.apiKey}")
            .post(json.toRequestBody("application/json".toMediaType())).build()
        return fetchTask(request)
    }

    suspend fun query(config: SeedanceConfig, id: String): SeedanceTask = fetchTask(
        Request.Builder().url(endpoint(config, id)).header("Authorization", "Bearer ${config.apiKey}").get().build()
    )

    private suspend fun fetchTask(request: Request): SeedanceTask = await(request) { response ->
        if (!response.isSuccessful) throw IOException("Seedance 请求失败 HTTP ${response.code}")
        SeedanceProtocol.decodeTask(response.body?.string() ?: throw IOException("平台返回为空"))
    }

    /** Explicitly supplied presigned URL. No service API key and no public ACL headers. */
    suspend fun uploadVideo(putUrl: String, source: File) {
        require(putUrl.startsWith("https://") && SeedanceProtocol.isVideoReference(putUrl))
        require(source.isFile && source.length() in 13L..(200L * 1024 * 1024)) { "视频大小不符合要求" }
        val request = Request.Builder().url(putUrl)
            .put(source.asRequestBody("video/mp4".toMediaType())).build()
        await(request) { response ->
            if (!response.isSuccessful) throw IOException("授权存储上传失败 HTTP ${response.code}")
        }
    }

    suspend fun download(url: String, target: File) {
        require(url.startsWith("https://") && SeedanceProtocol.isVideoReference(url)) { "平台结果链接无效" }
        val temp = File(target.parentFile, target.name + ".part")
        try {
            await(Request.Builder().url(url).get().build()) { response ->
                if (!response.isSuccessful) throw IOException("视频下载失败 HTTP ${response.code}")
                val body = response.body ?: throw IOException("视频内容为空")
                temp.outputStream().use { out ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            total += n
                            if (total > 250L * 1024 * 1024) throw IOException("视频文件过大")
                            out.write(buffer, 0, n)
                        }
                    }
                }
                val header = ByteArray(12)
                val headerCount = temp.inputStream().use { it.read(header) }
                if (headerCount < 12 || String(header, 4, 4, Charsets.US_ASCII) != "ftyp") {
                    throw IOException("返回内容不是 MP4 视频")
                }
                if (!temp.renameTo(target)) throw IOException("本地视频保存失败")
            }
        } finally { temp.delete() }
    }

    private suspend fun <T> await(request: Request, parse: (Response) -> T): T =
        suspendCancellableCoroutine { continuation ->
            val call = http.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(IOException("网络请求中断，请检查连接"))
                }
                override fun onResponse(call: Call, response: Response) {
                    try {
                        val result = response.use(parse)
                        if (continuation.isActive) continuation.resume(result)
                    } catch (e: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(e)
                    }
                }
            })
        }
}
