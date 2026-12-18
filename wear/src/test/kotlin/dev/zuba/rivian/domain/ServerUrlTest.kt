package dev.zuba.rivian.domain

import com.google.common.truth.Truth.assertThat
import dev.zuba.rivian.domain.ServerUrl.Result.Invalid
import dev.zuba.rivian.domain.ServerUrl.Result.Valid
import org.junit.Test

class ServerUrlTest {

    @Test fun `a plain https origin is accepted and the trailing slash is dropped`() {
        assertThat(ServerUrl.normalize("https://ha.example.org")).isEqualTo(Valid("https://ha.example.org"))
        assertThat(ServerUrl.normalize("https://ha.example.org/")).isEqualTo(Valid("https://ha.example.org"))
        assertThat(ServerUrl.normalize("  https://HA.Example.org  ")).isEqualTo(Valid("https://ha.example.org"))
    }

    @Test fun `a missing scheme is assumed to be https`() {
        assertThat(ServerUrl.normalize("ha.example.org")).isEqualTo(Valid("https://ha.example.org"))
    }

    @Test fun `an explicit port is retained`() {
        assertThat(ServerUrl.normalize("https://ha.example.org:8123")).isEqualTo(Valid("https://ha.example.org:8123"))
        assertThat(ServerUrl.normalize("ha.example.org:8123/")).isEqualTo(Valid("https://ha.example.org:8123"))
        assertThat(ServerUrl.normalize("https://ha.example.org:443")).isEqualTo(Valid("https://ha.example.org:443"))
    }

    @Test fun `plain http and other schemes are rejected`() {
        assertThat(ServerUrl.normalize("http://ha.example.org")).isInstanceOf(Invalid::class.java)
        assertThat(ServerUrl.normalize("ftp://ha.example.org")).isInstanceOf(Invalid::class.java)
        assertThat(ServerUrl.normalize("homeassistant://navigate")).isInstanceOf(Invalid::class.java)
    }

    @Test fun `empty and malformed input is rejected with a correction`() {
        for (bad in listOf("", "   ", "https://", "https:// ha.example.org", "ha example org", "https://ha.example.org:99999")) {
            val result = ServerUrl.normalize(bad)
            assertThat(result).isInstanceOf(Invalid::class.java)
            assertThat((result as Invalid).message).isNotEmpty()
        }
    }

    @Test fun `embedded credentials are rejected`() {
        assertThat(ServerUrl.normalize("https://user:secret@ha.example.org")).isInstanceOf(Invalid::class.java)
        assertThat(ServerUrl.normalize("https://token@ha.example.org")).isInstanceOf(Invalid::class.java)
    }

    @Test fun `fragments and query strings are rejected`() {
        assertThat(ServerUrl.normalize("https://ha.example.org/#frag")).isInstanceOf(Invalid::class.java)
        assertThat(ServerUrl.normalize("https://ha.example.org/?x=1")).isInstanceOf(Invalid::class.java)
        assertThat(ServerUrl.normalize("https://ha.example.org?x=1")).isInstanceOf(Invalid::class.java)
    }

    @Test fun `dashboard links and api endpoints are rejected in favour of the base address`() {
        assertThat(ServerUrl.normalize("https://ha.example.org/lovelace/default")).isInstanceOf(Invalid::class.java)
        assertThat(ServerUrl.normalize("https://ha.example.org/api")).isInstanceOf(Invalid::class.java)
        assertThat(ServerUrl.normalize("https://ha.example.org/auth/authorize")).isInstanceOf(Invalid::class.java)
    }
}
