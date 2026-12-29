package com.lifelog.camera.ai

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ApiPreferences @Inject constructor(
    @ApplicationContext context: Context
) {
    private val legacy = context.getSharedPreferences("ai_config", Context.MODE_PRIVATE)
    private val general = context.getSharedPreferences("lifelog_general", Context.MODE_PRIVATE)
    private val prefs: SharedPreferences? = try {
        EncryptedSharedPreferences.create(
            context,
            "ai_config_encrypted",
            androidx.security.crypto.MasterKey.Builder(context).build(),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        ).also { encrypted ->
            // Recover prior fallback settings only into secure storage. Delete plaintext only
            // after the secure write succeeds, and never read them as live credentials.
            val editor = encrypted.edit()
            val nonSecretKeys = listOf("base_url", "model", "kimi_base_url", "kimi_model", "seedream_base_url", "seedream_model")
            val secrets = listOf("api_key", "kimi_api_key", "seedream_api_key")
            for (key in nonSecretKeys + secrets) {
                if (!encrypted.contains(key) && legacy.contains(key)) editor.putString(key, legacy.getString(key, ""))
            }
            for (key in listOf("temperature", "kimi_temperature")) {
                if (!encrypted.contains(key) && legacy.contains(key)) editor.putFloat(key, legacy.getFloat(key, 1f))
            }
            if (editor.commit()) {
                val removeLegacy = legacy.edit()
                for (key in secrets) removeLegacy.remove(key)
                removeLegacy.commit()
            }
        }
    } catch (_: Exception) {
        android.util.Log.w("ApiPreferences", "安全存储不可用，API 配置需要重新设置")
        // Do not silently downgrade to plaintext. General settings still work.
        null
    }

    init {
        val editor = general.edit()
        for (key in listOf("mode", "calibrate_date", "feedback_date")) {
            if (!general.contains(key)) {
                val value = prefs?.getString(key, null) ?: legacy.getString(key, null)
                if (value != null) editor.putString(key, value)
            }
        }
        editor.commit()
    }

    private fun secureEditor(): SharedPreferences.Editor =
        prefs?.edit() ?: throw IllegalStateException("安全存储不可用，无法保存 API Key")

    private fun persist(editor: SharedPreferences.Editor) {
        check(editor.commit()) { "无法保存安全 API 配置" }
    }

    fun isAutoCloudAnalysisEnabled(): Boolean = general.getBoolean("auto_cloud_analysis", false)
    fun setAutoCloudAnalysisEnabled(enabled: Boolean) { general.edit().putBoolean("auto_cloud_analysis", enabled).apply() }

    fun get(): AIClient.ApiConfig = AIClient.ApiConfig(
        baseUrl = prefs?.getString("base_url", "https://api.openai.com/v1") ?: "",
        apiKey = prefs?.getString("api_key", "") ?: "",
        model = prefs?.getString("model", "gpt-4o") ?: "gpt-4o",
        temperature = prefs?.getFloat("temperature", 1.0f) ?: 1.0f
    )

    /** 运行模式: "log" = 日志模式, "realtime" = 实时模式 */
    fun getMode(): String = general.getString("mode", "log") ?: "log"

    fun setMode(mode: String) {
        general.edit().putString("mode", mode).apply()
    }

    /** 每日校准日期（"yyyy-MM-dd"），当天已校准过则不再弹窗 */
    fun getLastCalibrateDate(): String = general.getString("calibrate_date", "") ?: ""

    fun setLastCalibrateDate(date: String) {
        general.edit().putString("calibrate_date", date).apply()
    }

    /** 每日反馈日期 */
    fun getLastFeedbackDate(): String = general.getString("feedback_date", "") ?: ""

    fun setLastFeedbackDate(date: String) {
        general.edit().putString("feedback_date", date).apply()
    }

    fun save(config: AIClient.ApiConfig) {
        require(config.baseUrl.startsWith("https://", ignoreCase = true)) { "Base URL 必须使用 HTTPS" }
        persist(secureEditor()
            .putString("base_url", config.baseUrl)
            .putString("api_key", config.apiKey)
            .putString("model", config.model)
            .putFloat("temperature", config.temperature)
            )
    }

    // ── Kimi API 配置 (场景分析 + 角色描述) ──

    fun getKimiConfig(): AIClient.ApiConfig = AIClient.ApiConfig(
        baseUrl = prefs?.getString("kimi_base_url", "https://api.moonshot.cn/v1") ?: "",
        apiKey = prefs?.getString("kimi_api_key", "") ?: "",
        model = prefs?.getString("kimi_model", "kimi-k2.6") ?: "kimi-k2.6",
        temperature = prefs?.getFloat("kimi_temperature", 0.6f) ?: 0.6f
    )

    fun saveKimiConfig(config: AIClient.ApiConfig) {
        require(config.baseUrl.startsWith("https://", ignoreCase = true)) { "Base URL 必须使用 HTTPS" }
        persist(secureEditor()
            .putString("kimi_base_url", config.baseUrl)
            .putString("kimi_api_key", config.apiKey)
            .putString("kimi_model", config.model)
            .putFloat("kimi_temperature", config.temperature)
            )
    }

    // ── Seedream 多图融合 API 配置 ──

    fun getSeedreamConfig(): AIClient.ApiConfig = AIClient.ApiConfig(
        baseUrl = prefs?.getString("seedream_base_url", "https://ark.cn-beijing.volces.com/api/v3") ?: "",
        apiKey = prefs?.getString("seedream_api_key", "") ?: "",
        model = prefs?.getString("seedream_model", "doubao-seedream-5-0-260128") ?: "doubao-seedream-5-0-260128",
        temperature = 1.0f
    )

    fun saveSeedreamConfig(config: AIClient.ApiConfig) {
        require(config.baseUrl.startsWith("https://", ignoreCase = true)) { "Base URL 必须使用 HTTPS" }
        persist(secureEditor()
            .putString("seedream_base_url", config.baseUrl)
            .putString("seedream_api_key", config.apiKey)
            .putString("seedream_model", config.model)
            )
    }

    /** 便捷方法: 只取 Seedream API Key */
    fun getSeedreamApiKey(): String {
        return prefs?.getString("seedream_api_key", "") ?: ""
    }

}
