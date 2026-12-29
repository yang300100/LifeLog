package com.lifelog.camera.ui.timeline

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import java.io.File
import com.lifelog.camera.ai.seedance.SeedanceConfig
import coil.compose.AsyncImage

@Composable
fun SeedanceDialog(vm: SeedanceViewModel, scenePath: String?, sceneDuration: Int = 5000, onDismiss: () -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(scenePath) { vm.refresh(); vm.resetPrepared() }
    val busy by vm.busy.collectAsState()
    val status by vm.state.collectAsState()
    val pending by vm.pending.collectAsState()
    val results by vm.results.collectAsState()
    val prepared by vm.prepared.collectAsState()
    val preparedSource by vm.preparedSource.collectAsState()
    val uploadedReference by vm.uploadedReference.collectAsState()
    val initial = remember { vm.config() }
    var base by rememberSaveable { mutableStateOf(initial.baseUrl) }
    var model by rememberSaveable { mutableStateOf(initial.model) }
    // Key intentionally not stored in saved-instance state.
    var key by remember { mutableStateOf(initial.apiKey) }
    var url by remember(scenePath) { mutableStateOf("") }
    var prompt by rememberSaveable { mutableStateOf("保留视频1的原始场景、镜头运动与光照，在合适位置自然融入参考图中的角色。保持角色外观一致，动作连贯，不改变背景和其他主体。") }
    var allowed by remember { mutableStateOf(false) }
    var uploadAllowed by remember { mutableStateOf(false) }
    var putUrl by remember { mutableStateOf("") }
    var getUrl by remember { mutableStateOf("") }
    var showUpload by remember { mutableStateOf(false) }
    LaunchedEffect(uploadedReference, preparedSource) { if (preparedSource == scenePath) uploadedReference?.let { url = it; putUrl = ""; getUrl = ""; uploadAllowed = false } }
    var showConfig by remember { mutableStateOf(scenePath == null || initial.apiKey.isBlank()) }
    val refs = remember { vm.refs() }
    var selected by remember { mutableStateOf(refs.take(9).toSet()) }
    val source = remember(scenePath) { scenePath?.let { File(if (it.endsWith(".mjpg")) it.removeSuffix(".mjpg") + ".mp4" else it) } }
    val config = SeedanceConfig(base.trim(), key.trim(), model.trim())
    var remove by remember { mutableStateOf<File?>(null) }

    fun openFile(file: File, share: Boolean) {
        try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = if (share) Intent(Intent.ACTION_SEND).apply {
                type = "video/mp4"; putExtra(Intent.EXTRA_STREAM, uri)
            } else Intent(Intent.ACTION_VIEW).apply { setDataAndType(uri, "video/mp4") }
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startActivity(if (share) Intent.createChooser(intent, "导出视频（自行选择授权存储）") else intent)
        } catch (_: Exception) { Toast.makeText(context, "无法打开视频", Toast.LENGTH_SHORT).show() }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Seedance 融合视频") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 570.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(status)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (pending != null) Text("存在未完成任务，可恢复查询，不会再次提交。")
                TextButton(onClick = { showConfig = !showConfig }) { Text(if (showConfig) "收起模型配置" else "模型配置") }
                if (showConfig) {
                    OutlinedTextField(base, { base = it }, label = { Text("Base URL") }, singleLine = true, enabled = !busy)
                    OutlinedTextField(model, { model = it }, label = { Text("Model / Endpoint ID") }, singleLine = true, enabled = !busy)
                    OutlinedTextField(key, { key = it }, label = { Text("API Key") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, enabled = !busy)
                    TextButton(onClick = { vm.saveConfig(config) }, enabled = !busy) { Text("安全保存配置") }
                }
                if (scenePath != null) {
                    Text("场景片段")
                    if (source?.isFile == true && source.length() > 12) {
                        Row {
                            TextButton(onClick = { openFile(source, false) }) { Text("预览原视频") }
                            TextButton(onClick = { openFile(source, true) }) { Text("导出原视频") }
                        }
                    } else Text("原片暂不可播放，请先完成转码或重新选择片段。")
                    TextButton(onClick = { vm.prepare(scenePath, sceneDuration) }, enabled = !busy) { Text("准备 Seedance 合规视频") }
                    prepared?.takeIf { preparedSource == scenePath }?.let { file ->
                        Row { TextButton(onClick = { openFile(file, false) }) { Text("预览合规片段") }
                            TextButton(onClick = { openFile(file, true) }) { Text("导出合规片段") } }
                        TextButton(onClick = { showUpload = !showUpload }) { Text("上传到自己的授权存储") }
                        if (showUpload) {
                            Text("填入同一对象的短期签名 HTTPS PUT 与 GET 链接。仅上传所选片段，不设置公开访问权限；上传会写入指定对象，可能覆盖已有内容。")
                            OutlinedTextField(putUrl, { putUrl = it; uploadAllowed = false }, label = { Text("授权 PUT URL") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, enabled = !busy)
                            OutlinedTextField(getUrl, { getUrl = it; uploadAllowed = false }, label = { Text("授权 GET URL") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, enabled = !busy)
                            Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(uploadAllowed, { uploadAllowed = it }, enabled = !busy); Text("确认目标对象为我的授权存储，允许写入") }
                            Button(onClick = { vm.uploadPrepared(putUrl, getUrl) }, enabled = uploadAllowed && !busy && putUrl.isNotBlank() && getUrl.isNotBlank()) { Text("确认上传所选视频") }
                        }
                    }
                    Text("方舟视频输入只接受服务端可访问的 HTTPS 链接或 asset:// 素材 ID，不支持本地文件直接上传。请自行选择受控的短期授权链接（或已授权素材），对应上方片段；不会自动公开或上传原片。2.0 模型要求 MP4/MOV、2–15 秒、24–60 FPS；硬件 MJPEG 可在本机重复帧转换为 24fps 合规 MP4，原片不变。")
                    OutlinedTextField(url, { url = it; allowed = false }, label = { Text("场景视频 HTTPS URL / asset ID") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(), enabled = !busy, singleLine = true)
                    Text("参考图（来自陪伴配置，最多 9 张）")
                    if (refs.isEmpty()) Text("请先在陪伴设置中添加角色参考图。")
                    refs.forEach { file ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(file in selected, onCheckedChange = { checked ->
                                selected = if (!checked) selected - file else if (selected.size < 9) selected + file else selected
                                allowed = false
                            }, enabled = !busy)
                            AsyncImage(model = file, contentDescription = "参考图", modifier = Modifier.size(44.dp))
                            Text(file.name)
                        }
                    }
                    OutlinedTextField(prompt, { prompt = it; allowed = false }, label = { Text("融合提示词") }, modifier = Modifier.fillMaxWidth(), enabled = !busy, maxLines = 6)
                    Text("真人脸部参考受平台限制，需使用方舟已授权素材。请确认素材授权；提交会将所选参考图与视频链接发给模型，可能计费。结果默认 5 秒、静音。")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(allowed, { allowed = it }, enabled = !busy)
                        Text("已确认视频对应当前片段、素材有权使用，允许云端处理")
                    }
                    Button(onClick = { vm.saveConfig(config); vm.submit(config, url, selected.toList(), prompt) }, enabled = !busy && pending == null && allowed && key.isNotBlank() && url.isNotBlank() && selected.isNotEmpty()) { Text("提交生成") }
                }
                if (pending != null && !busy) Button(onClick = { vm.resume(config) }) { Text("继续查询任务") }
                if (busy && pending != null) TextButton(onClick = vm::pause) { Text("停止等待（不取消云端任务）") }
                HorizontalDivider()
                Text("本地融合视频（${results.size}）", style = MaterialTheme.typography.titleMedium)
                results.forEach { file ->
                    Text(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(file.lastModified())))
                    Row {
                        TextButton(onClick = { openFile(file, false) }) { Text("播放") }
                        TextButton(onClick = { openFile(file, true) }) { Text("分享/导出") }
                        TextButton(onClick = { remove = file }) { Text("删除", color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } }
    )
    remove?.let { file ->
        AlertDialog(onDismissRequest = { remove = null }, title = { Text("删除融合视频？") },
            text = { Text("仅删除本地生成结果，不影响原片。") },
            confirmButton = { TextButton(onClick = { vm.remove(file); remove = null }) { Text("删除") } },
            dismissButton = { TextButton(onClick = { remove = null }) { Text("取消") } })
    }
}
