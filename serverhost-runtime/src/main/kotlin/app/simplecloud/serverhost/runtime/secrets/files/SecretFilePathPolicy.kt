package app.simplecloud.serverhost.runtime.secrets.files

import app.simplecloud.serverhost.runtime.SERVER_INTERNAL_DIRECTORY
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

internal object SecretFilePathPolicy {

    fun validateRelative(configuredPath: String): Path {
        require(configuredPath.isNotBlank()) { "Secret-managed file paths must not be blank" }
        val path = Path.of(configuredPath)
        require(!path.isAbsolute) { "Secret-managed file paths must be relative: $configuredPath" }
        val normalizedPath = path.normalize()
        require(
            normalizedPath.nameCount > 0 &&
                normalizedPath.toString().isNotBlank() &&
                normalizedPath.toString() != ".",
        ) {
            "Secret-managed file path must identify a file: $configuredPath"
        }
        require(normalizedPath.none { segment -> segment.toString() == ".." }) {
            "Secret-managed file path escapes the server directory: $configuredPath"
        }
        require(!isInternal(normalizedPath)) {
            "Secret-managed files cannot be inside .simplecloud: $configuredPath"
        }
        return normalizedPath
    }

    fun relative(serverDirectory: Path, file: Path): Path? {
        if (!file.startsWith(serverDirectory) || file == serverDirectory) return null
        return validateRelative(serverDirectory.relativize(file).toString())
    }

    fun isInternal(relativePath: Path): Boolean =
        relativePath.nameCount > 0 &&
            relativePath.getName(0).toString().equals(SERVER_INTERNAL_DIRECTORY, ignoreCase = true)

    fun requireSafeExisting(root: Path, path: Path) {
        val normalizedPath = path.toAbsolutePath().normalize()
        require(normalizedPath.startsWith(root)) { "Path escapes its managed root: $path" }
        for (current in pathsBelow(root, normalizedPath)) {
            require(Files.exists(current, LinkOption.NOFOLLOW_LINKS)) { "Required path is missing: $path" }
            require(!Files.isSymbolicLink(current)) { "Symbolic links are not allowed in managed paths: $path" }
        }
    }

    fun ensureSafeDirectory(root: Path, directory: Path) {
        require(directory.startsWith(root)) { "Internal secret directory escapes the server directory" }
        for (current in pathsBelow(root, directory)) {
            when {
                Files.exists(current, LinkOption.NOFOLLOW_LINKS) -> requireSafeInternalDirectory(current)
                else -> Files.createDirectory(current)
            }
        }
    }

    private fun requireSafeInternalDirectory(directory: Path) {
        require(!Files.isSymbolicLink(directory)) { "Symbolic links are not allowed in internal secret paths" }
        require(Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            "Internal secret path is not a directory: $directory"
        }
    }

    // Each path from the first segment below root down to path itself, in that order.
    private fun pathsBelow(root: Path, path: Path): List<Path> {
        val relativePath = root.relativize(path)
        return (1..relativePath.nameCount).map { segmentCount -> root.resolve(relativePath.subpath(0, segmentCount)) }
    }
}
