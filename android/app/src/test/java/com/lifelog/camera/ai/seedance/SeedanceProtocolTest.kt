package com.lifelog.camera.ai.seedance

import org.junit.Assert.*
import org.junit.Test

class SeedanceProtocolTest {
    @Test fun requestUsesAllModalityRolesAndNoAudio() {
        val body = SeedanceProtocol.createBody("doubao-seedance-2-0-260128",
            "https://example.invalid/video.mp4?signature=ephemeral", listOf("data:image/png;base64,eA=="), "融合角色")
        val c = body.getAsJsonArray("content")
        assertEquals("reference_image", c[1].asJsonObject.get("role").asString)
        assertEquals("reference_video", c[2].asJsonObject.get("role").asString)
        assertFalse(body.get("generate_audio").asBoolean)
        assertTrue(body.get("watermark").asBoolean)
    }

    @Test fun acceptsApprovedAssetButNotLocalFileOrVideoBase64() {
        assertTrue(SeedanceProtocol.isVideoReference("asset://approved"))
        assertFalse(SeedanceProtocol.isVideoReference("file:///private/video.mp4"))
        assertFalse(SeedanceProtocol.isVideoReference("data:video/mp4;base64,eA=="))
        assertFalse(SeedanceProtocol.isVideoReference("http://example.invalid/video.mp4"))
    }

    @Test fun asyncTaskAndResult() {
        assertEquals("queued", SeedanceProtocol.decodeTask("""{"id":"task-1"}""").status)
        assertEquals("failed", SeedanceProtocol.decodeTask("""{"id":"task-1","status":"failed"}""").status)
        val task = SeedanceProtocol.decodeTask("""{"id":"task-1","status":"succeeded","content":{"video_url":"https://example.invalid/result.mp4"}}""")
        assertEquals("https://example.invalid/result.mp4", task.videoUrl)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsLocalScene() {
        SeedanceProtocol.createBody("model", "file:///private/scene.mp4", listOf("data:image/png;base64,eA=="), "融合")
    }
}

class SeedanceClientMockTest {
    private val config = SeedanceConfig("https://example.invalid/api/v3", "mock-key", "model")
    @Test fun mockSubmitQueryAndDownload() = kotlinx.coroutines.runBlocking {
        val seen = java.util.Collections.synchronizedList(mutableListOf<okhttp3.Request>())
        val fake = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request()
            seen.add(r)
            val raw = when {
                r.url.encodedPath.endsWith("result.mp4") -> byteArrayOf(0,0,0,12,102,116,121,112,109,112,52,50)
                r.method == "POST" -> """{"id":"mock-task","status":"queued"}""".toByteArray()
                else -> """{"id":"mock-task","status":"succeeded","content":{"video_url":"https://example.invalid/result.mp4"}}""".toByteArray()
            }
            okhttp3.Response.Builder().request(r).protocol(okhttp3.Protocol.HTTP_1_1).code(200)
                .message("OK").body(okhttp3.ResponseBody.create(null, raw)).build()
        }.build()
        val client = SeedanceClient(fake)
        val submitted = client.submit(config, "asset://mock-scene", listOf("data:image/png;base64,eA=="), "融合")
        assertEquals("mock-task", submitted.id)
        val queried = client.query(config, submitted.id)
        assertEquals("succeeded", queried.status)
        val dir = java.nio.file.Files.createTempDirectory("seedance-test").toFile()
        try {
            val file = java.io.File(dir, "result.mp4")
            client.download(queried.videoUrl!!, file)
            assertEquals(12L, file.length())
            assertFalse(java.io.File(dir, "result.mp4.part").exists())
            assertEquals("Bearer mock-key", seen[0].header("Authorization"))
            assertEquals("Bearer mock-key", seen[1].header("Authorization"))
            assertNull(seen[2].header("Authorization"))
        } finally { dir.deleteRecursively() }
        Unit
    }

    @Test fun explicitPutUploadsOnlySelectedFileWithoutProviderCredentials() = kotlinx.coroutines.runBlocking {
        val file = java.io.File.createTempFile("scene", ".mp4").apply { writeBytes(ByteArray(64) { it.toByte() }) }
        try {
            val fake = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
                val r = chain.request()
                assertEquals("PUT", r.method)
                assertNull(r.header("Authorization"))
                assertNull(r.header("x-amz-acl"))
                val buffer = okio.Buffer()
                r.body!!.writeTo(buffer)
                assertArrayEquals(file.readBytes(), buffer.readByteArray())
                okhttp3.Response.Builder().request(r).protocol(okhttp3.Protocol.HTTP_1_1).code(200)
                    .message("OK").body(okhttp3.ResponseBody.create(null, "")).build()
            }.build()
            SeedanceClient(fake).uploadVideo("https://example.invalid/private/scene.mp4?signature=mock", file)
        } finally { file.delete() }
        Unit
    }

    @Test fun mockHttpFailureIsNotSuccess() = kotlinx.coroutines.runBlocking {
        val fake = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(503)
                .message("unavailable").body(okhttp3.ResponseBody.create(null, "private response")).build()
        }.build()
        val error = runCatching { SeedanceClient(fake).query(config, "mock-task") }.exceptionOrNull()
        assertTrue(error is java.io.IOException)
        assertFalse(error?.message.orEmpty().contains("private response"))
        Unit
    }
}
