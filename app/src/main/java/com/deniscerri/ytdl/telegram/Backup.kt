package com.deniscerri.ytdl.telegram

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

// Copia completa `.wdfotos` compatible total con pho (Flutter):
// zip cifrado entero con WDF1 (AES-256-GCM + PBKDF2, misma AAD) con
// meta.json {app, kind, version, appVersion, prefs:{k:{t,v}}, secure},
// wdfotos_telegram.json (histórico) y tdlib/** (sesión TDLib).
// Al importar se mapean las claves de pho a las de esta app y se
// conservan además todas las claves originales (prefs y secretos),
// para que exportar de vuelta no pierda nada: nubes con sus
// contraseñas (storage_pw_<id>), credenciales Telegram y ajustes.
object WdFotosBackup {

    // secreto pho -> secreto Kotlin
    private val secureMap = mapOf(
        "telegram_bot_token" to "tg_bot_token",
        "telegram_api_id" to "tg_api_id",
        "telegram_api_hash" to "tg_api_hash",
        "telegram_phone" to "tg_phone",
        "encryption_password_secure" to "encryption_password"
    )

    private fun prefs(context: Context) =
        context.getSharedPreferences("ytdltel_telegram", Context.MODE_PRIVATE)

    private fun rawPrefs(context: Context) =
        context.getSharedPreferences("pho_prefs", Context.MODE_PRIVATE)

    fun exportBytes(context: Context, password: String): ByteArray {
        val wasStarted = TdTelegram.isStarted
        if (wasStarted) TdTelegram.closeClient()
        try {
            val zipBytes = ByteArrayOutputStream()
            ZipOutputStream(zipBytes).use { zip ->
                val meta = collectMeta(context).toString().toByteArray(Charsets.UTF_8)
                zip.putNextEntry(ZipEntry("meta.json"))
                zip.write(meta)
                zip.closeEntry()

                TelegramIndex.load(context)
                val history = JSONObject()
                    .put("app", "wdFotos")
                    .put("kind", "telegram-history")
                    .put("version", 1)
                    .put("entries", JSONArray().apply {
                        TelegramIndex.entries.forEach { put(it.toJson()) }
                    })
                    .toString().toByteArray(Charsets.UTF_8)
                zip.putNextEntry(ZipEntry("wdfotos_telegram.json"))
                zip.write(history)
                zip.closeEntry()

                val tdlibDir = File(context.filesDir, "tdlib")
                if (tdlibDir.exists()) {
                    tdlibDir.walkTopDown().filter { it.isFile }.forEach { file ->
                        val rel = file.relativeTo(tdlibDir).path
                        zip.putNextEntry(ZipEntry("tdlib/$rel"))
                        file.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
            }
            return WdfCrypto.encryptBytes(zipBytes.toByteArray(), password)
        } finally {
            if (wasStarted && TelegramSettings.clientConfigured(context)) {
                TdTelegram.start(context)
            }
        }
    }

    private fun collectMeta(context: Context): JSONObject {
        val prefMap = JSONObject()
        fun putPref(key: String, value: Any) {
            val item = JSONObject()
            when (value) {
                is String -> item.put("t", "s").put("v", value)
                is Boolean -> item.put("t", "b").put("v", value)
                is Int -> item.put("t", "i").put("v", value)
                is Long -> item.put("t", "i").put("v", value)
                is Float -> item.put("t", "d").put("v", value.toDouble())
                is Set<*> -> item.put("t", "l")
                    .put("v", JSONArray(value.map { it.toString() }))
                else -> return
            }
            prefMap.put(key, item)
        }
        // Claves originales de pho importadas antes, tal cual.
        for ((key, value) in rawPrefs(context).all) {
            if (value != null) putPref(key, value)
        }
        // Estado actual de esta app, en claves de pho.
        val p = prefs(context)
        putPref("wd_telegram_target_chat_id",
            if (TelegramSettings.targetChatId(context) == 0L) ""
            else TelegramSettings.targetChatId(context).toString())
        putPref("wd_telegram_target_chat_title",
            TelegramSettings.targetChatTitle(context))
        putPref("wd_telegram_topic_id",
            p.getString("tg_topic_id", "") ?: "")
        putPref("wd_telegram_encrypt",
            TelegramSettings.encryptByDefault(context))
        putPref("wd_device_id", TelegramSettings.deviceId(context))

        val secure = JSONObject()
        for (key in SecureStore.keys(context)) {
            val value = SecureStore.get(context, key)
            if (value.isEmpty()) continue
            val phoKey = secureMap.entries.firstOrNull { it.value == key }?.key ?: key
            secure.put(phoKey, value)
        }
        val botChat = TelegramSettings.botChatId(context)
        if (botChat.isNotEmpty()) secure.put("telegram_chat_id", botChat)

        return JSONObject()
            .put("app", "wdFotos")
            .put("kind", "full-backup")
            .put("version", 1)
            .put("appVersion", "ytdltel-1.9.2.1")
            .put("prefs", prefMap)
            .put("secure", secure)
    }

    // Descifra primero: si la contraseña no es, GCM falla y no se
    // toca nada de la instalación actual.
    fun importBytes(context: Context, data: ByteArray, password: String) {
        val zip = WdfCrypto.decryptBytes(data, password)
        var meta: JSONObject? = null
        var history: ByteArray? = null
        val tdlibFiles = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(zip)).use { input ->
            var entry = input.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val bytes = input.readBytes()
                    when {
                        entry.name == "meta.json" ->
                            meta = JSONObject(String(bytes, Charsets.UTF_8))
                        entry.name == "wdfotos_telegram.json" -> history = bytes
                        entry.name.startsWith("tdlib/") ->
                            tdlibFiles[entry.name.substring(6)] = bytes
                    }
                }
                entry = input.nextEntry
            }
        }
        val metaJson = meta ?: throw Exception("Copia no reconocida: falta meta.json")
        if (metaJson.optString("app") != "wdFotos") {
            throw Exception("Copia no reconocida: no es de wdFotos")
        }

        TdTelegram.closeClient()
        try {
            if (tdlibFiles.isNotEmpty()) {
                val tdlibDir = File(context.filesDir, "tdlib")
                tdlibDir.deleteRecursively()
                tdlibDir.mkdirs()
                val base = tdlibDir.canonicalPath
                for ((rel, bytes) in tdlibFiles) {
                    val target = File(tdlibDir, rel)
                    if (!target.canonicalPath.startsWith(base)) continue
                    target.parentFile?.mkdirs()
                    target.writeBytes(bytes)
                }
            }

            if (history != null) {
                val root = JSONObject(String(history, Charsets.UTF_8))
                val array = root.optJSONArray("entries") ?: JSONArray()
                val entries = (0 until array.length())
                    .map { TelegramEntry.fromJson(array.getJSONObject(it)) }
                TelegramIndex.replaceAll(context, entries)
            }

            applyMeta(context, metaJson)
        } finally {
            if (TelegramSettings.clientConfigured(context)) {
                TdTelegram.start(context)
            }
        }
    }

    private fun applyMeta(context: Context, meta: JSONObject) {
        val prefMap = meta.optJSONObject("prefs")
        val raw = rawPrefs(context).edit()
        val p = prefs(context).edit()
        if (prefMap != null) {
            for (key in prefMap.keys()) {
                val item = prefMap.optJSONObject(key) ?: continue
                val value = item.opt("v")
                // Todas las claves originales quedan guardadas tal cual.
                when (item.optString("t")) {
                    "s" -> raw.putString(key, value?.toString() ?: "")
                    "b" -> raw.putBoolean(key, value == true)
                    "i" -> raw.putInt(key, (value as? Number)?.toInt() ?: 0)
                    "d" -> raw.putFloat(key, (value as? Number)?.toFloat() ?: 0f)
                    "l" -> {
                        val arr = value as? JSONArray
                        val set = HashSet<String>()
                        if (arr != null) {
                            for (i in 0 until arr.length()) set.add(arr.optString(i))
                        }
                        raw.putStringSet(key, set)
                    }
                }
                // Y las conocidas se aplican a esta app.
                when (key) {
                    "wd_telegram_target_chat_id" ->
                        p.putLong("tg_target_chat_id",
                            value?.toString()?.toLongOrNull() ?: 0L)
                    "wd_telegram_target_chat_title" ->
                        p.putString("tg_target_chat_title", value?.toString() ?: "")
                    "wd_telegram_topic_id" ->
                        p.putString("tg_topic_id", value?.toString() ?: "")
                    "wd_telegram_encrypt" ->
                        p.putBoolean("tg_encrypt", value != false)
                    "wd_device_id" ->
                        p.putString("wd_device_id", value?.toString() ?: "")
                }
            }
        }
        raw.apply()
        p.apply()

        val secure = meta.optJSONObject("secure")
        if (secure != null) {
            for (key in secure.keys()) {
                val value = secure.optString(key)
                if (value.isEmpty()) continue
                if (key == "telegram_chat_id") {
                    prefs(context).edit().putString("tg_bot_chat_id", value).apply()
                }
                // Solo secretos de Telegram y cifrado: importar una
                // copia de wdFotos rellena únicamente lo de Telegram.
                if (secureMap.containsKey(key) || key.startsWith("telegram_") ||
                    key == "encryption_password") {
                    SecureStore.put(context, secureMap[key] ?: key, value)
                    if (secureMap.containsKey(key)) SecureStore.put(context, key, value)
                }
            }
        }
    }
}
