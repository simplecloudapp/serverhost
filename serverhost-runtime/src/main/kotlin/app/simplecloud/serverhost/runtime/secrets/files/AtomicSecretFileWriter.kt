package app.simplecloud.serverhost.runtime.secrets.files

import app.simplecloud.serverhost.shared.files.replaceAtomically
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermission

internal class AtomicSecretFileWriter : SecretFileWriter {

    override fun write(plan: SecretMaterializationPlan): Boolean {
        if (plan.currentContent == plan.materializedContent) return false
        val latestContent = Files.readString(plan.file, StandardCharsets.UTF_8)
        require(latestContent == plan.currentContent) {
            "Secret-managed file changed while secrets were being applied: ${plan.relativePath}"
        }

        val permissions = readPosixPermissions(plan.file)
        val temporaryDirectory = plan.serverDirectory.resolve(SecretFileManifestStore.relativePath).parent
        SecretFilePathPolicy.ensureSafeDirectory(plan.serverDirectory, temporaryDirectory)
        val temporaryFile = Files.createTempFile(temporaryDirectory, ".materialize-", ".tmp")
        try {
            Files.writeString(
                temporaryFile,
                plan.materializedContent,
                StandardCharsets.UTF_8,
                StandardOpenOption.TRUNCATE_EXISTING,
            )
            if (permissions != null) Files.setPosixFilePermissions(temporaryFile, permissions)
            replaceAtomically(temporaryFile, plan.file)
        } finally {
            Files.deleteIfExists(temporaryFile)
        }
        return true
    }

    // Null where the file system has no POSIX permissions or they can't be read; the file then keeps the temporary
    // file's permissions.
    private fun readPosixPermissions(path: Path): Set<PosixFilePermission>? {
        return try {
            Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS)
        } catch (_: UnsupportedOperationException) {
            null
        } catch (_: IOException) {
            null
        }
    }
}
