package app.simplecloud.serverhost.runtime.secrets.files

import java.nio.file.Path

internal class SecretFileAccessLock(
    val owner: Thread,
    val paths: List<Path>,
    val write: Boolean,
) {

    fun conflictsWith(other: SecretFileAccessLock): Boolean {
        if (owner == other.owner || (!write && !other.write)) return false
        return paths.any { path ->
            other.paths.any { otherPath -> path.startsWith(otherPath) || otherPath.startsWith(path) }
        }
    }
}
