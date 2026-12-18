package dev.zuba.rivian.data.ha

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.time.Instant
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONException
import org.json.JSONObject

/** The sign-in for exactly one server. Tokens are never usable against any other origin. */
data class StoredTokens(
    val origin: String,
    val refreshToken: String,
    val accessToken: String?,
    val accessExpiresAt: Instant?,
) {
    // Never let a token reach a log line or a crash report by accident.
    override fun toString(): String = "StoredTokens(origin=$origin)"
}

interface TokenVault {
    /** Null when there is no sign-in, or it can no longer be decrypted. */
    fun load(): StoredTokens?
    fun save(tokens: StoredTokens)
    fun clear()
}

/** Authenticated encryption for a small secret. */
interface SecretBox {
    fun seal(plain: ByteArray): ByteArray
    /** Null if [sealed] was not produced by this box with this key, or was altered. */
    fun open(sealed: ByteArray): ByteArray?
}

/**
 * AES-256-GCM under a key that is generated inside, and never leaves, the Android Keystore.
 * Copying the app's files to another device yields nothing readable.
 */
class KeystoreSecretBox(private val alias: String = "rivian_ha_tokens_v1") : SecretBox {

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(alias, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
            init(spec)
            generateKey()
        }
    }

    override fun seal(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val iv = cipher.iv
        return byteArrayOf(iv.size.toByte()) + iv + cipher.doFinal(plain)
    }

    override fun open(sealed: ByteArray): ByteArray? = try {
        val ivSize = sealed[0].toInt()
        val iv = sealed.copyOfRange(1, 1 + ivSize)
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv)) }
        cipher.doFinal(sealed, 1 + ivSize, sealed.size - 1 - ivSize)
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: RuntimeException) {
        null
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}

/** Keeps the sealed tokens in one private file that is excluded from backup and device transfer. */
class FileTokenVault(private val file: File, private val box: SecretBox) : TokenVault {

    @Synchronized
    override fun load(): StoredTokens? {
        val plain = try {
            if (!file.exists()) return null
            box.open(file.readBytes()) ?: return null
        } catch (_: IOException) {
            return null
        }
        return try {
            val json = JSONObject(String(plain, Charsets.UTF_8))
            StoredTokens(
                origin = json.getString("origin"),
                refreshToken = json.getString("refresh"),
                accessToken = json.optString("access").takeIf { it.isNotEmpty() },
                accessExpiresAt = json.optLong("expires", 0L).takeIf { it > 0L }?.let(Instant::ofEpochMilli),
            )
        } catch (_: JSONException) {
            null
        }
    }

    @Synchronized
    override fun save(tokens: StoredTokens) {
        val json = JSONObject()
            .put("origin", tokens.origin)
            .put("refresh", tokens.refreshToken)
            .put("access", tokens.accessToken.orEmpty())
            .put("expires", tokens.accessExpiresAt?.toEpochMilli() ?: 0L)
        val sealed = box.seal(json.toString().toByteArray(Charsets.UTF_8))
        // Write beside the target, then swap, so a crash never leaves half a file.
        val temp = File(file.parentFile, file.name + ".tmp")
        file.parentFile?.mkdirs()
        temp.writeBytes(sealed)
        if (!temp.renameTo(file)) {
            file.delete()
            if (!temp.renameTo(file)) throw IOException("Could not store sign-in")
        }
    }

    @Synchronized
    override fun clear() {
        file.delete()
        File(file.parentFile, file.name + ".tmp").delete()
    }
}
