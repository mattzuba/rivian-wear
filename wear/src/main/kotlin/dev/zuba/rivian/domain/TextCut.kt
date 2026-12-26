package dev.zuba.rivian.domain

import java.text.BreakIterator

/**
 * Every place this text can be cut without splitting a character as a reader sees it, in order,
 * ending with the whole text. Most emoji are two or more `Char`s, and half of one draws as a box.
 */
internal fun String.wholeCuts(): List<Int> {
    val breaks = BreakIterator.getCharacterInstance()
    breaks.setText(this)
    return generateSequence { breaks.next().takeIf { it != BreakIterator.DONE } }.toList()
}

/** The longest start of this text that has at most [max] `Char`s and splits no character. */
fun String.takeWhole(max: Int): String =
    if (length <= max) this else take(wholeCuts().lastOrNull { it <= max } ?: 0)
