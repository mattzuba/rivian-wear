package dev.zuba.rivian.tile

import com.google.common.truth.Truth.assertThat
import dev.zuba.rivian.domain.takeWhole
import org.junit.Test

/** Every `Char` counts as 1 wide here, so a room of 8 is 7 of them and the "…". */
class ShortenedNameTest {

    private val car = "\uD83D\uDE99"

    private fun shorten(name: String, room: Float) = shortened(name, room) { it.length.toFloat() }

    @Test fun `a name that fits is left alone`() {
        assertThat(shorten("Juniper", 7f)).isEqualTo("Juniper")
        assertThat(shorten(car, 2f)).isEqualTo(car)
    }

    @Test fun `a longer one keeps as much as fits, with no space before the ellipsis`() {
        assertThat(shorten("Basecamp Wagon", 6f)).isEqualTo("Basec…")
        assertThat(shorten("Pack Mule", 6f)).isEqualTo("Pack…")
        assertThat(shorten("Pack Mule", 7f)).isEqualTo("Pack M…")
    }

    @Test fun `the width decides, not the number of letters`() {
        val width = { text: String -> text.sumOf { if (it == 'W') 3.0 else 1.0 }.toFloat() }
        assertThat(shortened("WWWWWWWW", 10f, width)).isEqualTo("WWW…")
        assertThat(shortened("iiiiiiii", 10f, width)).isEqualTo("iiiiiiii")
    }

    @Test fun `an emoji is kept whole or dropped whole`() {
        assertThat(shorten("abc$car$car", 5f)).isEqualTo("abc…")
        assertThat(shorten("abc$car$car", 6f)).isEqualTo("abc$car…")
        // Two people joined into one symbol: one character to the reader, five Chars.
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69"
        assertThat(shorten("ab${family}cd", 7f)).isEqualTo("ab…")
        assertThat(shorten("ab${family}cd", 8f)).isEqualTo("ab$family…")
        assertThat("ab$family".takeWhole(6)).isEqualTo("ab")
        assertThat("ab$family".takeWhole(7)).isEqualTo("ab$family")
    }

    @Test fun `with no room for a single character there is no name`() {
        assertThat(shorten("Juniper", 1f)).isNull()
        assertThat(shorten("$car$car", 2f)).isNull()
        assertThat(shorten("Juniper", 0f)).isNull()
    }
}
