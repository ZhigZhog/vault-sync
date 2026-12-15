package com.zhigzhog.vaultsync

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

data class VaultConfig(
    val id: String,
    val name: String,
    val path: String,
    val remote: String,
    val branch: String = "main",
    val intervalMin: Int = 60,
    val enabled: Boolean = true,
    var lastStatus: String = "never synced",
) {
    fun toJson() = JSONObject().apply {
        put("id", id); put("name", name); put("path", path)
        put("remote", remote); put("branch", branch)
        put("intervalMin", intervalMin); put("enabled", enabled)
        put("lastStatus", lastStatus)
    }

    companion object {
        fun fromJson(o: JSONObject) = VaultConfig(
            id = o.getString("id"), name = o.getString("name"),
            path = o.getString("path"), remote = o.getString("remote"),
            branch = o.optString("branch", "main"),
            intervalMin = o.optInt("intervalMin", 60).coerceAtLeast(15),
            enabled = o.optBoolean("enabled", true),
            lastStatus = o.optString("lastStatus", "never synced"),
        )
    }
}

object VaultStore {
    private const val PREFS = "vaults"
    private const val KEY = "list"

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun all(ctx: Context): MutableList<VaultConfig> {
        val arr = JSONArray(prefs(ctx).getString(KEY, "[]"))
        return MutableList(arr.length()) { VaultConfig.fromJson(arr.getJSONObject(it)) }
    }

    fun save(ctx: Context, vaults: List<VaultConfig>) {
        val arr = JSONArray()
        vaults.forEach { arr.put(it.toJson()) }
        prefs(ctx).edit().putString(KEY, arr.toString()).apply()
    }

    fun updateStatus(ctx: Context, id: String, status: String) {
        val v = all(ctx)
        v.find { it.id == id }?.lastStatus = status
        save(ctx, v)
    }
}

object Secrets {
    private const val KEY_PAT = "github_pat"

    /** EncryptedSharedPreferences, falling back to plain prefs if the
     *  keystore-backed init fails on an odd device. */
    private fun prefs(ctx: Context): SharedPreferences = try {
        val master = androidx.security.crypto.MasterKey.Builder(ctx)
            .setKeyScheme(androidx.security.crypto.MasterKey.KeyScheme.AES256_GCM)
            .build()
        androidx.security.crypto.EncryptedSharedPreferences.create(
            ctx, "secrets", master,
            androidx.security.crypto.EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            androidx.security.crypto.EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    } catch (_: Exception) {
        ctx.getSharedPreferences("secrets_plain", Context.MODE_PRIVATE)
    }

    // trim(): pasting a token off the clipboard often carries a trailing
    // space/newline, which makes GitHub 401 every request
    fun pat(ctx: Context): String = (prefs(ctx).getString(KEY_PAT, "") ?: "").trim()
    fun setPat(ctx: Context, v: String) = prefs(ctx).edit().putString(KEY_PAT, v.trim()).apply()
}
