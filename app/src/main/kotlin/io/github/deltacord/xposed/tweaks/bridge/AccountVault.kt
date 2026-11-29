package io.github.deltacord.xposed.tweaks.bridge

import android.app.AndroidAppHelper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import io.github.deltacord.bridge.asDelegate
import io.github.deltacord.xposed.api.registerNativeMethod
import io.github.deltacord.xposed.tweak
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Saved accounts for Deltacord's account switcher.
 *
 * Each account's login is encrypted with a key kept in Android's keystore, which never leaves
 * the phone's secure hardware, and written to Discord's no_backup folder (not part of backups,
 * and outside the pyoncord folder plugins and themes use). A copied file is useless anywhere else.
 *
 * - `deltacord.accounts.list()`: the saved accounts as JSON, without their logins
 * - `deltacord.accounts.save(id, name, avatar, token)`: adds or updates one
 * - `deltacord.accounts.login(id)`: one account's login, to switch to it
 * - `deltacord.accounts.remove(id)`, `deltacord.accounts.clear()`
 */
val accountVault by tweak {
    registerNativeMethod("deltacord.accounts.list") { _ ->
        Vault.list()
    }
    registerNativeMethod("deltacord.accounts.save") { args ->
        val argv = args.asDelegate()
        val id by argv.string()
        val name by argv.string()
        val avatar by argv.string()
        val token by argv.string()
        Vault.save(id, name, avatar, token)
        Vault.list()
    }
    registerNativeMethod("deltacord.accounts.login") { args ->
        val argv = args.asDelegate()
        val id by argv.string()
        Vault.login(id) ?: throw Error("That account isn't saved on this phone any more")
    }
    registerNativeMethod("deltacord.accounts.remove") { args ->
        val argv = args.asDelegate()
        val id by argv.string()
        Vault.remove(id)
        Vault.list()
    }
    registerNativeMethod("deltacord.accounts.clear") { _ ->
        Vault.clear()
        Vault.list()
    }
}

private object Vault {
    private const val ALIAS = "deltacord_accounts"
    private const val MAX = 10

    private val file: File
        get() {
            val app = AndroidAppHelper.currentApplication() ?: throw Error("Discord isn't ready yet")
            return File(app.noBackupFilesDir, "deltacord-accounts.json")
        }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    private fun encrypt(text: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val sealed = cipher.doFinal(text.toByteArray())
        return Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(sealed, Base64.NO_WRAP)
    }

    private fun decrypt(text: String): String? = try {
        val (iv, sealed) = text.split(":", limit = 2)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        String(cipher.doFinal(Base64.decode(sealed, Base64.NO_WRAP)))
    } catch (_: Throwable) {
        null
    }

    @Synchronized
    private fun read(): JSONArray = try {
        if (file.isFile) JSONArray(file.readText()) else JSONArray()
    } catch (_: Throwable) {
        JSONArray()
    }

    @Synchronized
    private fun write(accounts: JSONArray) {
        val f = file
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(accounts.toString())
        tmp.renameTo(f)
    }

    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

    @Synchronized
    fun list(): String = JSONArray(read().objects().map {
        JSONObject().put("id", it.optString("id")).put("name", it.optString("name")).put("avatar", it.optString("avatar")).put("savedAt", it.optLong("savedAt"))
    }).toString()

    @Synchronized
    fun save(id: String, name: String, avatar: String, token: String) {
        if (id.isBlank() || token.isBlank()) throw Error("Nothing to save")
        val others = read().objects().filter { it.optString("id") != id }
        if (others.size >= MAX) throw Error("Up to $MAX accounts can be saved")
        val entry = JSONObject()
            .put("id", id).put("name", name).put("avatar", avatar)
            .put("savedAt", System.currentTimeMillis())
            .put("login", encrypt(token))
        write(JSONArray(others + entry))
    }

    @Synchronized
    fun login(id: String): String? = read().objects().firstOrNull { it.optString("id") == id }?.optString("login")?.let(::decrypt)

    @Synchronized
    fun remove(id: String) = write(JSONArray(read().objects().filter { it.optString("id") != id }))

    @Synchronized
    fun clear() {
        file.delete()
    }
}
