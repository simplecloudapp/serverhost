package app.simplecloud.serverhost.runtime.minecraft

import app.simplecloud.serverhost.runtime.test.EXECUTABLE_MODE
import app.simplecloud.serverhost.runtime.test.READABLE_MODE
import app.simplecloud.serverhost.runtime.test.TarFile
import app.simplecloud.serverhost.runtime.test.testDownloader
import app.simplecloud.serverhost.runtime.test.writeTarGz
import app.simplecloud.serverhost.runtime.test.writeZip
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ServerVersionLoaderTest {

    private val loader =
        ServerVersionLoader(testDownloader("127.0.0.1"))

    @TempDir
    lateinit var directory: Path

    @Test
    fun `downloads and reuses server jars independently for each cache root`() {
        val requests = AtomicInteger()
        val body = AtomicReference("first")
        val countingBody = {
            requests.incrementAndGet()
            body.get()
        }
        val server = fileServer("/server.jar" to countingBody)
        try {
            val url = "http://127.0.0.1:${server.address.port}/server.jar"
            val firstRoot = directory.resolve("first")
            val secondRoot = directory.resolve("second")
            val firstJar = loader.findOrDownloadServerJar(firstRoot, url)
            body.set("second")
            val secondJar = loader.findOrDownloadServerJar(secondRoot, url)
            server.stop(0)

            assertEquals(firstRoot.resolve("servers"), firstJar.toPath().parent)
            assertEquals(secondRoot.resolve("servers").resolve(firstJar.name), secondJar.toPath())
            assertEquals("first", loader.findOrDownloadServerJar(firstRoot, url).toPath().readText())
            assertEquals("second", loader.findOrDownloadServerJar(secondRoot, url).toPath().readText())
            assertEquals(2, requests.get())
        } finally {
            server.stop(0)
        }
    }

    // Each of the two files answers only once both were requested, or after 5 s: with one lock for every download,
    // the second file would wait for the first one, which would answer "alone".
    @Test
    fun `downloads different server files at the same time and the same file once`() {
        val requestedPaths = CopyOnWriteArrayList<String>()
        val bothFilesRequested = CountDownLatch(2)
        val requestHandlers = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = requestHandlers
        server.createContext("/") { exchange ->
            requestedPaths += exchange.requestURI.path
            bothFilesRequested.countDown()
            val together = bothFilesRequested.await(5, TimeUnit.SECONDS)
            val answer = when {
                together -> "together"
                else -> "alone"
            }
            val bytes = answer.toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val urls = listOf("$baseUrl/first.jar", "$baseUrl/second.jar", "$baseUrl/first.jar")
            val downloads = urls.map { url ->
                CompletableFuture.supplyAsync { loader.findOrDownloadServerJar(directory, url) }
            }
            val jars = downloads.map { download -> download.get(10, TimeUnit.SECONDS) }

            assertEquals(listOf("together", "together", "together"), jars.map { jar -> jar.readText() })
            assertEquals(listOf("/first.jar", "/second.jar"), requestedPaths.sorted())
        } finally {
            server.stop(0)
            requestHandlers.shutdownNow()
        }
    }

    @Test
    fun `names downloaded server files after the query string`() {
        val server = fileServer("/download/paper" to { "server" })
        try {
            val url = "http://127.0.0.1:${server.address.port}/download/paper?version=1.21&build=7"

            val jar = loader.findOrDownloadServerJar(directory, url)

            assertEquals(directory.resolve("servers"), jar.toPath().parent)
            assertTrue(Regex("PAPER_VERSION-1\\.21_BUILD-7_[0-9a-f]{32}\\.jar").matches(jar.name), jar.name)
            assertEquals("server", jar.toPath().readText())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `server files with the same name from different URLs are cached apart`() {
        val first = fileServer("/PAPER-1.21.jar" to { "first" }, "/other/PAPER-1.21.jar" to { "other" })
        val second = fileServer("/PAPER-1.21.jar" to { "second" })
        try {
            val urls = listOf(
                "http://127.0.0.1:${first.address.port}/PAPER-1.21.jar",
                "http://127.0.0.1:${first.address.port}/other/PAPER-1.21.jar",
                "http://127.0.0.1:${second.address.port}/PAPER-1.21.jar",
            )

            val jars = urls.map { url -> loader.findOrDownloadServerJar(directory, url) }

            assertEquals(listOf("first", "other", "second"), jars.map { it.toPath().readText() })
            assertTrue(jars.all { it.name.startsWith("PAPER-1.21_") }, jars.toString())
        } finally {
            first.stop(0)
            second.stop(0)
        }
    }

    @Test
    fun `keeps a query string from naming a file outside of the cache`() {
        val server = fileServer("/paper" to { "server" })
        try {
            val url = "http://127.0.0.1:${server.address.port}/paper?version=/../../../escaped"

            val jar = loader.findOrDownloadServerJar(directory.resolve("cache"), url)
            val filesInDirectory = Files.list(directory).use { files -> files.toList() }

            assertEquals(directory.resolve("cache/servers"), jar.toPath().parent)
            assertEquals("server", jar.toPath().readText())
            assertEquals(listOf(directory.resolve("cache")), filesInDirectory)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `resolves relative local paths and file URLs below the servers directory`() {
        val cachePath = directory.resolve("cache")
        val expected = cachePath.resolve("servers/paper.jar").toFile()

        val plainPath = loader.findOrDownloadServerJar(cachePath, "paper.jar")
        val opaqueFileUrl = loader.findOrDownloadServerJar(cachePath, "file:paper.jar")

        assertEquals(expected, plainPath)
        assertEquals(expected, opaqueFileUrl)
    }

    @Test
    fun `prepares a local server binary as executable`() {
        val binary = directory.resolve("server-runtime.bin")
        binary.writeText("binary")
        binary.toFile().setExecutable(false, false)

        val preparedBinary = loader.findOrDownloadServerBinary(directory.resolve("cache"), binary.toUri().toString())

        assertEquals(binary.toRealPath(), preparedBinary.executable.toRealPath())
        assertTrue(Files.isExecutable(preparedBinary.executable))
        assertEquals(emptyList(), preparedBinary.libraries)
    }

    @Test
    fun `unpacks a binary archive with its executable and libraries only`() {
        val archive = writeTarGz(
            directory.resolve("calcite-linux-x64.tar.gz"),
            TarFile("calcite/", "", EXECUTABLE_MODE),
            TarFile("calcite/calcite", "binary", EXECUTABLE_MODE),
            TarFile("calcite/libwasmtime.so", "library", EXECUTABLE_MODE),
            TarFile("calcite/LICENSE", "license", READABLE_MODE),
        )
        val cachePath = directory.resolve("cache")

        val binary = loader.findOrDownloadServerBinary(cachePath, archive.toUri().toString())

        val unpacked = binary.executable.parent
        assertEquals("calcite", binary.executable.name)
        assertEquals("binary", binary.executable.readText())
        assertEquals(listOf(unpacked.resolve("libwasmtime.so")), binary.libraries)
        assertEquals(listOf("calcite", "libwasmtime.so"), unpacked.listDirectoryEntries().map { it.name }.sorted())
        assertEquals(cachePath.resolve("servers"), unpacked.parent)
    }

    // The debug symbols of Calcite's macOS build lie deep in a `.dSYM` folder.
    @Test
    fun `leaves out files deeper than one folder, as the macOS build's debug symbols`() {
        val archive = writeTarGz(
            directory.resolve("calcite-macos-arm64.tar.gz"),
            TarFile("calcite/calcite", "binary", EXECUTABLE_MODE),
            TarFile("calcite/libwasmtime.dylib", "library", READABLE_MODE),
            TarFile("calcite/calcite.dSYM/Contents/Resources/DWARF/calcite", "symbols", READABLE_MODE),
        )

        val binary = loader.findOrDownloadServerBinary(directory.resolve("cache"), archive.toUri().toString())

        assertEquals("binary", binary.executable.readText())
        assertEquals(listOf("libwasmtime.dylib"), binary.libraries.map { it.name })
    }

    @Test
    fun `unpacks an archive again only when its content changed`() {
        val archive = writeTarGz(directory.resolve("calcite.tar.gz"), TarFile("calcite", "first", EXECUTABLE_MODE))
        val url = archive.toUri().toString()
        val cachePath = directory.resolve("cache")

        val first = loader.findOrDownloadServerBinary(cachePath, url)
        val firstAgain = loader.findOrDownloadServerBinary(cachePath, url)
        writeTarGz(archive, TarFile("calcite", "second", EXECUTABLE_MODE))
        val second = loader.findOrDownloadServerBinary(cachePath, url)

        assertEquals(first, firstAgain)
        assertEquals("first", first.executable.readText())
        assertEquals("second", second.executable.readText())
    }

    @Test
    fun `unpacks a downloaded binary archive, which is cached under another extension`() {
        val archive = writeTarGz(
            directory.resolve("calcite.tar.gz"),
            TarFile("calcite/calcite", "binary", EXECUTABLE_MODE),
        )
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/calcite-linux-x64.tar.gz") { exchange ->
            val bytes = Files.readAllBytes(archive)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}/calcite-linux-x64.tar.gz"

            val binary = loader.findOrDownloadServerBinary(directory.resolve("cache"), url)

            assertEquals("calcite", binary.executable.name)
            assertEquals("binary", binary.executable.readText())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `refuses binary archives it can't run, and leaves nothing unpacked`() {
        val refused = mapOf(
            "no executable" to listOf(TarFile("lib.so", "library", READABLE_MODE)),
            "two executables" to listOf(TarFile("a", "a", EXECUTABLE_MODE), TarFile("b", "b", EXECUTABLE_MODE)),
            "only an executable too deep" to listOf(TarFile("calcite/bin/calcite", "binary", EXECUTABLE_MODE)),
            "only an executable out of the folder" to listOf(TarFile("../calcite", "binary", EXECUTABLE_MODE)),
            "a link as the executable" to listOf(TarFile("calcite", "", EXECUTABLE_MODE, linkTarget = "/bin/sh")),
        )
        for ((case, files) in refused) {
            val cachePath = directory.resolve(case)
            val archive = writeTarGz(directory.resolve("$case.tar.gz"), *files.toTypedArray())
            val url = archive.toUri().toString()

            assertFailsWith<IllegalArgumentException>(case) {
                loader.findOrDownloadServerBinary(cachePath, url)
            }

            val cacheEntries = cachePath.resolve("servers").toFile().list().orEmpty().toList()
            assertEquals(emptyList(), cacheEntries, case)
        }
    }

    @Test
    fun `unpacks only the libraries of a Java server archive`() {
        val argumentFileName = "libraries/net/neoforge/unix_args.txt"
        val libraryName = "libraries/net/neoforge/neoforge.jar"
        val archive = writeZip(
            directory.resolve("server.jar.zip"),
            "server.jar" to "launcher",
            argumentFileName to "arguments",
            libraryName to "library",
        )
        val url = archive.toUri().toString()

        val server = loader.findOrDownloadJavaServerArchive(directory.resolve("cache"), url)

        assertTrue(loader.isJavaServerArchive(url))
        assertEquals(argumentFileName, server.argumentFileName)
        assertEquals("arguments", server.argumentFile.readText())
        assertEquals(setOf(libraryName), server.libraries.keys)
        assertEquals("library", server.libraries.getValue(libraryName).readText())
    }

    @Test
    fun `refuses Java server archives it can't run, and leaves nothing unpacked`() {
        val refused = mapOf(
            "no argument file" to listOf("libraries/a.jar"),
            "two argument files" to listOf("libraries/a/unix_args.txt", "libraries/b/unix_args.txt"),
            "an entry out of the folder" to listOf("libraries/a/unix_args.txt", "libraries/../../a.jar"),
        )
        for ((case, names) in refused) {
            val cachePath = directory.resolve(case)
            val files = names.map { name -> name to "content" }
            val archive = writeZip(directory.resolve("$case.zip"), *files.toTypedArray())
            val url = archive.toUri().toString()

            assertFailsWith<IllegalArgumentException>(case) {
                loader.findOrDownloadJavaServerArchive(cachePath, url)
            }

            val cacheEntries = cachePath.resolve("servers").toFile().list().orEmpty().toList()
            assertEquals(emptyList(), cacheEntries, case)
        }
    }

    // Serves each path with the body its function returns at the time of the request.
    private fun fileServer(vararg files: Pair<String, () -> String>): HttpServer {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        for ((path, content) in files) {
            server.createContext(path) { exchange ->
                val bytes = content().toByteArray()
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        }
        server.start()
        return server
    }
}
