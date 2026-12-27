package com.example.gallery.android

import android.content.Context
import com.example.gallery.BuildConfig
import com.example.gallery.server.PairedKeys
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/** A browser that was paired with this phone, as the pairing script lists it. */
data class PairedBrowser(val keyHash: String, val label: String, val pairedAt: String, val lastUsed: String)

sealed class PinResult {
    data class Ok(val pin: String, val expiresAtMs: Long) : PinResult()
    data class Failed(val reason: String) : PinResult()
}

/** This phone's identity with the pairing script. App-private; the device key is never shown or sent to a browser. */
class PairingPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("pairing", Context.MODE_PRIVATE)

    val deviceId: String
        get() = prefs.getString(KEY_ID, null) ?: UUID.randomUUID().toString().also { prefs.edit().putString(KEY_ID, it).apply() }

    var deviceKey: String?
        get() = prefs.getString(KEY_DEVICE_KEY, null)?.takeIf { it.isNotBlank() }
        set(value) { prefs.edit().putString(KEY_DEVICE_KEY, value).apply() }

    /** A new identity, for when the script no longer knows this phone's key. */
    fun reset() {
        prefs.edit().remove(KEY_ID).remove(KEY_DEVICE_KEY).apply()
    }

    fun cachedHashes(): Set<String> = prefs.getStringSet(KEY_HASHES, emptySet()) ?: emptySet()

    fun cacheHashes(hashes: Collection<String>) {
        prefs.edit().putStringSet(KEY_HASHES, hashes.toSet()).apply()
    }

    private companion object {
        const val KEY_ID = "device_id"
        const val KEY_DEVICE_KEY = "device_key"
        const val KEY_HASHES = "paired_hashes"
    }
}

/**
 * Talks to the owner's pairing script and keeps the list of paired browsers the server checks.
 * Every function here blocks on the network: call them off the main thread.
 */
object PairingHub {
    /** The server checks browser keys against this. It is loaded from the saved copy so pairing works offline. */
    val keys = PairedKeys()

    @Volatile
    var browsers: List<PairedBrowser> = emptyList()
        private set

    @Volatile
    private var loaded = false

    @Volatile
    private var registered = false

    fun configured(): Boolean = BuildConfig.PAIRING_URL.isNotBlank() && BuildConfig.PAIRING_SECRET.isNotBlank()

    fun init(context: Context) {
        if (loaded) return
        loaded = true
        keys.replace(PairingPrefs(context).cachedHashes())
    }

    /** Tells the script this phone's current address. Creates the phone on first use. */
    fun register(context: Context, address: String, port: Int): Boolean {
        if (!configured()) return false
        val prefs = PairingPrefs(context)
        repeat(2) {
            val reply = call(
                mapOf(
                    "action" to "register",
                    "deviceId" to prefs.deviceId,
                    "deviceKey" to (prefs.deviceKey ?: ""),
                    "name" to deviceName(context),
                    "address" to address,
                    "port" to port,
                ),
            ) ?: return false
            if (reply.optBoolean("ok")) {
                reply.optString("deviceKey").takeIf { it.isNotBlank() }?.let { prefs.deviceKey = it }
                registered = true
                return true
            }
            // The script does not recognise this phone's key (for example after a restore): start over once.
            if (reply.optString("error") == "bad_device_key") prefs.reset() else return false
        }
        return false
    }

    fun requestPin(context: Context): PinResult {
        if (!configured()) return PinResult.Failed("not_configured")
        val prefs = PairingPrefs(context)
        val key = prefs.deviceKey
        if (!registered || key == null) return PinResult.Failed("not_registered")
        val reply = call(mapOf("action" to "newPin", "deviceId" to prefs.deviceId, "deviceKey" to key))
            ?: return PinResult.Failed("offline")
        if (!reply.optBoolean("ok")) return PinResult.Failed(reply.optString("error").ifEmpty { "failed" })
        val pin = reply.optString("pin")
        if (pin.isEmpty()) return PinResult.Failed("failed")
        return PinResult.Ok(pin, System.currentTimeMillis() + reply.optLong("expiresInSec", 300) * 1000)
    }

    /** Fetches the paired browsers and hands their key hashes to the server. */
    fun refresh(context: Context): Boolean {
        if (!configured()) return false
        val prefs = PairingPrefs(context)
        val key = prefs.deviceKey ?: return false
        val reply = call(mapOf("action" to "listBrowsers", "deviceId" to prefs.deviceId, "deviceKey" to key)) ?: return false
        if (!reply.optBoolean("ok")) return false
        val array = reply.optJSONArray("browsers") ?: return false
        val list = ArrayList<PairedBrowser>()
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            list.add(PairedBrowser(o.optString("keyHash"), o.optString("label"), o.optString("pairedAt"), o.optString("lastUsed")))
        }
        browsers = list
        keys.replace(list.map { it.keyHash })
        prefs.cacheHashes(list.map { it.keyHash })
        return true
    }

    fun unpair(context: Context, keyHash: String): Boolean {
        if (!configured()) return false
        val prefs = PairingPrefs(context)
        val key = prefs.deviceKey ?: return false
        val reply = call(
            mapOf("action" to "unpairBrowser", "deviceId" to prefs.deviceId, "deviceKey" to key, "keyHash" to keyHash),
        ) ?: return false
        if (!reply.optBoolean("ok")) return false
        refresh(context)
        return true
    }

    // ------------------------------------------------------------ http

    private fun call(fields: Map<String, Any>): JSONObject? {
        return try {
            val url = URL(BuildConfig.PAIRING_URL)
            if (!BackupAndroid.allowUrl(url)) return null
            val body = JSONObject(fields).put("secret", BuildConfig.PAIRING_SECRET).toString()
            val conn = url.openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "POST"
                conn.connectTimeout = 15_000
                conn.readTimeout = 30_000
                conn.doOutput = true
                // Apps Script answers a POST with a redirect to the page that holds the reply; follow it.
                conn.instanceFollowRedirects = true
                conn.setRequestProperty("Content-Type", "text/plain; charset=utf-8")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val stream = if (code >= 400) conn.errorStream else conn.inputStream
                val text = stream?.use { String(it.readBytes(), Charsets.UTF_8) }.orEmpty()
                if (code >= 400) null else JSONObject(text)
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            null
        }
    }
}
