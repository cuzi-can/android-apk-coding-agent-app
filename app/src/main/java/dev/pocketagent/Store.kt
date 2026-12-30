package dev.pocketagent

import android.content.Context
import android.os.Build
import android.os.Environment
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.anthropic.core.jsonMapper
import com.anthropic.models.beta.messages.BetaMessageParam
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class Mode(val label: String, val detail: String) {
    ASK("Ask first", "Ask before every file change and command"),
    ACCEPT_EDITS("Accept edits", "Change files in the working folder freely, ask before commands"),
    AUTO("Full auto", "Never ask. Claude can change or delete any file it can reach"),
}

enum class ModelChoice(val id: String, val label: String, val detail: String) {
    OPUS("claude-opus-5-6", "Opus 5.6", "Most capable of the three"),
    SONNET("claude-sonnet-5-6", "Sonnet 5.6", "Half the price of Opus"),
    HAIKU("claude-haiku-5-5", "Haiku 5.5", "Cheapest, for simple jobs"),
}

class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var mode: Mode
        get() = Mode.entries.find { it.name == prefs.getString("mode", null) } ?: Mode.ASK
        set(value) = prefs.edit().putString("mode", value.name).apply()
    var model: ModelChoice
        get() = ModelChoice.entries.find { it.name == prefs.getString("model", null) } ?: ModelChoice.OPUS
        set(value) = prefs.edit().putString("model", value.name).apply()
    var effort: String
        get() = prefs.getString("effort", null) ?: "medium"
        set(value) = prefs.edit().putString("effort", value).apply()
    var workspace: String?
        get() = prefs.getString("workspace", null)
        set(value) = prefs.edit().putString("workspace", value).apply()
    var lastSession: String?
        get() = prefs.getString("last_session", null)
        set(value) = prefs.edit().putString("last_session", value).apply()

    /** Encrypted with a hardware-backed key where the phone has one, so the file on disk is useless elsewhere. */
    var apiKey: String?
        get() {
            val saved = prefs.getString("api_key", null) ?: return null
            return try {
                val bytes = Base64.decode(saved, Base64.NO_WRAP)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, bytes, 0, 12))
                String(cipher.doFinal(bytes, 12, bytes.size - 12))
            } catch (e: Exception) {
                null // The keystore entry is gone (for example after a restore): ask for the key again.
            }
        }
        set(value) {
            if (value.isNullOrBlank()) return prefs.edit().remove("api_key").apply()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey())
            val bytes = cipher.iv + cipher.doFinal(value.trim().toByteArray())
            prefs.edit().putString("api_key", Base64.encodeToString(bytes, Base64.NO_WRAP)).apply()
        }

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("api_key", null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder("api_key", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply { init(spec) }.generateKey()
    }
}

object Storage {
    fun hasFullAccess(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else context.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED

    /** The chosen folder if it is usable, else Pocket Agent's own folder in shared storage. */
    fun workspace(context: Context, chosen: String?): File {
        if (hasFullAccess(context)) {
            chosen?.let(::File)?.takeIf { it.isDirectory }?.let { return it }
            val shared = File(Environment.getExternalStorageDirectory(), "PocketAgent")
            if (shared.isDirectory || shared.mkdirs()) return shared
        }
        return File(context.getExternalFilesDir(null) ?: context.filesDir, "workspace").apply { mkdirs() }
    }
}

/** One conversation. The system prompt is fixed at creation because Claude's thinking blocks are bound to it. */
class Session(val id: String, val workspace: String, val system: String, var title: String = "", var containerId: String? = null, var containerExpires: Long = 0)

class SessionInfo(val id: String, val title: String, val workspace: String, val updated: Long)

/** `<id>.json` holds the header and `<id>.jsonl` one message per line, append-only. */
class SessionStore(private val dir: File) {
    private val mapper = jsonMapper()

    init { dir.mkdirs() }

    private fun head(id: String) = File(dir, "$id.json")
    private fun log(id: String) = File(dir, "$id.jsonl")

    fun create(workspace: String, system: String) = Session(UUID.randomUUID().toString(), workspace, system)

    fun saveHead(s: Session) {
        val json = JSONObject().put("id", s.id).put("workspace", s.workspace).put("system", s.system).put("title", s.title)
            .put("container", s.containerId).put("containerExpires", s.containerExpires)
        val tmp = File(dir, "${s.id}.tmp")
        tmp.writeText(json.toString())
        tmp.renameTo(head(s.id))
    }

    fun append(s: Session, message: BetaMessageParam) = log(s.id).appendText(mapper.writeValueAsString(message) + "\n")

    fun load(id: String): Pair<Session, List<BetaMessageParam>>? = try {
        val j = JSONObject(head(id).readText())
        val session = Session(id, j.getString("workspace"), j.getString("system"), j.optString("title"),
            j.optString("container").ifEmpty { null }, j.optLong("containerExpires"))
        val messages = mutableListOf<BetaMessageParam>()
        if (log(id).exists()) for (line in log(id).readLines()) {
            // A half-written last line means the phone died mid-save: keep everything before it.
            messages += try { mapper.readValue(line, BetaMessageParam::class.java) } catch (e: com.fasterxml.jackson.core.JacksonException) { break }
        }
        session to messages
    } catch (e: Exception) {
        null
    }

    fun list(): List<SessionInfo> = dir.listFiles { f -> f.extension == "json" }.orEmpty().mapNotNull { f ->
        try {
            val j = JSONObject(f.readText())
            SessionInfo(j.getString("id"), j.optString("title").ifEmpty { "Untitled" }, j.getString("workspace"), log(j.getString("id")).lastModified())
        } catch (e: Exception) { null }
    }.sortedByDescending { it.updated }

    fun delete(id: String) { head(id).delete(); log(id).delete() }
}
