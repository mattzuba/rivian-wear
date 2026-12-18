package dev.zuba.rivian.data.ha

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.KeyStore
import java.time.Instant
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Runs on a watch or emulator, because the Android Keystore does not exist on a desktop JVM.
 * Uses its own key alias and file, so it never touches a real sign-in. All values are made up.
 */
class KeystoreVaultDeviceTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val alias = "rivian_ha_tokens_device_test"
    private val file = File(context.noBackupFilesDir, "ha_sign_in_device_test")

    private val tokens = StoredTokens(
        origin = "https://ha.example.org",
        refreshToken = "refresh-SECRET-value",
        accessToken = "access-SECRET-value",
        accessExpiresAt = Instant.parse("2026-12-16T16:42:00Z"),
    )

    @After fun cleanUp() {
        file.delete()
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
    }

    @Test fun keystoreBackedVaultRoundTripsAndStoresNothingReadable() {
        val vault = FileTokenVault(file, KeystoreSecretBox(alias))
        assertNull(vault.load())

        vault.save(tokens)

        // A second instance stands in for the app after a restart: same key, same file.
        assertEquals(tokens, FileTokenVault(file, KeystoreSecretBox(alias)).load())
        val raw = String(file.readBytes(), Charsets.ISO_8859_1)
        assertFalse(raw.contains("SECRET"))
        assertFalse(raw.contains("ha.example.org"))
    }

    @Test fun theKeyLivesInTheKeystoreAndCannotBeExported() {
        KeystoreSecretBox(alias).seal(byteArrayOf(1, 2, 3))
        val key = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey(alias, null)
        assertTrue(key != null)
        // A Keystore key has no exportable encoding.
        assertNull(key.encoded)
    }

    @Test fun anAlteredFileOrALostKeyReadsAsNoSignIn() {
        val vault = FileTokenVault(file, KeystoreSecretBox(alias))
        vault.save(tokens)

        val bytes = file.readBytes()
        file.writeBytes(bytes.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() })
        assertNull(vault.load())

        // If the key is gone (for example after a factory reset restore), the old file is useless.
        file.writeBytes(bytes)
        assertEquals(tokens, vault.load())
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
        assertNull(vault.load())
    }

    @Test fun theVaultFileIsInsideTheNoBackupDirectory() {
        assertTrue(file.absolutePath.startsWith(context.noBackupFilesDir.absolutePath))
        FileTokenVault(file, KeystoreSecretBox(alias)).save(tokens)
        assertTrue(file.exists())
    }
}
