package app.simplecloud.serverhost.configurator

import java.nio.file.Path

/**
 * [path] resolved below [directory], so that a configurator can't name a file outside it. A leading `/` is dropped,
 * as configurators always did: `/server.properties` is `server.properties` below [directory]. Fails if the result is
 * [directory] itself or the path leads outside it through `..`.
 *
 * Symbolic links are followed. Blueprints can't create them in a server directory (copying turns links into files or
 * empty directories, and decompressing writes link entries as plain files), so a link there was made by the server,
 * its plugins or the machine's owner, who are trusted anyway.
 */
internal fun resolveBelow(directory: Path, path: String): Path {
    val relativePath = Path.of(path.trimStart('/'))
    val normalizedDirectory = directory.toAbsolutePath().normalize()
    val resolvedPath = normalizedDirectory.resolve(relativePath).normalize()
    require(resolvedPath.startsWith(normalizedDirectory) && resolvedPath != normalizedDirectory) {
        "Path must lead to a file below $normalizedDirectory: $path"
    }
    return resolvedPath
}
