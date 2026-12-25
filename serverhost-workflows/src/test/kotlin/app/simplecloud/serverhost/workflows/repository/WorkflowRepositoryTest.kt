package app.simplecloud.serverhost.workflows.repository

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.apache.logging.log4j.Level
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.core.LogEvent
import org.apache.logging.log4j.core.Logger
import org.apache.logging.log4j.core.appender.AbstractAppender
import org.apache.logging.log4j.core.config.Property
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class WorkflowRepositoryTest {

    @TempDir
    lateinit var directory: Path

    @TempDir
    lateinit var outsideDirectory: Path

    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.IO)

    @AfterTest
    fun cancelScope() {
        scope.cancel()
    }

    @Test
    fun `a workflow id is its directory path from the last repeated directory name on and its file name`() {
        val idsByFile = mapOf(
            "root.yml" to "root",
            "lobby/a.yml" to "lobby/a",
            "test/lifecycle/setup/b.yml" to "test/lifecycle/setup/b",
            "a/b/a/c/c.yml" to "a/c/c",
            "a/b/b/a/c/d.yml" to "a/c/d",
            "x/x/e.yml" to "x/e",
            "lifecycle/setup/lifecycle/setup/f.yml" to "setup/f",
            "one/two/one/g.yml" to "one/g",
        )
        for (relativePath in idsByFile.keys) {
            writeWorkflow(relativePath, relativePath)
        }

        val foundNames = withRepository { repository ->
            repository.loadAndWatch()
            idsByFile.values.map { id -> repository.findById(id)?.name }
        }

        assertEquals(idsByFile.keys.toList(), foundNames)
    }

    @Test
    fun `an id is split at its last slash into namespace and file name`() {
        writeWorkflow("custom/lobby/start.yml", "Nested")
        writeWorkflow("custom/lobby.yml", "Lobby")
        writeWorkflow("start.yml", "Root")

        withRepository { repository ->
            repository.loadAndWatch()

            assertEquals("Nested", repository.findById("custom/lobby/start")?.name)
            assertEquals("Lobby", repository.findById("custom/lobby")?.name)
            assertEquals("Root", repository.findById("start")?.name)
            assertNull(repository.findById("custom/start"))
        }
    }

    @Test
    fun `loadAndWatch creates a missing directory and skips other files and broken yaml`() {
        directory = directory.resolve("missing")

        val found = withRepository { repository ->
            repository.loadAndWatch()
            assertTrue(directory.exists())
            writeWorkflow("good.yml", "Good")
            Files.writeString(directory.resolve("notes.txt"), "name: Ignored\n")
            Files.writeString(directory.resolve("broken.yml"), "name: [unclosed\n")
            repository.loadAndWatch()
            listOf("good", "notes", "broken").map { id -> repository.findById(id)?.name }
        }

        assertEquals(listOf("Good", null, null), found)
    }

    @Test
    fun `loadAndWatch starts one watcher and close stops it`() {
        val repository = WorkflowRepository(directory, scope)
        assertEquals(0, job.children.count())

        repository.loadAndWatch()
        repository.loadAndWatch()
        val watcher = job.children.single()

        repository.close()
        runBlocking { withTimeout(10.seconds) { watcher.join() } }
        assertEquals(0, job.children.count())
        repository.close()
    }

    @Test
    fun `the watcher reads created files and forgets deleted ones`() {
        withRepository { repository ->
            repository.loadAndWatch()

            moveIn("start.yml", "name: Start\n")
            awaitCondition { repository.findById("start") != null }
            val created = repository.findById("start")
            Files.delete(directory.resolve("start.yml"))
            awaitCondition { repository.findById("start") == null }

            assertEquals("Start", created?.name)
            assertNull(repository.findById("start"))
        }
    }

    @Test
    fun `the watcher reads the workflows of a directory moved in and forgets them when it is moved out`() {
        val outside = outsideDirectory
        Files.createDirectories(outside.resolve("lobby/nested"))
        Files.writeString(outside.resolve("lobby/start.yml"), "name: Lobby\n")
        Files.writeString(outside.resolve("lobby/nested/stop.yml"), "name: Nested\n")
        withRepository { repository ->
            repository.loadAndWatch()

            Files.move(outside.resolve("lobby"), directory.resolve("lobby"))
            awaitCondition { repository.findById("lobby/nested/stop") != null }
            val movedIn = listOf("lobby/start", "lobby/nested/stop").map { id -> repository.findById(id)?.name }
            Files.move(directory.resolve("lobby"), outside.resolve("lobby"))
            awaitCondition {
                repository.findById("lobby/start") == null &&
                    repository.findById("lobby/nested/stop") == null
            }

            assertEquals(listOf("Lobby", "Nested"), movedIn)
            assertNull(repository.findById("lobby/start"))
            assertNull(repository.findById("lobby/nested/stop"))
        }
    }

    @Test
    fun `the watcher logs how many workflows are loaded after a directory is moved in or out`() {
        Files.createDirectories(outsideDirectory.resolve("lobby"))
        Files.writeString(outsideDirectory.resolve("lobby/start.yml"), "name: Lobby Start\n")
        Files.writeString(outsideDirectory.resolve("lobby/stop.yml"), "name: Lobby Stop\n")
        writeWorkflow("setup.yml", "Setup")
        writeWorkflow("cleanup.yml", "Cleanup")
        val logger = LogManager.getLogger(WorkflowRepository::class.java) as Logger
        val infos = LevelAppender(Level.INFO)
        infos.start()
        logger.addAppender(infos)
        try {
            withRepository { repository ->
                repository.loadAndWatch()
                val afterStartup = infos.messages.poll()

                Files.move(outsideDirectory.resolve("lobby"), directory.resolve("lobby"))
                val afterMoveIn = awaitLogged(infos, "Loaded 4 workflows")
                Files.move(directory.resolve("lobby"), outsideDirectory.resolve("lobby"))
                val afterMoveOut = awaitLogged(infos, "Loaded 2 workflows")

                assertEquals("Loaded 2 workflows", afterStartup)
                assertEquals("Loaded 4 workflows", afterMoveIn)
                assertEquals("Loaded 2 workflows", afterMoveOut)
            }
        } finally {
            logger.removeAppender(infos)
            infos.stop()
        }
    }

    @Test
    fun `a file the watcher can't read is logged and stops neither the watcher nor its owner`() {
        // A plain Job like the runtime's: a failing child would cancel it.
        val owner = Job()
        val repository = WorkflowRepository(directory, CoroutineScope(owner + Dispatchers.IO))
        val logger = LogManager.getLogger(WorkflowRepository::class.java) as Logger
        val errors = LevelAppender(Level.ERROR)
        errors.start()
        logger.addAppender(errors)
        try {
            repository.loadAndWatch()

            moveIn("bad.yml", "name: [unclosed\n")
            val error = errors.messages.poll(10, TimeUnit.SECONDS)
            moveIn("good.yml", "name: Good\n")
            awaitCondition { repository.findById("good") != null }

            assertNotNull(error)
            assertTrue("bad.yml" in error, error)
            assertTrue(owner.isActive)
            assertEquals("Good", repository.findById("good")?.name)
            assertNull(repository.findById("bad"))
        } finally {
            repository.close()
            logger.removeAppender(errors)
            errors.stop()
            owner.cancel()
        }
    }

    private fun <T> withRepository(block: (WorkflowRepository) -> T): T {
        val repository = WorkflowRepository(directory, scope)
        try {
            return block(repository)
        } finally {
            repository.close()
        }
    }

    private fun writeWorkflow(relativePath: String, name: String) {
        val file = directory.resolve(relativePath)
        Files.createDirectories(file.parent)
        Files.writeString(file, "name: $name\n")
    }

    /** Writes [content] to [fileName] in one move, so the watcher never sees half of it. */
    private fun moveIn(fileName: String, content: String) {
        val staged = Files.writeString(directory.resolve("$fileName.tmp"), content)
        Files.move(staged, directory.resolve(fileName), StandardCopyOption.ATOMIC_MOVE)
    }

    // Long enough for the polling watch service of macOS, which looks for changes every 2 seconds.
    private fun awaitCondition(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (!condition() && System.nanoTime() < deadline) {
            Thread.sleep(10)
        }
    }

    // The next message of [appender] that is [expected], or null if none is logged within 30 seconds (see
    // awaitCondition).
    private fun awaitLogged(appender: LevelAppender, expected: String): String? {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (System.nanoTime() < deadline) {
            val message = appender.messages.poll(10, TimeUnit.MILLISECONDS)
            if (message == expected) {
                return message
            }
        }
        return null
    }

    private class LevelAppender(private val level: Level) :
        AbstractAppender("level-${level.name()}", null, null, true, Property.EMPTY_ARRAY) {
        val messages = LinkedBlockingQueue<String>()

        override fun append(event: LogEvent) {
            if (event.level == level) {
                messages.add(event.message.formattedMessage)
            }
        }
    }
}
