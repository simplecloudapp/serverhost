package app.simplecloud.serverhost.configurator

import app.simplecloud.serverhost.configurator.format.ScalarText
import java.math.BigDecimal

/**
 * A value written into a config file. YAML, JSON and TOML write numbers and booleans unquoted; properties and text
 * files only have [text].
 */
sealed interface ScalarValue {

    /** The value as a format reads it back, so that a rendered file can be checked against the expected values. */
    val text: String

    /** The value as YAML and TOML spell it. */
    val literal: String

    data class Text(override val text: String) : ScalarValue {
        override val literal: String get() = ScalarText.quote(text)
    }

    data class Integer(val value: Long) : ScalarValue {
        override val text: String get() = value.toString()
        override val literal: String get() = text
    }

    data class Bool(val value: Boolean) : ScalarValue {
        override val text: String get() = value.toString()
        override val literal: String get() = text
    }

    data class Decimal(val value: Double) : ScalarValue {
        init {
            require(value.isFinite()) { "A decimal value must be finite" }
        }

        override val text: String get() = value.toString()

        // Older YAML readers take an exponent without a sign for a string, so spell the number out.
        override val literal: String
            get() {
                if ('E' !in text) return text
                val plain = BigDecimal.valueOf(value).toPlainString()
                return when {
                    '.' in plain -> plain
                    else -> "$plain.0"
                }
            }
    }
}
