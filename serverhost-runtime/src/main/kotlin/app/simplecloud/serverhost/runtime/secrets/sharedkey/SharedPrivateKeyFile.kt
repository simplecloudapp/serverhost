package app.simplecloud.serverhost.runtime.secrets.sharedkey

import app.simplecloud.serverhost.shared.files.replaceAtomically
import org.apache.logging.log4j.LogManager
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.security.GeneralSecurityException
import java.security.PrivateKey
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.moveTo
import kotlin.io.path.readText

private val logger = LogManager.getLogger(SharedKeyManager::class.java)

private val OWNER_ONLY = PosixFilePermissions.fromString("rw-------")

/**
 * Reads the local shared private key candidate from [privateKeyPath], after making the key file and its archives
 * readable only by their owner (see [restrictSharedPrivateKeyFiles]). An unreadable key file is
 * archived and treated as missing: one that can't be read ([IOException]), one without a PEM block
 * or with bad base64 ([IllegalArgumentException]), and one that doesn't hold a PKCS#8 RSA key
 * ([GeneralSecurityException]). A file that isn't UTF-8 is read with its malformed bytes replaced
 * by U+FFFD, so it has no PEM block.
 */
internal fun restrictAndLoadSharedPrivateKey(privateKeyPath: Path): PrivateKey? {
    restrictSharedPrivateKeyFiles(privateKeyPath)
    if (!privateKeyPath.exists()) {
        return null
    }
    return try {
        SharedKeyCrypto.parsePrivateKeyPem(privateKeyPath.readText())
    } catch (e: IOException) {
        discardUnreadableSharedPrivateKey(privateKeyPath, e)
    } catch (e: IllegalArgumentException) {
        discardUnreadableSharedPrivateKey(privateKeyPath, e)
    } catch (e: GeneralSecurityException) {
        discardUnreadableSharedPrivateKey(privateKeyPath, e)
    }
}

/**
 * Saves [key] to [privateKeyPath], readable only by its owner where the file system has POSIX permissions. The key is
 * written to a temporary file in the same directory, forced to the disk and then moved over [privateKeyPath] (see
 * [replaceAtomically]), and the directory is forced to the disk after the move where the system allows it. So a failed
 * write or a power loss leaves the previous key file as it was, or no key file for a first key, or the whole new one;
 * without forcing the temporary file, a power loss right after the move could leave an empty or partly written one.
 */
internal fun writeSharedPrivateKey(privateKeyPath: Path, key: PrivateKey) {
    val directory = privateKeyPath.toAbsolutePath().parent
    directory.createDirectories()
    val temporaryFile = createOwnerOnlyTemporaryFile(directory, privateKeyPath.fileName.toString())
    try {
        val pem = SharedKeyCrypto.encodePrivateKeyPem(key)
        FileOutputStream(temporaryFile.toFile()).use { output ->
            output.write(pem.toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
        replaceAtomically(temporaryFile, privateKeyPath)
        forceDirectoryToDisk(directory)
    } finally {
        Files.deleteIfExists(temporaryFile)
    }
}

// A moved file's new name is on the disk only once its directory is. Not every file system can open a directory to
// force it; then the move is as durable as the file system makes it.
private fun forceDirectoryToDisk(directory: Path) {
    try {
        FileChannel.open(directory, StandardOpenOption.READ).use { channel -> channel.force(true) }
    } catch (e: IOException) {
        logger.debug("Could not force {} to the disk: {}", directory, e.message)
    }
}

private fun createOwnerOnlyTemporaryFile(directory: Path, keyFileName: String): Path {
    val prefix = ".$keyFileName-"
    return when {
        hasPosixPermissions(directory) ->
            Files.createTempFile(directory, prefix, ".tmp", PosixFilePermissions.asFileAttribute(OWNER_ONLY))

        else -> Files.createTempFile(directory, prefix, ".tmp")
    }
}

private fun discardUnreadableSharedPrivateKey(privateKeyPath: Path, error: Exception): PrivateKey? {
    logger.error("Failed to read the shared private key from {}: {}", privateKeyPath, error.message)
    archiveStaleSharedPrivateKey(privateKeyPath)
    return null
}

/**
 * Moves the key file at [privateKeyPath] aside to a `.stale-<millis>` file next to it. A move keeps the file's mode;
 * every load makes the key file and its archives readable only by their owner first (see
 * [restrictSharedPrivateKeyFiles]).
 */
internal fun archiveStaleSharedPrivateKey(privateKeyPath: Path) {
    if (!privateKeyPath.exists()) {
        return
    }
    val backupPath = privateKeyPath.resolveSibling(
        "${privateKeyPath.fileName}.stale-${System.currentTimeMillis()}",
    )
    try {
        privateKeyPath.moveTo(backupPath)
        logger.warn("Stale shared private key moved to {}", backupPath)
    } catch (e: IOException) {
        logger.error("Failed to archive the stale shared private key: {}", e.message)
    }
}

/**
 * Makes the key file at [privateKeyPath] and its `.stale-*` archives readable only by their owner (0600) where the
 * group or others can read them: older releases wrote them with the default mode. Logs each file it changes, which
 * then needs no change on the next load. Nothing happens on a file system without POSIX permissions.
 */
private fun restrictSharedPrivateKeyFiles(privateKeyPath: Path) {
    val directory = privateKeyPath.toAbsolutePath().parent
    val restrictable = Files.isDirectory(directory) && hasPosixPermissions(directory)
    if (!restrictable) {
        return
    }
    try {
        val keyFiles = listKeyFileAndArchives(directory, privateKeyPath.fileName.toString())
        for (keyFile in keyFiles) {
            restrictReadableByOthers(keyFile)
        }
    } catch (e: IOException) {
        logger.error("Failed to list the shared private key files in {}: {}", directory, e.message)
    }
}

private fun listKeyFileAndArchives(directory: Path, keyFileName: String): List<Path> {
    return Files.list(directory).use { entries ->
        entries.filter { entry -> isKeyFileOrArchive(entry, keyFileName) }.toList()
    }
}

private fun isKeyFileOrArchive(entry: Path, keyFileName: String): Boolean {
    val name = entry.fileName.toString()
    val keyFileOrArchive = name == keyFileName || name.startsWith("$keyFileName.stale-")
    return keyFileOrArchive && Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)
}

private fun restrictReadableByOthers(keyFile: Path) {
    try {
        val permissions = Files.getPosixFilePermissions(keyFile, LinkOption.NOFOLLOW_LINKS)
        val readableByOthers = PosixFilePermission.GROUP_READ in permissions ||
            PosixFilePermission.OTHERS_READ in permissions
        if (readableByOthers) {
            Files.setPosixFilePermissions(keyFile, OWNER_ONLY)
            logger.warn("Made {} readable only by its owner; others could read it", keyFile)
        }
    } catch (e: IOException) {
        logger.error("Failed to make {} readable only by its owner: {}", keyFile, e.message)
    }
}

private fun hasPosixPermissions(path: Path): Boolean = "posix" in path.fileSystem.supportedFileAttributeViews()
