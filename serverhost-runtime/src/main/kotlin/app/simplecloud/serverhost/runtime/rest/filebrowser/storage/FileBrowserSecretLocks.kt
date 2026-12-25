package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import app.simplecloud.serverhost.runtime.secrets.files.SecretFileAccessCoordinator
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileManifestStore
import java.nio.file.Path

/**
 * Takes the secret file locks for file browser paths, so that a read or change through the file browser doesn't
 * interleave with a materialization. A path inside a server directory is locked through that whole directory, the
 * scope a materialization locks; a path outside one is locked by itself.
 */
internal class FileBrowserSecretLocks(
    private val coordinator: SecretFileAccessCoordinator,
) {

    fun <T> read(path: Path, action: () -> T): T {
        return coordinator.read(lockScope(path), action)
    }

    fun <T> write(vararg paths: Path, action: () -> T): T {
        val scopes = paths.map(::lockScope)
        return coordinator.write(scopes, action)
    }

    private fun lockScope(path: Path): Path {
        return SecretFileManifestStore.findServerDirectory(path) ?: path
    }
}
