package dev.zuba.rivian.data.ha

import com.google.common.truth.Truth.assertThat
import java.io.File
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.time.Instant
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The file format and failure handling of the token vault, using AES-GCM with an ordinary
 * in-memory key. The Android Keystore key itself only exists on a device or emulator.
 */
class TokenVaultTest {

    @get:Rule val folder = TemporaryFolder()

    private val tokens = StoredTokens(
        origin = "https://ha.example.org",
        refreshToken = "refresh-SECRET-value",
        accessToken = "access-SECRET-value",
        accessExpiresAt = Instant.parse("2026-12-16T16:42:00Z"),
    )

    private fun file() = File(folder.root, "ha_sign_in")

    @Test fun `tokens round-trip, bound to their server`() {
        val vault = FileTokenVault(file(), AesBox())
        assertThat(vault.load()).isNull()
        vault.save(tokens)
        assertThat(vault.load()).isEqualTo(tokens)

        val withoutAccess = tokens.copy(accessToken = null, accessExpiresAt = null)
        vault.save(withoutAccess)
        assertThat(vault.load()).isEqualTo(withoutAccess)
    }

    @Test fun `nothing readable is written to disk`() {
        FileTokenVault(file(), AesBox()).save(tokens)
        val raw = String(file().readBytes(), Charsets.ISO_8859_1)
        assertThat(raw).doesNotContain("SECRET")
        assertThat(raw).doesNotContain("ha.example.org")
        assertThat(raw).doesNotContain("refresh")
    }

    @Test fun `a file sealed with another key cannot be opened`() {
        FileTokenVault(file(), AesBox()).save(tokens)
        assertThat(FileTokenVault(file(), AesBox()).load()).isNull()
    }

    @Test fun `a file changed by a single bit is rejected`() {
        val box = AesBox()
        FileTokenVault(file(), box).save(tokens)
        val bytes = file().readBytes()
        for (index in listOf(0, 5, bytes.size / 2, bytes.size - 1)) {
            val altered = bytes.copyOf().also { it[index] = (it[index].toInt() xor 1).toByte() }
            file().writeBytes(altered)
            assertThat(FileTokenVault(file(), box).load()).isNull()
        }
        file().writeBytes(ByteArray(0))
        assertThat(FileTokenVault(file(), box).load()).isNull()
    }

    @Test fun `clear removes the file`() {
        val vault = FileTokenVault(file(), AesBox())
        vault.save(tokens)
        vault.clear()
        assertThat(file().exists()).isFalse()
        assertThat(folder.root.listFiles()).isEmpty()
        assertThat(vault.load()).isNull()
    }

    @Test fun `tokens never appear when the object is printed`() {
        assertThat(tokens.toString()).doesNotContain("SECRET")
    }

    /** Same sealed layout as the Keystore-backed box: one length byte, the IV, then ciphertext and tag. */
    private class AesBox : SecretBox {
        private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

        override fun seal(plain: ByteArray): ByteArray {
            val iv = ByteArray(12).also(SecureRandom()::nextBytes)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv)) }
            return byteArrayOf(iv.size.toByte()) + iv + cipher.doFinal(plain)
        }

        override fun open(sealed: ByteArray): ByteArray? = try {
            val ivSize = sealed[0].toInt()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                .apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed.copyOfRange(1, 1 + ivSize))) }
            cipher.doFinal(sealed, 1 + ivSize, sealed.size - 1 - ivSize)
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }
}
