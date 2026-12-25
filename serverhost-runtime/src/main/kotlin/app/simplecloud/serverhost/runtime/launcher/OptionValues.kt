package app.simplecloud.serverhost.runtime.launcher

import com.github.ajalt.clikt.core.BadParameterValue
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.apache.logging.log4j.LogManager
import java.nio.file.Path
import kotlin.time.Duration
import kotlin.time.DurationUnit
import kotlin.time.toDuration

// The parsers of the start command's option values. Each throws a BadParameterValue whose message names the option by
// its envvar. Clikt adds the command-line flag (`invalid value for --port-range: …`), but most installations set their
// options in serverhost.properties, which uses the envvar names.
//
// A serverhost updates itself, so a value that an older release accepted must not stop a newer one from starting. A
// parser that now rejects such a value logs a warning naming the option and returns the option's default instead.

private val logger = LogManager.getLogger(ServerHostStartCommand::class.java)

private val DURATION_UNITS = mapOf(
    "ms" to DurationUnit.MILLISECONDS,
    "s" to DurationUnit.SECONDS,
    "m" to DurationUnit.MINUTES,
    "h" to DurationUnit.HOURS,
)
private val DURATION_PATTERN = Regex("^(\\d+)(ms|s|m|h)$")
private val PORTS = 0..65535

/**
 * The controller's base URL: an HTTP or HTTPS URL. A URL whose host can't be reached is valid; the startup retries it.
 */
internal fun parseControllerUrl(value: String): String {
    val url = value.toHttpUrlOrNull()
    return when (url) {
        null -> throw BadParameterValue("CONTROLLER_URL is not a valid URL: '$value'")
        else -> value
    }
}

/** A duration such as `500ms`, `30s`, `2m` or `1h`, for the option [optionName]. */
internal fun parseDuration(optionName: String, value: String): Duration {
    val normalized = value.trim().lowercase()
    val match = DURATION_PATTERN.matchEntire(normalized)
        ?: throw BadParameterValue(
            "$optionName: invalid duration '$value'. Expected format like '30s', '2m', '500ms', '1h'.",
        )

    val amount = match.groupValues[1].toLongOrNull()
        ?: throw BadParameterValue("$optionName: invalid duration value '$value'.")
    val unit = DURATION_UNITS.getValue(match.groupValues[2])
    return amount.toDuration(unit)
}

/**
 * The maximum duration of the update or restart command: a duration like [parseDuration] reads, longer than zero. Zero
 * ended the command right after it started. Older releases accepted it, so for zero this logs a warning naming
 * [optionName] and returns [default].
 */
internal fun parseMaxCommandDuration(optionName: String, value: String, default: Duration): Duration {
    val duration = parseDuration(optionName, value)
    return when {
        duration > Duration.ZERO -> duration
        else -> warnAndUseDefaultDuration(optionName, value, default)
    }
}

private fun warnAndUseDefaultDuration(optionName: String, value: String, default: Duration): Duration {
    logger.warn(
        "Ignoring {}={}: the duration must be longer than zero. Using the default {} instead.",
        optionName,
        value,
        default,
    )
    return default
}

/**
 * A port range `start-end` of port numbers, `start` not after `end`. Older releases accepted ports above 65535, so for
 * such a range this logs a warning naming [optionName] and returns [default].
 */
internal fun parsePortRange(optionName: String, value: String, default: IntRange): IntRange {
    val parts = value.split("-")
    if (parts.size != 2) {
        throw BadParameterValue("$optionName must be in format 'start-end'")
    }

    val start = parsePortNumber(optionName, parts[0])
    val end = parsePortNumber(optionName, parts[1])
    if (start > end) {
        throw BadParameterValue("$optionName: the start port must be less than or equal to the end port")
    }
    val rangeHasOnlyPorts = start in PORTS && end in PORTS
    return when {
        rangeHasOnlyPorts -> start..end
        else -> warnAndUseDefaultPortRange(optionName, value, default)
    }
}

private fun warnAndUseDefaultPortRange(optionName: String, value: String, default: IntRange): IntRange {
    logger.warn(
        "Ignoring {}={}: ports go from 0 to 65535. Using the default {}-{} instead.",
        optionName,
        value,
        default.first,
        default.last,
    )
    return default
}

/** A port from 0 to 65535, for the option [optionName]. */
internal fun parsePort(optionName: String, value: String): Int {
    val port = parsePortNumber(optionName, value)
    if (port !in PORTS) {
        throw BadParameterValue("$optionName: port $port is not between 0 and 65535")
    }
    return port
}

private fun parsePortNumber(optionName: String, value: String): Int =
    value.toIntOrNull() ?: throw BadParameterValue("$optionName: '$value' is not a port number")

/** Comma-separated file browser root directories, for the option [optionName]; at least one. */
internal fun parseFileBrowserRoots(optionName: String, value: String): List<Path> {
    val entries = value.split(",")
    val trimmedEntries = entries.map(String::trim)
    val rootNames = trimmedEntries.filter(String::isNotEmpty)
    if (rootNames.isEmpty()) {
        throw BadParameterValue("$optionName needs at least one file browser root")
    }
    return rootNames.map { rootName -> Path.of(rootName) }
}
