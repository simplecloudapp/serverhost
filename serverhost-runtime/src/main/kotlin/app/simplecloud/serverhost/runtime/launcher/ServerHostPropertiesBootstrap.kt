package app.simplecloud.serverhost.runtime.launcher

import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.parameters.options.Option
import com.github.ajalt.clikt.sources.PropertiesValueSource
import com.github.ajalt.clikt.sources.ValueSource
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.exists

object ServerHostPropertiesBootstrap {

    const val FILE_NAME = "serverhost.properties"

    /**
     * A value source that reads the properties file at [path], with the options' envvar names as keys. Before the
     * first value is read, the file is created with [propertyDefaults] if neither it nor any of the environment
     * variables in [getenv] exist.
     */
    fun valueSource(
        path: Path,
        propertyDefaults: () -> Map<String, String>,
        getenv: (String) -> String?,
    ): ValueSource {
        return object : ValueSource {
            // Created on the first lookup: the envvar names are read through the Context of the parse, and the file
            // is only written once the command is parsed.
            private val propertiesValueSource = AtomicReference<ValueSource?>(null)

            override fun getValues(context: Context, option: Option): List<ValueSource.Invocation> {
                val existingSource = propertiesValueSource.get()
                val source = when (existingSource) {
                    null -> createValueSource(context)
                    else -> existingSource
                }
                return source.getValues(context, option)
            }

            private fun createValueSource(context: Context): ValueSource {
                val options = context.command.registeredOptions()
                val envvarKeys = options.mapNotNull { option -> findEnvvarKey(context, option) }
                val distinctEnvvarKeys = envvarKeys.distinct()
                ensureDefaultFile(path, distinctEnvvarKeys, propertyDefaults, getenv)

                val source = PropertiesValueSource.from(path, requireValid = false, getKey = ValueSource.envvarKey())
                propertiesValueSource.set(source)
                return source
            }
        }
    }

    // `null` for an option without an envvar.
    private fun findEnvvarKey(context: Context, option: Option): String? {
        val readEnvvarKey = ValueSource.envvarKey()
        val envvarKey = readEnvvarKey(context, option)
        return when {
            envvarKey.isBlank() -> null
            else -> envvarKey
        }
    }

    /**
     * Writes [propertyDefaults] for [envvarKeys] to a new file at [path], unless the file exists or [getenv] has one
     * of the [envvarKeys]; only then are the defaults computed.
     */
    internal fun ensureDefaultFile(
        path: Path,
        envvarKeys: List<String>,
        propertyDefaults: () -> Map<String, String>,
        getenv: (String) -> String?,
    ) {
        val configuredByEnvironment = envvarKeys.any { key -> getenv(key) != null }
        if (path.exists() || configuredByEnvironment) {
            return
        }

        val parent = path.parent
        if (parent != null) {
            Files.createDirectories(parent)
        }
        val content = buildDefaultContent(envvarKeys, propertyDefaults())
        Files.writeString(path, content)
    }

    private fun buildDefaultContent(
        envvarKeys: List<String>,
        propertyDefaults: Map<String, String>,
    ): String = buildString {
        appendLine("# SimpleCloud ServerHost configuration")
        appendLine("# Environment variables with the same names override these values.")
        appendLine()

        for (key in envvarKeys) {
            val value = propertyDefaults[key]
            if (value != null) appendLine("$key=$value")
        }
    }
}
