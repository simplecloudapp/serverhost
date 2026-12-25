package app.simplecloud.serverhost.runtime.server.deployment.wrapper

import app.simplecloud.serverhost.runtime.process.Platform
import app.simplecloud.serverhost.runtime.secrets.Sha256
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.net.URL
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StartWrapperExtractorTest {

    @TempDir
    lateinit var tempDir: Path

    // A local build with a release's version must not reuse that release's wrapper.
    @Test
    fun `extracts into a directory named by the version and the bundled zip's checksum`() {
        val cachePath = Files.createTempDirectory(tempDir, "start-wrapper-cache")
        val bundledZip = requireNotNull(javaClass.getResourceAsStream("/$ZIP_RESOURCE"))
        val zipChecksum = bundledZip.use { stream -> Sha256.hex(stream.readAllBytes()) }

        val wrapper = StartWrapperExtractor().extractWrapper(cachePath, Platform("linux", "amd64"))

        val cacheDirectory = wrapper.parent
        assertEquals(cachePath.resolve("start-wrapper"), cacheDirectory.parent)
        val cacheDirectoryName = cacheDirectory.fileName.toString()
        assertTrue(cacheDirectoryName.endsWith("-${zipChecksum.take(12)}"), cacheDirectoryName)
    }

    @Test
    fun `removes wrapper directories of other versions`() {
        val cachePath = Files.createTempDirectory(tempDir, "start-wrapper-cache")
        val oldVersion = cachePath.resolve("start-wrapper").resolve("0.0.1-old").createDirectories()
        oldVersion.resolve("start-wrapper-linux-amd64").writeText("old")
        oldVersion.resolve("start-wrapper-linux-386").writeText("old")

        StartWrapperExtractor().extractWrapper(cachePath, Platform("linux", "amd64"))

        assertFalse(oldVersion.exists())
    }

    // A serverhost built without Go has no wrapper zip. It still starts, and only its server starts fail. The classes
    // are loaded again from the test's classpath, by a class loader that doesn't find the zip.
    @Test
    fun `without the wrapper zip, the start wrapper is created and only the extraction fails, naming the zip`() {
        val cachePath = Files.createTempDirectory(tempDir, "start-wrapper-cache")
        val serverDirectory = Files.createTempDirectory(tempDir, "server")
        val classLoader = ClassLoaderWithoutWrapperZip()
        val wrapperClass = classLoader.loadClass(ServerStartWrapper::class.java.name)
        val platformClass = classLoader.loadClass(Platform::class.java.name)

        // The serverhost creates its start wrapper, and with it the extractor, when it starts.
        val startWrapper = createStartWrapper(wrapperClass, cachePath)
        val platformConstructor = platformClass.getConstructor(String::class.java, String::class.java)
        val platform = platformConstructor.newInstance("linux", "amd64")
        val extractAndCopyInto = wrapperClass.getMethod("extractAndCopyInto", Path::class.java, platformClass)
        val failure = assertFailsWith<InvocationTargetException> {
            extractAndCopyInto.invoke(startWrapper, serverDirectory, platform)
        }

        val message = failure.cause?.message.orEmpty()
        assertTrue(message.startsWith("Failed to extract the start wrapper: "), message)
        assertTrue("/$ZIP_RESOURCE is missing from this serverhost's jar" in message, message)
        assertTrue("A release serverhost contains the start wrapper of every supported platform" in message, message)
        assertTrue("A serverhost built from source also needs Go at build time" in message, message)
    }

    private fun createStartWrapper(wrapperClass: Class<*>, cachePath: Path): Any {
        val stringType = String::class.java
        val constructor = wrapperClass.getConstructor(Path::class.java, stringType, stringType, stringType, stringType)
        return constructor.newInstance(cachePath, "network", "nats://127.0.0.1:4222", "serverhost", "127.0.0.1")
    }

    // Loads every class of the test's classpath itself, so the classes it loads see the resources it finds.
    private class ClassLoaderWithoutWrapperZip : URLClassLoader(readTestClasspath(), getPlatformClassLoader()) {

        override fun findResource(name: String): URL? = when (name) {
            ZIP_RESOURCE -> null
            else -> super.findResource(name)
        }
    }

    private companion object {
        private const val ZIP_RESOURCE = "start-wrapper/start-wrapper-all.zip"

        private fun readTestClasspath(): Array<URL> {
            val entries = System.getProperty("java.class.path").split(File.pathSeparator)
            return entries.map { entry -> File(entry).toURI().toURL() }.toTypedArray()
        }
    }
}
