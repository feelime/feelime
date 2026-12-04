package com.feelime.ime

/** Formats spacing within and between speech recognition segments. */
internal object AsrSegmentSpacing {
    private val spaceBeforeLetter = Regex("""(?<=[\p{IsHan}0-9])\h+(?=[A-Za-z](?![A-Za-z'’_@]))""")
    private val spaceAfterLetter = Regex("""(?<=[A-Za-z])(?<![A-Za-z'’_@][A-Za-z])\h+(?=[\p{IsHan}0-9])""")
    private val startsWithLetter = Regex("""^[A-Za-z](?![A-Za-z'’_@])""")
    private val endsWithLetter = Regex("""(?<![A-Za-z'’_@])[A-Za-z]$""")

    fun forNext(previousFinal: String, nextSegment: String, compactLetters: Boolean = false): String {
        val next = if (compactLetters) {
            spaceAfterLetter.replace(spaceBeforeLetter.replace(nextSegment, ""), "")
        } else nextSegment
        if (previousFinal.isEmpty() || next.isEmpty()) return next
        val left = previousFinal.last()
        val right = next.first()
        if (!left.isAsciiWord() || !right.isAsciiWord()) return next
        val touchesDigit = (left in '0'..'9' && startsWithLetter.containsMatchIn(next)) ||
            (right in '0'..'9' && endsWithLetter.containsMatchIn(previousFinal))
        return if (compactLetters && touchesDigit) next else " $next"
    }

    private fun Char.isAsciiWord(): Boolean =
        this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'
}
