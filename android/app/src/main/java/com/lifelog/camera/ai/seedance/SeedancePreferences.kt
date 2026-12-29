package com.lifelog.camera.ai.seedance

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/** Keys and resumable task IDs never fall back to unencrypted storage. */
class SeedancePreferences(context: Context) {
    private val prefs = EncryptedSharedPreferences.create(
        context, "seedance_encrypted", MasterKey.Builder(context).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )
    fun config(): SeedanceConfig = SeedanceConfig(
        prefs.getString("base", "https://ark.cn-beijing.volces.com/api/v3") ?: "",
        prefs.getString("key", "") ?: "",
        prefs.getString("model", "doubao-seedance-2-0-260128") ?: ""
    )
    fun save(config: SeedanceConfig) {
        check(prefs.edit().putString("base", config.baseUrl).putString("key", config.apiKey)
            .putString("model", config.model).commit()) { "配置保存失败" }
    }
    fun pendingId(): String? = prefs.getString("pending_id", null)
    fun pendingBase(): String? = prefs.getString("pending_base", null)
    fun savePending(id: String, base: String) {
        check(prefs.edit().putString("pending_id", id).putString("pending_base", base).commit()) { "任务保存失败" }
    }
    fun clearPending() {
        check(prefs.edit().remove("pending_id").remove("pending_base").commit()) { "任务记录清除失败" }
    }
}
