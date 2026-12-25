package app.simplecloud.serverhost.runtime.minecraft

import org.apache.logging.log4j.LogManager
import org.spongepowered.configurate.ConfigurateException
import org.spongepowered.configurate.ConfigurationNode
import org.spongepowered.configurate.yaml.YamlConfigurationLoader
import java.io.File
import java.nio.file.Paths
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Maps server software variants (e.g. Purpur, Pufferfish) to their base platform (e.g. Paper). Start workflows get
 * the mapped software as `mapped-software`, for example for the `every_<platform>` templates, and the Modrinth and
 * Hangar plugin sources look plugins up for the mapped software.
 *
 * The mappings come from [mappingsFile]. A changed file is read again on the next use, without a restart; a missing
 * or broken file means no mappings.
 *
 * Supports two configuration sections:
 * - 'platforms': Generic mappings for all use cases (templates, plugins, etc.)
 * - 'modrinth': Legacy section for backwards compatibility
 */
class PlatformMapper(
    private val mappingsFile: String = DEFAULT_MAPPINGS_FILE,
) {
    // Makes checking the file and reading it again one step, so that concurrent callers read and log a changed file
    // once instead of each of them.
    private val reloadLock = ReentrantLock()

    // Only read and written under reloadLock, which already makes access safe; it is an AtomicReference only because
    // the style guide allows no `var`, and an atomic is the holder it allows.
    private val loadedMappings = AtomicReference(LoadedMappings(emptyMap(), NEVER_LOADED))

    /**
     * Maps a platform name to its base platform equivalent.
     * Automatically reloads mappings if the configuration file has changed.
     * If no mapping exists, returns the original platform name in lowercase.
     *
     * @param platform The platform name to map
     * @return The mapped platform name (always lowercase)
     */
    fun mapPlatform(platform: String): String {
        val mappings = reloadIfChangedAndGet()

        val lowercasePlatform = platform.lowercase()
        val mapped = mappings[lowercasePlatform] ?: lowercasePlatform

        if (mapped != lowercasePlatform) {
            logger.debug("Mapped platform '{}' to '{}'", platform, mapped)
        }

        return mapped
    }

    private fun reloadIfChangedAndGet(): Map<String, String> = reloadLock.withLock {
        val current = reloadIfChanged(loadedMappings.get())
        loadedMappings.set(current)
        current.mappings
    }

    /** The mappings to use from now on: [current], or the file's mappings if it changed since. */
    private fun reloadIfChanged(current: LoadedMappings): LoadedMappings {
        val file = File(mappingsFile)
        val lastModified = when {
            file.exists() -> file.lastModified()
            else -> null
        }
        return when {
            lastModified == null && current.mappings.isNotEmpty() -> clearRemovedMappings()
            lastModified == null || lastModified == current.lastModified -> current
            current.lastModified == NEVER_LOADED -> LoadedMappings(loadMappings(), lastModified)
            else -> reloadChangedMappings(lastModified)
        }
    }

    private fun clearRemovedMappings(): LoadedMappings {
        logger.info("Platform mappings file removed, clearing mappings")
        return LoadedMappings(emptyMap(), NEVER_LOADED)
    }

    private fun reloadChangedMappings(lastModified: Long): LoadedMappings {
        logger.info("Platform mappings file changed, reloading...")
        return LoadedMappings(loadMappings(), lastModified)
    }

    /**
     * Loads the mappings from the 'platforms' section of the file, or else from the 'modrinth' section. Returns no
     * mappings if the file can't be read or has neither section.
     */
    private fun loadMappings(): Map<String, String> {
        val root = readMappingsFile() ?: return emptyMap()
        val platformsNode = root.node(PLATFORMS_SECTION)
        val modrinthNode = root.node(MODRINTH_SECTION)
        return when {
            !platformsNode.virtual() -> loadFromSection(platformsNode, PLATFORMS_SECTION)

            !modrinthNode.virtual() -> loadFromSection(modrinthNode, MODRINTH_SECTION)

            else -> {
                logger.warn(
                    "No '{}' or '{}' section found in platform mappings file",
                    PLATFORMS_SECTION,
                    MODRINTH_SECTION,
                )
                emptyMap()
            }
        }
    }

    // Returns null, after logging why, if the file can't be read.
    private fun readMappingsFile(): ConfigurationNode? {
        return try {
            val loader = YamlConfigurationLoader.builder()
                .path(Paths.get(mappingsFile))
                .build()
            loader.load()
        } catch (error: ConfigurateException) {
            logger.error("Failed to load platform mappings from {}", mappingsFile, error)
            null
        }
    }

    private fun loadFromSection(node: ConfigurationNode, sectionName: String): Map<String, String> {
        val result = buildMap {
            for ((key, value) in node.childrenMap()) {
                val sourceKey = key.toString().lowercase()
                val targetValue = value.string?.lowercase()
                if (targetValue != null) {
                    put(sourceKey, targetValue)
                    logger.debug("Loaded platform mapping: {} -> {}", sourceKey, targetValue)
                }
            }
        }

        logger.info("Loaded {} platform mappings from '{}' section in {}", result.size, sectionName, mappingsFile)
        return result
    }

    private data class LoadedMappings(
        val mappings: Map<String, String>,
        val lastModified: Long,
    )

    companion object {
        private val logger = LogManager.getLogger(PlatformMapper::class.java)
        const val DEFAULT_MAPPINGS_FILE = "options/platform-mappings.yml"
        private const val PLATFORMS_SECTION = "platforms"
        private const val MODRINTH_SECTION = "modrinth"

        // The lastModified of mappings that weren't read from the file.
        private const val NEVER_LOADED = 0L
    }
}
