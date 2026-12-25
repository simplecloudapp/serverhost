package app.simplecloud.serverhost.runtime.secrets.sharedkey

import app.simplecloud.serverhost.runtime.test.startRecordingWarnings
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.KeyPairGenerator
import java.util.Base64
import kotlin.io.path.createDirectory
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SharedPrivateKeyFileTest {

    @TempDir
    lateinit var directory: Path

    private val keyPath: Path
        get() = directory.resolve("shared-private-key.pem")

    @Test
    fun `loads a pem encoded rsa private key`() {
        val privateKey = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().private
        keyPath.writeText(SharedKeyCrypto.encodePrivateKeyPem(privateKey))

        assertEquals(privateKey, restrictAndLoadSharedPrivateKey(keyPath))
        assertTrue(keyPath.exists())
    }

    @Test
    fun `a missing key file is no key`() {
        assertNull(restrictAndLoadSharedPrivateKey(keyPath))
        assertTrue(directory.listDirectoryEntries().isEmpty())
    }

    @Test
    fun `archives a key file without a pem block`() {
        keyPath.writeText("not a key")

        assertArchivedAsUnreadable("not a key")
    }

    @Test
    fun `archives a key file with bad base64`() {
        keyPath.writeText("-----BEGIN PRIVATE KEY-----\n!!not base64!!\n-----END PRIVATE KEY-----\n")

        assertArchivedAsUnreadable()
    }

    @Test
    fun `archives a key file whose content is not a pkcs8 key`() {
        val garbage = Base64.getEncoder().encodeToString(ByteArray(64) { it.toByte() })
        keyPath.writeText("-----BEGIN PRIVATE KEY-----\n$garbage\n-----END PRIVATE KEY-----\n")

        assertArchivedAsUnreadable()
    }

    @Test
    fun `archives a key file holding a key of another type`() {
        val ecKey = KeyPairGenerator.getInstance("EC").generateKeyPair().private
        keyPath.writeText(SharedKeyCrypto.encodePrivateKeyPem(ecKey))

        assertArchivedAsUnreadable()
    }

    @Test
    fun `archives a key file that is not utf-8 as one without a pem block`() {
        keyPath.writeBytes(byteArrayOf(0xC3.toByte(), 0x28, 0xFF.toByte()))

        // readText replaces malformed bytes instead of failing, so parsing finds no PEM block.
        assertEquals("\uFFFD(\uFFFD", keyPath.readText())
        assertFailsWith<IllegalArgumentException> { SharedKeyCrypto.parsePrivateKeyPem(keyPath.readText()) }
        assertArchivedAsUnreadable()
    }

    @Test
    fun `archives a key path that can't be read as a file`() {
        keyPath.createDirectory()

        assertArchivedAsUnreadable()
    }

    @Test
    fun `keeps an unreadable key file that can't be archived`() {
        val keyDirectory = directory.resolve("keys").createDirectory()
        val lockedKeyPath = keyDirectory.resolve("shared-private-key.pem")
        lockedKeyPath.writeText("not a key")
        Files.setPosixFilePermissions(keyDirectory, PosixFilePermissions.fromString("r-x------"))
        try {
            assumeFalse(Files.isWritable(keyDirectory), "the user can write to read-only directories")

            assertNull(restrictAndLoadSharedPrivateKey(lockedKeyPath))
            assertEquals(listOf(lockedKeyPath), keyDirectory.listDirectoryEntries())
        } finally {
            Files.setPosixFilePermissions(keyDirectory, PosixFilePermissions.fromString("rwx------"))
        }
    }

    @Test
    fun `a saved key is readable only by its owner`() {
        assumeTrue(hasPosixPermissions(), "the file system has POSIX permissions")
        val privateKey = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().private

        writeSharedPrivateKey(keyPath, privateKey)

        // Checked before loading, which restricts the file itself.
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(keyPath)))
        assertEquals(privateKey, restrictAndLoadSharedPrivateKey(keyPath))
    }

    @Test
    fun `a key that can't be saved leaves the previous key file as it was`() {
        keyPath.writeText("previous key")
        val privateKey = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().private
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("r-x------"))
        try {
            assumeFalse(Files.isWritable(directory), "the user can write to read-only directories")

            assertFailsWith<IOException> { writeSharedPrivateKey(keyPath, privateKey) }

            assertEquals("previous key", keyPath.readText())
            assertEquals(listOf(keyPath), directory.listDirectoryEntries())
        } finally {
            Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"))
        }
    }

    @Test
    fun `an archived key file is readable only by its owner`() {
        assumeTrue(hasPosixPermissions(), "the file system has POSIX permissions")
        keyPath.writeText("not a key")
        Files.setPosixFilePermissions(keyPath, PosixFilePermissions.fromString("rw-r--r--"))

        assertArchivedAsUnreadable("not a key")

        val archived = directory.listDirectoryEntries().single()
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(archived)))
    }

    @Test
    fun `loading makes the key file and its archives readable only by their owner and says so once`() {
        assumeTrue(hasPosixPermissions(), "the file system has POSIX permissions")
        val privateKey = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().private
        keyPath.writeText(SharedKeyCrypto.encodePrivateKeyPem(privateKey))
        val archive = directory.resolve("${keyPath.name}.stale-1")
        archive.writeText("an old key")
        val otherFile = directory.resolve("other.txt")
        otherFile.writeText("not a key")
        Files.setPosixFilePermissions(keyPath, PosixFilePermissions.fromString("rw-r--r--"))
        Files.setPosixFilePermissions(archive, PosixFilePermissions.fromString("rw-r-----"))
        Files.setPosixFilePermissions(otherFile, PosixFilePermissions.fromString("rw-r--r--"))

        val warnings = startRecordingWarnings(SharedKeyManager::class.java)
        val warningsOfBothLoads = warnings.use {
            assertEquals(privateKey, restrictAndLoadSharedPrivateKey(keyPath))
            assertEquals(privateKey, restrictAndLoadSharedPrivateKey(keyPath))
            warnings.messages.toList()
        }

        assertEquals("rw-------", permissionsOf(keyPath))
        assertEquals("rw-------", permissionsOf(archive))
        assertEquals("rw-r--r--", permissionsOf(otherFile))
        assertEquals(2, warningsOfBothLoads.size, warningsOfBothLoads.toString())
    }

    private fun permissionsOf(file: Path): String = PosixFilePermissions.toString(Files.getPosixFilePermissions(file))

    private fun hasPosixPermissions(): Boolean = "posix" in directory.fileSystem.supportedFileAttributeViews()

    private fun assertArchivedAsUnreadable(expectedArchivedText: String? = null) {
        assertNull(restrictAndLoadSharedPrivateKey(keyPath))

        assertFalse(keyPath.exists())
        val archived = directory.listDirectoryEntries().single()
        assertTrue(archived.name.startsWith("${keyPath.name}.stale-"))
        if (expectedArchivedText != null) {
            assertEquals(expectedArchivedText, archived.readText())
        }
    }
}
