package app.simplecloud.serverhost.runtime.rest.filebrowser.api

import app.simplecloud.serverhost.runtime.process.DeploymentType
import app.simplecloud.serverhost.runtime.process.ProcessRef
import app.simplecloud.serverhost.runtime.rest.filebrowser.api.FileBrowserTestServer.Grant
import app.simplecloud.serverhost.runtime.server.deployment.DeploymentInformationCache
import app.simplecloud.serverhost.runtime.server.deployment.FakeProcessHost
import app.simplecloud.serverhost.runtime.server.deployment.ServerDeployments
import app.simplecloud.serverhost.runtime.test.testDeploymentContext
import org.junit.jupiter.api.io.TempDir
import org.spongepowered.configurate.BasicConfigurationNode
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FileBrowserRoutePermissionsTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `each route answers when the token grants what it requires`() {
        val root = createRoot()
        FileBrowserTestServer(root, deployments = deploymentsWithRunningServer(root)).use { server ->
            for (route in ROUTES) {
                server.send(route.method, route.pathAndQuery, route.required, route.body).use { response ->
                    assertTrue(response.code in 200..299, "${route.name}: ${response.code} ${response.body?.string()}")
                }
            }
        }
    }

    @Test
    fun `each route refuses a token that lacks one of the permissions it requires`() {
        val root = createRoot()
        FileBrowserTestServer(root, deployments = deploymentsWithRunningServer(root)).use { server ->
            for (route in ROUTES) {
                for (missing in route.required) {
                    val grants = grantsWithout(route.required, missing)
                    server.send(route.method, route.pathAndQuery, grants, route.body).use { response ->
                        val description = "${route.name} without ${missing.action} on ${missing.path}"
                        assertEquals(403, response.code, description)
                        assertEquals(
                            """{"error":"Missing permission: filebrowser:${missing.action}","secretReferences":[]}""",
                            response.body?.string(),
                            description,
                        )
                    }
                }
            }
        }
    }

    @Test
    fun `a grant for a folder covers only the path the request resolves to`() {
        val root = createRoot()
        root.resolve("servers/lobby").createDirectories()
        root.resolve("servers/lobby/x").writeText("granted")
        root.resolve("servers /lobby").createDirectories()
        root.resolve("servers /lobby/x").writeText("other folder")
        root.resolve("servers\\lobby").writeText("other file")
        val grants = listOf(Grant("read", "servers/lobby"))

        FileBrowserTestServer(root).use { server ->
            val granted = server.send("GET", contentUrl("servers/lobby/x"), grants)
            val spaced = server.send("GET", contentUrl("servers%20/lobby/x"), grants)
            val backslashed = server.send("GET", contentUrl("servers%5Clobby"), grants)

            assertEquals(200, granted.use { response -> response.code })
            assertEquals(403, spaced.use { response -> response.code })
            assertEquals(400, backslashed.use { response -> response.code })
        }
    }

    @Test
    fun `a request without the permission learns nothing about the disk`() {
        val root = createRoot()
        val outside = Files.createTempDirectory(tempDir, "file-browser-outside")
        Files.createSymbolicLink(root.resolve("linked"), outside)
        root.resolve(".filebrowserignore").writeText("secret.txt")
        root.resolve("secret.txt").writeText("secret")
        val grants = listOf(Grant("read", "other"))
        val pathsRefusedOnDisk = listOf(".simplecloud/state", "secret.txt", "linked/file.txt", "missing.txt")

        FileBrowserTestServer(root).use { server ->
            for (path in pathsRefusedOnDisk) {
                server.send("GET", contentUrl(path), grants).use { response ->
                    assertEquals(403, response.code, path)
                    assertEquals(
                        """{"error":"Missing permission: filebrowser:read","secretReferences":[]}""",
                        response.body?.string(),
                        path,
                    )
                }
            }
        }
    }

    // The other required permissions, and every other action on every path.
    private fun grantsWithout(required: List<Grant>, missing: Grant): List<Grant> {
        val otherRequired = required - missing
        val otherActionsEverywhere = ACTIONS
            .filter { action -> action != missing.action }
            .map { action -> Grant(action, "") }
        return otherRequired + otherActionsEverywhere
    }

    // The running server RUNNING_SERVER_ID, recovered from its deployment entry as after a serverhost restart, with
    // its directory below the root.
    private fun deploymentsWithRunningServer(root: Path): ServerDeployments {
        val host = FakeProcessHost(DeploymentType.LOCAL)
        val process = FakeProcessHost.FakeProcess(ProcessRef("1", STARTED_AT))
        host.recoverable[process.ref] = process
        val port = ServerSocket(0).use { socket -> socket.localPort }
        val entry = BasicConfigurationNode.root()
        entry.node("deployed").set(true)
        entry.node("nice-id").set("lobby-1")
        entry.node("port").set(port)
        entry.node("process-id").set(1)
        entry.node("start-time").set(STARTED_AT)
        entry.node("server-dir").set(root.resolve(RUNNING_SERVER_DIRECTORY).toString())
        DeploymentInformationCache(root).save(RUNNING_SERVER_ID, entry)
        val context = testDeploymentContext(root)
        val deployments = ServerDeployments(context, DeploymentType.LOCAL, mapOf(DeploymentType.LOCAL to host))
        deployments.recoverAll()
        return deployments
    }

    private fun createRoot(): Path {
        val root = Files.createTempDirectory(tempDir, "file-browser-routes").resolve("root").createDirectories()
        root.resolve("allowed/dir").createDirectories()
        root.resolve("allowed/dir/file.txt").writeText("content")
        root.resolve("allowed/file.txt").writeText("content")
        root.resolve("allowed/delete-me.txt").writeText("content")
        root.resolve("allowed/move-me.txt").writeText("content")
        root.resolve("other").createDirectories()
        root.resolve("running/persistent/lobby").createDirectories()
        root.resolve(RUNNING_SERVER_DIRECTORY).createDirectories()
        ZipOutputStream(Files.newOutputStream(root.resolve("allowed/archive.zip"))).use { zip ->
            zip.putNextEntry(ZipEntry("readme.txt"))
            zip.write("hello".toByteArray())
            zip.closeEntry()
        }
        return root
    }

    private fun contentUrl(encodedPath: String): String = "/v0/file-browser/files/content?root=root&path=$encodedPath"

    /** A route, a request it answers, and the permissions that request needs. */
    private class RouteCase(
        val name: String,
        val method: String,
        val pathAndQuery: String,
        val required: List<Grant>,
        val body: String? = null,
    )

    private companion object {
        val ACTIONS = listOf("read", "write", "delete")
        const val FILES = "/v0/file-browser"
        const val RUNNING_SERVER_ID = "server-1"
        const val RUNNING_SERVER_DIRECTORY = "running/servers/lobby-1"
        const val STARTED_AT = 1_700_000_000_000L

        val ROUTES = listOf(
            RouteCase("roots", "GET", "$FILES/roots", listOf(Grant("read", ""))),
            RouteCase(
                "running server directory",
                "GET",
                "$FILES/servers/$RUNNING_SERVER_ID/directory",
                listOf(Grant("read", RUNNING_SERVER_DIRECTORY)),
            ),
            RouteCase(
                "persistent server directory",
                "GET",
                "$FILES/persistent-servers/lobby/directory",
                listOf(Grant("read", "running/persistent/lobby")),
            ),
            RouteCase("list", "GET", "$FILES/files?root=root&path=allowed", listOf(Grant("read", "allowed"))),
            RouteCase("tree", "GET", "$FILES/files/tree?root=root&path=allowed", listOf(Grant("read", "allowed"))),
            RouteCase(
                "read text",
                "GET",
                "$FILES/files/content?root=root&path=allowed/file.txt",
                listOf(Grant("read", "allowed/file.txt")),
            ),
            RouteCase(
                "download",
                "GET",
                "$FILES/files/download?root=root&path=allowed/file.txt",
                listOf(Grant("read", "allowed/file.txt")),
            ),
            RouteCase(
                "upload",
                "PUT",
                "$FILES/files/content?root=root&path=allowed/new.txt",
                listOf(Grant("write", "allowed/new.txt")),
                body = "\"content\"",
            ),
            RouteCase(
                "upload chunk",
                "PATCH",
                "$FILES/files/content/chunk?root=root&path=allowed/chunked.txt&uploadId=upload-route" +
                    "&offset=0&totalBytes=9",
                listOf(Grant("write", "allowed/chunked.txt")),
                body = "\"chunk\"",
            ),
            RouteCase(
                "delete",
                "DELETE",
                "$FILES/files?root=root&path=allowed/delete-me.txt",
                listOf(Grant("delete", "allowed/delete-me.txt")),
            ),
            RouteCase(
                "create directory",
                "POST",
                "$FILES/directories?root=root",
                listOf(Grant("write", "allowed/new-directory")),
                body = """{"path":"allowed/new-directory"}""",
            ),
            RouteCase(
                "move",
                "PATCH",
                "$FILES/files/move?root=root",
                listOf(Grant("write", "allowed/move-me.txt"), Grant("write", "other/moved.txt")),
                body = """{"sourcePath":"allowed/move-me.txt","destinationPath":"other/moved.txt"}""",
            ),
            RouteCase(
                "compress",
                "POST",
                "$FILES/files/compress?root=root",
                listOf(Grant("read", "allowed/dir"), Grant("write", "other/dir.zip")),
                body = """{"sourcePath":"allowed/dir","destinationPath":"other/dir.zip"}""",
            ),
            RouteCase(
                "decompress",
                "POST",
                "$FILES/files/decompress?root=root",
                listOf(Grant("read", "allowed/archive.zip"), Grant("write", "other/extracted")),
                body = """{"sourcePath":"allowed/archive.zip","destinationPath":"other/extracted"}""",
            ),
        )
    }
}
