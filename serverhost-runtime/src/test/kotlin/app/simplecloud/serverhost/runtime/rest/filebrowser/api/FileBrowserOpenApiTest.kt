package app.simplecloud.serverhost.runtime.rest.filebrowser.api

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FileBrowserOpenApiTest {

    private val tempDir = Files.createTempDirectory("FileBrowserOpenApiTest")
    private val root = Files.createTempDirectory(tempDir, "file-browser-openapi")
    private val server = FileBrowserTestServer(root)

    @AfterTest
    fun stopServer() {
        server.close()
        tempDir.toFile().deleteRecursively()
    }

    // Clients generated from the document name their types after the schemas.
    @Test
    fun `the directory response keeps its earlier schema name`() {
        // Ktor serves the document as JSON, under this name.
        val document = server.send("GET", "/swagger/documentation.yaml", grants = emptyList()).use { response ->
            requireNotNull(response.body).string()
        }

        val documentObject = Json.parseToJsonElement(document).jsonObject
        val components = documentObject.getValue("components").jsonObject
        val schemas = components.getValue("schemas").jsonObject
        assertTrue("ServerRunningDirectoryResponse" in schemas, schemas.keys.toString())
        assertEquals(false, "FileBrowserDirectoryResponse" in schemas)
    }
}
