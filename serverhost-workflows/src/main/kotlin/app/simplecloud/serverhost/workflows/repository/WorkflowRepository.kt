package app.simplecloud.serverhost.workflows.repository

import app.simplecloud.serverhost.workflows.config.WorkflowConfig
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.apache.logging.log4j.LogManager
import org.spongepowered.configurate.ConfigurateException
import org.spongepowered.configurate.yaml.YamlConfigurationLoader
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference

/**
 * The workflow files (`.yml`) below [directory], looked up by their id (see [WorkflowId]). [loadAndWatch] reads them
 * and starts watching the directory, so that a created, changed or deleted file, also one in a directory moved in or
 * out, is read again or forgotten; the watcher runs in [scope] until [close] or until the scope is cancelled. A file
 * that can't be read is logged and skipped.
 *
 * One instance is created where the runtime is assembled and shared with everything that looks workflows up.
 */
class WorkflowRepository(
    private val directory: Path,
    scope: CoroutineScope,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    private val logger = LogManager.getLogger(WorkflowRepository::class.java)
    private val watcher = DirectoryTreeWatcher(directory, scope, ioDispatcher, ::refresh)

    // Keeps insertion order: when two files have the same id, findById returns the one read first.
    private val workflows = AtomicReference<Map<Path, LoadedWorkflow>>(emptyMap())

    /** The workflow with [id], for example `internal/setup`, or null if no file has that id. */
    fun findById(id: String): WorkflowConfig? {
        val workflowId = WorkflowId.parse(id)
        val loaded = workflows.get().values.firstOrNull { workflow -> workflow.id == workflowId }
        return loaded?.config
    }

    /**
     * Creates [directory] if it is missing, starts watching it (see [DirectoryTreeWatcher.watch]) and reads every
     * workflow file below it.
     */
    fun loadAndWatch() {
        Files.createDirectories(directory)
        watcher.watch()
        val loaded = readAndStoreAll()
        logger.info("Loaded {} workflows", loaded.size)
    }

    /** Stops watching; a later [loadAndWatch] starts again. */
    fun close() {
        watcher.close()
    }

    private fun readAndStoreAll(): List<WorkflowConfig> {
        val workflowFiles = findWorkflowFiles(directory)
        return buildList {
            for (file in workflowFiles) {
                val workflow = readAndStore(file)
                if (workflow != null) {
                    add(workflow)
                }
            }
        }
    }

    // The workflow files at or below [root]; none if it doesn't exist.
    private fun findWorkflowFiles(root: Path): List<Path> {
        if (!Files.exists(root)) {
            return emptyList()
        }
        return try {
            Files.walk(root).use { paths -> paths.filter(::isWorkflowFile).toList() }
        } catch (error: IOException) {
            logger.error("Error walking the workflows directory {}: {}", root, error.message)
            emptyList()
        } catch (error: UncheckedIOException) {
            logger.error("Error walking the workflows directory {}: {}", root, error.message)
            emptyList()
        }
    }

    // Brings the workflows at or below [path] up to date: forgets those whose file is gone and reads the others again.
    // Then logs how many workflows are loaded in all, as loadAndWatch does.
    private fun refresh(path: Path) {
        val deletedFiles = workflows.get().keys.filter { file -> isDeletedBelow(file, path) }
        workflows.updateAndGet { current -> current - deletedFiles.toSet() }
        val workflowFiles = findWorkflowFiles(path)
        for (file in workflowFiles) {
            readAndStore(file)
        }
        logger.info("Loaded {} workflows", workflows.get().size)
    }

    private fun isDeletedBelow(file: Path, path: Path): Boolean {
        return file.startsWith(path) && !Files.exists(file)
    }

    // Stores the workflow in [file] under its path. Returns null if it cannot be read; a workflow read from it before
    // stays.
    private fun readAndStore(file: Path): WorkflowConfig? {
        val config = readWorkflow(file) ?: return null
        val id = WorkflowId.fromRelativePath(directory.relativize(file))
        val loaded = LoadedWorkflow(id, config)
        workflows.updateAndGet { current -> current + (file to loaded) }
        return config
    }

    // The workflow in [file], or null, after logging why, if it can't be read.
    private fun readWorkflow(file: Path): WorkflowConfig? {
        return try {
            val loader = YamlConfigurationLoader.builder().path(file).build()
            val node = loader.load()
            WorkflowCacheMigration.migrate(directory.relativize(file), node)
            node.get(WorkflowConfig::class.java)
        } catch (error: ConfigurateException) {
            logger.error("Could not read workflow file {}. Make sure it's correctly formatted! {}", file, error.message)
            null
        }
    }

    private fun isWorkflowFile(path: Path): Boolean {
        return Files.isRegularFile(path) && path.toString().endsWith(YAML_EXTENSION)
    }

    /** A workflow read from a file, with the id it is looked up by. */
    private data class LoadedWorkflow(val id: WorkflowId, val config: WorkflowConfig)

    private companion object {
        const val YAML_EXTENSION = ".yml"
    }
}
