package app.simplecloud.serverhost.runtime.rest.filebrowser.ignore

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FileBrowserIgnoreRulesTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `ignores paths below an ignored parent directory`() {
        val directory = Files.createTempDirectory(tempDir, "file-browser-ignore")
        directory.resolve(FileBrowserIgnoreRules.FILE_NAME).writeText("cache/\n/secret.txt\nconfig/*.key\n")

        val rules = FileBrowserIgnoreRules.load(directory)

        assertTrue(rules.isIgnored("cache", isDirectory = true))
        assertFalse(rules.isIgnored("cache", isDirectory = false))
        assertTrue(rules.isIgnored("plugins/cache/data/file.txt", isDirectory = false))
        assertTrue(rules.isIgnored("/plugins/cache/", isDirectory = true))
        assertTrue(rules.isIgnored("secret.txt", isDirectory = false))
        assertFalse(rules.isIgnored("plugins/secret.txt", isDirectory = false))
        assertTrue(rules.isIgnored("config/server.key", isDirectory = false))
        assertFalse(rules.isIgnored("plugins/config/server.key", isDirectory = false))
        assertFalse(rules.isIgnored("plugins/data/file.txt", isDirectory = false))
        assertFalse(rules.isIgnored("/", isDirectory = true))
    }
}
