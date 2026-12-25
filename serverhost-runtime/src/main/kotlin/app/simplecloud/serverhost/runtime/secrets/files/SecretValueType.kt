package app.simplecloud.serverhost.runtime.secrets.files

import app.simplecloud.serverhost.configurator.ScalarValue
import java.util.Locale

/**
 * The type a placeholder asks for after a `|`, such as `{{ env.REDIS_PORT | int }}`. YAML, JSON and TOML get the value
 * unquoted; properties and text files get its [ScalarValue.text].
 */
internal enum class SecretValueType(val filterName: String, val requirement: String) {
    INT("int", "an integer") {
        override fun parse(value: String): ScalarValue? = when (val number = value.toLongOrNull()) {
            null -> null
            else -> ScalarValue.Integer(number)
        }
    },

    BOOL("bool", "true or false") {
        override fun parse(value: String): ScalarValue? =
            when (val flag = value.lowercase(Locale.ROOT).toBooleanStrictOrNull()) {
                null -> null
                else -> ScalarValue.Bool(flag)
            }
    },

    FLOAT("float", "a decimal number") {
        override fun parse(value: String): ScalarValue? {
            if (!decimalNotation.matches(value)) return null
            val number = value.toDouble()
            return when {
                number.isFinite() -> ScalarValue.Decimal(number)
                else -> null
            }
        }
    },
    ;

    /** [value] as this type, or null if it isn't one. */
    abstract fun parse(value: String): ScalarValue?

    companion object {
        fun fromFilterName(name: String): SecretValueType? = entries.firstOrNull { type -> type.filterName == name }
    }
}

// Kotlin also parses NaN, Infinity, hexadecimal and a trailing f or d, which config files don't read as numbers.
private val decimalNotation = Regex("[-+]?(\\d+(\\.\\d*)?|\\.\\d+)([eE][-+]?\\d+)?")
