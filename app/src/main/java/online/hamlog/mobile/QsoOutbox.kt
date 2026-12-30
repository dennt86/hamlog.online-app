package online.hamlog.mobile

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.time.Instant
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class QueuedQso(
    val id: String,
    val call: String,
    val myCall: String,
    val mode: String,
    val createdAt: String,
    val adif: String
)

/** Locally encrypted outbox for completed QSOs awaiting deliberate upload. */
object QsoOutbox {
    private const val PREFS = "qso_outbox_secure"
    private const val VALUE = "items_enc"
    private const val ALIAS = "hamlog-qso-outbox-aes"
    private const val MAX_ITEMS = 500
    private val uploading = mutableSetOf<String>()

    /** Process-wide guard so the form and the WSJT-X service never send the same record twice. */
    @Synchronized
    fun beginUpload(id: String): Boolean = uploading.add(id)

    @Synchronized
    fun endUpload(id: String) { uploading.remove(id) }

    @Synchronized
    fun isUploading(id: String): Boolean = id in uploading

    @Synchronized
    fun contains(context: Context, id: String): Boolean = list(context).any { it.id == id }

    @Synchronized
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build())
            generateKey()
        }
    }

    @Synchronized
    fun list(context: Context): List<QueuedQso> {
        val stored = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(VALUE, null) ?: return emptyList()
        val bytes = Base64.decode(stored, Base64.NO_WRAP)
        require(bytes.size >= 28) { "Очередь QSO повреждена" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            updateAAD(context.packageName.toByteArray(Charsets.UTF_8))
        }
        val json = JSONArray(String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8))
        return (0 until json.length()).map { index ->
            val item = json.getJSONObject(index)
            QueuedQso(item.getString("id"), item.getString("call"), item.getString("myCall"),
                item.getString("mode"), item.getString("createdAt"), item.getString("adif"))
        }
    }

    @Synchronized
    fun add(context: Context, qso: AgentQso): QueuedQso {
        val current = list(context)
        require(current.size < MAX_ITEMS) { "Очередь заполнена (максимум $MAX_ITEMS QSO). Отправьте или удалите старые записи." }
        val item = QueuedQso(UUID.randomUUID().toString(), qso.call, qso.myCall, qso.mode, Instant.now().toString(), qso.toAdif())
        write(context, current + item)
        return item
    }

    @Synchronized
    fun remove(context: Context, id: String) = write(context, list(context).filterNot { it.id == id })

    @Synchronized
    private fun write(context: Context, items: List<QueuedQso>) {
        val json = JSONArray().apply {
            items.forEach { item -> put(JSONObject().put("id", item.id).put("call", item.call)
                .put("myCall", item.myCall).put("mode", item.mode).put("createdAt", item.createdAt).put("adif", item.adif)) }
        }.toString().toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, key())
            updateAAD(context.packageName.toByteArray(Charsets.UTF_8))
        }
        val encrypted = cipher.iv + cipher.doFinal(json)
        check(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(VALUE, Base64.encodeToString(encrypted, Base64.NO_WRAP)).commit()) { "Не удалось сохранить очередь QSO" }
    }
}
