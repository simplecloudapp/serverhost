package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import app.simplecloud.serverhost.runtime.rest.RestApiRequestException
import app.simplecloud.serverhost.runtime.rest.filebrowser.ignore.FileBrowserIgnoreRulesCache
import app.simplecloud.serverhost.runtime.rest.filebrowser.model.FileBrowserDirectoryResponse
import io.ktor.http.HttpStatusCode
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.io.path.name

/**
 * Owns the configured file-browser roots and resolves caller-supplied paths through the
 * root-specific safety rules.
 *
 * The root directories must exist when it is created.
 */
class FileBrowserPathResolver(
    configuredRoots: List<Path>,
    installDirectory: Path = configuredRoots.firstOrNull() ?: Path.of("."),
    private val pathVariables: Map<String, Path> = emptyMap(),
) {

    private val preparedInstallDirectory = installDirectory.toAbsolutePath().normalize()
    private val roots: List<ConfiguredFileBrowserRoot> = assignStableIds(
        orderInstallRootFirst(normalizeRoots(configuredRoots)),
    )

    val publicRoots = roots.map(ConfiguredFileBrowserRoot::toPublicRoot)
    val installRootId = roots.firstOrNull { root -> root.directory == preparedInstallDirectory }?.id
        ?: error("File browser roots must include the serverhost install directory: $preparedInstallDirectory")

    init {
        roots.forEach { root ->
            require(!Files.isSymbolicLink(root.directory)) {
                "File browser root must not be a symbolic link: ${root.directory}"
            }
            require(Files.isDirectory(root.directory)) {
                "File browser root is not a directory: ${root.directory}"
            }
        }
    }

    /**
     * Finds the file [requestedPath] names below the root [rootId], which is a root ID or a path variable such as
     * `{{ cache-dir }}`, from the text alone: it doesn't look at the disk, so that a caller can check the permission
     * for the path before anything about the disk is revealed. Leading and trailing `/` are ignored and `.` is
     * resolved. It refuses a path with a `\`, a blank name or a `..` in it. Before the operation uses the path,
     * [rejectProtected] must accept it.
     */
    internal fun locate(rootId: String, requestedPath: String?): FileBrowserPath {
        val relativePath = normalizeRequestedPath(requestedPath)
        val variableMatch = VARIABLE_ROOT_PATTERN.matchEntire(rootId)
        return when (variableMatch) {
            null -> locateInConfiguredRoot(rootId, relativePath)
            else -> locateInVariableRoot(rootId, variableMatch.groupValues[1], relativePath)
        }
    }

    /**
     * Refuses [path], found by [locate], if it has a reserved name or a symbolic link in it, or is ignored. Ignore
     * rules for directories apply when [expectedDirectory] is true, or when it is null and the path is an existing
     * directory; a caller that is about to create the path passes the type it will create.
     */
    internal fun rejectProtected(path: FileBrowserPath, expectedDirectory: Boolean? = null) {
        path.root.rejectUnsafePath(path.absolute)
        rejectIgnored(path, expectedDirectory)
    }

    /**
     * Refuses [destination], found by [locate], as the destination of moving [source] like [rejectProtected]. The
     * destination doesn't exist yet; it will be what [source] is, so ignore rules for directories apply to it when
     * [source] is a directory.
     */
    internal fun rejectProtectedMoveDestination(destination: FileBrowserPath, source: FileBrowserPath) {
        val sourceIsDirectory = Files.isDirectory(source.absolute, LinkOption.NOFOLLOW_LINKS)
        rejectProtected(destination, expectedDirectory = sourceIsDirectory)
    }

    /**
     * Locates which configured root contains [directory] and returns it as a root and a relative path, or null when
     * no root contains it, it doesn't exist or it is ignored. Throws a 403 [RestApiRequestException] when it has a
     * reserved name or a symbolic link in it.
     */
    fun resolveDirectoryUnderAnyRoot(directory: Path): FileBrowserDirectoryResponse? {
        val normalized = directory.toAbsolutePath().normalize()
        if (!Files.isDirectory(normalized)) {
            return null
        }

        for (root in collectContainingRoots(normalized)) {
            root.rejectUnsafePath(normalized)
            if (root.canExposeDirectory(normalized)) {
                return root.toDirectoryResponse(normalized)
            }
        }
        return null
    }

    private fun locateInConfiguredRoot(rootId: String, relativePath: String): FileBrowserPath {
        val root = roots.firstOrNull { root -> root.id == rootId }
            ?: throw RestApiRequestException("Unknown root", HttpStatusCode.NotFound)
        val absolutePath = root.directory.resolve(relativePath)
        return FileBrowserPath(rootId, root.directory, root, absolutePath)
    }

    private fun locateInVariableRoot(rootId: String, variableName: String, relativePath: String): FileBrowserPath {
        val variableDirectory = pathVariables[variableName]?.toAbsolutePath()?.normalize()
            ?: throw RestApiRequestException("Unknown path variable", HttpStatusCode.NotFound)
        val absolutePath = variableDirectory.resolve(relativePath)
        val root = collectContainingRoots(absolutePath).firstOrNull()
            ?: throw RestApiRequestException("Variable path is not under a configured root", HttpStatusCode.Forbidden)
        return FileBrowserPath(rootId, variableDirectory, root, absolutePath)
    }

    // The requested path relative to its root, with `/` between the names and no `.` left.
    private fun normalizeRequestedPath(requestedPath: String?): String {
        val trimmedPath = requestedPath.orEmpty().trim().trim('/')
        if ('\\' in trimmedPath) {
            throw RestApiRequestException("Paths must not contain a backslash", HttpStatusCode.BadRequest)
        }
        val names = when {
            trimmedPath.isEmpty() -> emptyList()
            else -> trimmedPath.split('/')
        }
        for (name in names) {
            rejectUnusableName(name)
        }
        val namesWithoutCurrentDirectory = names.filter { name -> name != "." }
        return namesWithoutCurrentDirectory.joinToString("/")
    }

    // Every `..` is refused, also one that would stay inside the root: no request needs one.
    private fun rejectUnusableName(name: String) {
        when {
            name.isBlank() -> throw RestApiRequestException(
                "Paths must not contain blank names",
                HttpStatusCode.BadRequest,
            )

            name == ".." -> throw RestApiRequestException(
                "Parent directory traversal is not allowed",
                HttpStatusCode.Forbidden,
            )
        }
    }

    private fun rejectIgnored(path: FileBrowserPath, expectedDirectory: Boolean?) {
        val isRootDirectory = path.absolute == path.root.directory
        val isDirectory = expectedDirectory ?: Files.isDirectory(path.absolute, LinkOption.NOFOLLOW_LINKS)
        val isIgnored =
            !isRootDirectory && path.root.isIgnored(path.absolute, isDirectory, FileBrowserIgnoreRulesCache())
        if (isIgnored) {
            throw RestApiRequestException("Path is ignored", HttpStatusCode.Forbidden)
        }
    }

    // The most specific root first.
    private fun collectContainingRoots(directory: Path): List<ConfiguredFileBrowserRoot> {
        return roots
            .filter { root -> root.contains(directory) }
            .sortedByDescending { root -> root.directory.nameCount }
    }

    private fun normalizeRoots(configuredRoots: List<Path>): List<Path> {
        return configuredRoots
            .map { root -> root.toAbsolutePath().normalize() }
            .distinct()
    }

    private fun orderInstallRootFirst(rootDirectories: List<Path>): List<Path> {
        val installRoots = rootDirectories.filter { it == preparedInstallDirectory }
        val otherRoots = rootDirectories.filter { it != preparedInstallDirectory }
        return installRoots + otherRoots
    }

    private fun assignStableIds(rootDirectories: List<Path>): List<ConfiguredFileBrowserRoot> {
        return buildList {
            for (rootDirectory in rootDirectories) {
                val takenIds = map { root -> root.id }.toSet()
                val rootId = uniqueRootId(deriveRootId(rootDirectory), takenIds)
                add(ConfiguredFileBrowserRoot(rootId, rootDirectory))
            }
        }
    }

    private fun uniqueRootId(baseId: String, takenIds: Set<String>): String {
        val collisionIds = generateSequence(2) { collisionSuffix -> collisionSuffix + 1 }
            .map { collisionSuffix -> "$baseId-$collisionSuffix" }
        return (sequenceOf(baseId) + collisionIds).first { candidateId -> candidateId !in takenIds }
    }

    private fun deriveRootId(rootDirectory: Path): String {
        val preferredName = rootDirectory.fileName?.name.orEmpty().ifBlank { "root" }
        return sanitizeAsRootId(preferredName).ifBlank { "root" }
    }

    private fun sanitizeAsRootId(rawName: String): String {
        return rawName.lowercase().replace(Regex("[^a-z0-9._-]+"), "-").trim('-')
    }

    private companion object {
        val VARIABLE_ROOT_PATTERN = Regex("\\{\\{\\s*([a-z-]+)\\s*}}")
    }
}
