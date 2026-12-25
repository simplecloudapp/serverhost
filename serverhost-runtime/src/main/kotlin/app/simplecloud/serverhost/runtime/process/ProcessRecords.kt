package app.simplecloud.serverhost.runtime.process

import app.simplecloud.serverhost.shared.GenericEnumSerializer
import org.apache.logging.log4j.LogManager
import org.spongepowered.configurate.ConfigurationNode
import org.spongepowered.configurate.kotlin.objectMapperFactory
import org.spongepowered.configurate.yaml.NodeStyle
import org.spongepowered.configurate.yaml.YamlConfigurationLoader
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries

/**
 * One YAML file per started process in [directory], holding its [ProcessRecord]. Callers may keep more data in the
 * same file; servers keep their whole deployment information there.
 */
class ProcessRecords(private val directory: Path) {

    fun load(id: String): ConfigurationNode = createLoader(id).load()

    fun save(id: String, node: ConfigurationNode) = createLoader(id).save(node)

    fun delete(id: String) {
        Files.deleteIfExists(resolveFile(id))
    }

    /**
     * Loads every file by its ID. Files that can't be read are logged and skipped; if the directory can't be listed,
     * that is logged and there are none.
     */
    fun loadAll(): Map<String, ConfigurationNode> {
        if (!directory.exists()) return emptyMap()
        val files = try {
            directory.listDirectoryEntries("*.yml")
        } catch (exception: IOException) {
            logger.error("Failed to list the process records in $directory", exception)
            return emptyMap()
        }
        return buildMap {
            for (file in files) {
                val id = file.fileName.toString().removeSuffix(".yml")
                val node = loadOrNull(id)
                if (node != null) put(id, node)
            }
        }
    }

    @Suppress("TooGenericExceptionCaught") // one file that can't be read, for whatever reason, must not hide the others
    private fun loadOrNull(id: String): ConfigurationNode? = try {
        load(id)
    } catch (exception: Exception) {
        logger.error("Failed to read the process record ${resolveFile(id)}; skipping it", exception)
        null
    }

    private fun resolveFile(id: String): Path = directory.resolve("$id.yml")

    private fun createLoader(id: String): YamlConfigurationLoader = YamlConfigurationLoader.builder()
        .path(resolveFile(id))
        .nodeStyle(NodeStyle.BLOCK)
        .defaultOptions { options ->
            options.serializers { builder ->
                builder.registerAnnotatedObjects(objectMapperFactory())
                builder.register(Enum::class.java, GenericEnumSerializer)
            }
        }.build()

    private companion object {
        private val logger = LogManager.getLogger(ProcessRecords::class.java)
    }
}
