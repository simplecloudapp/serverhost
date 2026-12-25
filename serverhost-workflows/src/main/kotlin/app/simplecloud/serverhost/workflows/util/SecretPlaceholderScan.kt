package app.simplecloud.serverhost.workflows.util

/**
 * How far a byte stream has got towards the ASCII prefix of a `{{ secrets.<key> }}` or `{{ env.<key> }}` expression:
 * two opening braces, any whitespace or further opening braces, then `secrets.` or `env.`.
 *
 * A scan is an immutable value: [next] returns the scan after one more byte and [accept] the scan after a buffer, so
 * a prefix can span buffers. Only a partly matched keyword needs a new scan; every other step returns a shared one,
 * so scanning a large file hardly allocates.
 *
 * @property keyword The keyword being matched in [Phase.IN_KEYWORD], otherwise empty
 * @property matched How many characters of [keyword] are matched
 */
internal data class SecretPlaceholderScan(
    val phase: Phase,
    val keyword: String,
    val matched: Int,
) {

    val found: Boolean
        get() = phase == Phase.FOUND

    /**
     * The scan after the first [length] bytes of [buffer].
     */
    fun accept(buffer: ByteArray, length: Int): SecretPlaceholderScan = afterBytes(this, buffer, 0, length)

    /**
     * The scan after one more byte, given as a value from 0 to 255.
     */
    fun next(byte: Int): SecretPlaceholderScan = when (phase) {
        Phase.START -> restartWith(byte)

        Phase.ONE_OPEN_BRACE -> when (byte) {
            OPEN_BRACE -> BRACES_SEEN
            else -> NOTHING_SEEN
        }

        Phase.OPEN_BRACES -> afterOpenBraces(byte)

        Phase.IN_KEYWORD -> inKeyword(byte)

        Phase.FOUND -> this
    }

    private fun afterOpenBraces(byte: Int): SecretPlaceholderScan = when {
        byte == OPEN_BRACE || isWhitespace(byte) -> this
        byte == SECRET_KEYWORD[0].code -> SecretPlaceholderScan(Phase.IN_KEYWORD, SECRET_KEYWORD, 1)
        byte == ENVIRONMENT_KEYWORD[0].code -> SecretPlaceholderScan(Phase.IN_KEYWORD, ENVIRONMENT_KEYWORD, 1)
        else -> restartWith(byte)
    }

    private fun inKeyword(byte: Int): SecretPlaceholderScan = when {
        byte != keyword[matched].code -> restartWith(byte)
        matched + 1 == keyword.length -> PLACEHOLDER_FOUND
        else -> copy(matched = matched + 1)
    }

    /**
     * The phases of a scan, in the order a placeholder passes them.
     */
    enum class Phase {
        START,
        ONE_OPEN_BRACE,
        OPEN_BRACES,
        IN_KEYWORD,
        FOUND,
    }

    companion object {
        /**
         * A scan that has seen nothing yet.
         */
        val NOTHING_SEEN = SecretPlaceholderScan(Phase.START, "", 0)

        private val ONE_BRACE_SEEN = SecretPlaceholderScan(Phase.ONE_OPEN_BRACE, "", 0)
        private val BRACES_SEEN = SecretPlaceholderScan(Phase.OPEN_BRACES, "", 0)
        private val PLACEHOLDER_FOUND = SecretPlaceholderScan(Phase.FOUND, "", 0)

        private const val BYTE_MASK = 0xff
        private const val SECRET_KEYWORD = "secrets."
        private const val ENVIRONMENT_KEYWORD = "env."
        private const val OPEN_BRACE = '{'.code
        private const val SPACE = ' '.code
        private const val TAB = '\t'.code
        private const val LINE_FEED = '\n'.code
        private const val VERTICAL_TAB = 0x0b
        private const val FORM_FEED = '\u000c'.code
        private const val CARRIAGE_RETURN = '\r'.code

        /**
         * Folds [next] over the bytes of [buffer] from [index] until [length], starting with [current]. Tail
         * recursive, so the compiler turns it into a loop; a plain loop would need the `var` the style guide forbids.
         */
        private tailrec fun afterBytes(
            current: SecretPlaceholderScan,
            buffer: ByteArray,
            index: Int,
            length: Int,
        ): SecretPlaceholderScan = when (index) {
            length -> current
            else -> afterBytes(current.next(buffer[index].toInt() and BYTE_MASK), buffer, index + 1, length)
        }

        /**
         * A scan that starts over at [byte]: an opening brace may begin the next placeholder.
         */
        private fun restartWith(byte: Int): SecretPlaceholderScan = when (byte) {
            OPEN_BRACE -> ONE_BRACE_SEEN
            else -> NOTHING_SEEN
        }

        private fun isWhitespace(byte: Int): Boolean =
            byte == SPACE ||
                byte == TAB ||
                byte == LINE_FEED ||
                byte == VERTICAL_TAB ||
                byte == FORM_FEED ||
                byte == CARRIAGE_RETURN
    }
}
