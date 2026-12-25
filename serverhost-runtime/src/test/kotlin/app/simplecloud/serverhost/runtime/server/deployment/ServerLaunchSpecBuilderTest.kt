package app.simplecloud.serverhost.runtime.server.deployment

import app.simplecloud.serverhost.runtime.minecraft.ServerVersionLoader
import app.simplecloud.serverhost.runtime.process.Program
import app.simplecloud.serverhost.runtime.process.Runtime
import app.simplecloud.serverhost.runtime.test.testDownloader
import app.simplecloud.serverhost.runtime.test.testLaunchSpecBuilder
import build.buf.gen.simplecloud.controller.v2.BaseServerConfig
import build.buf.gen.simplecloud.controller.v2.BlueprintConfig
import build.buf.gen.simplecloud.controller.v2.RuntimeConfig
import build.buf.gen.simplecloud.controller.v2.RuntimeType
import build.buf.gen.simplecloud.controller.v2.SourceConfig
import build.buf.gen.simplecloud.controller.v2.SourceType
import org.spongepowered.configurate.BasicConfigurationNode
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ServerLaunchSpecBuilderTest {

    private val tempDir = Files.createTempDirectory("ServerLaunchSpecBuilderTest")
    private val cachePath = Files.createTempDirectory(tempDir, "launch-spec-builder")
    private val launchSpecBuilder = testLaunchSpecBuilder(cachePath)

    @AfterTest
    fun deleteTempDir() {
        tempDir.toFile().deleteRecursively()
    }

    @Test
    fun `java command with heap, runtime options and server arguments, relative to the server directory`() {
        val jar = Files.createTempFile(tempDir, "paper", ".jar")
        val runtime = RuntimeConfig.newBuilder()
            .setType(RuntimeType.RUNTIME_TYPE_JAVA)
            .putWith("version", "21")
            .putWith("options", "[\"-Dexample=true\"]")
            .putWith("args", "nogui --port {{ runtime.port }}")
        val baseConfig = baseConfig(runtime, jar)

        assertEquals(
            Program(
                listOf("java", "-Xmx1024M", "-Xms512M", "-Dexample=true", "-jar", "${jar.fileName}") +
                    listOf("nogui", "--port", "25566"),
                Runtime.Java("21"),
            ),
            launchSpecBuilder.buildServerProgram(baseConfig, downloadIntoCache(baseConfig), deploymentInformation()),
        )
    }

    @Test
    fun `a java server needs a version before its jar is downloaded`() {
        val runtime = RuntimeConfig.newBuilder().setType(RuntimeType.RUNTIME_TYPE_JAVA)
        val missingJar = cachePath.resolve("missing.jar")

        val failure = assertFailsWith<IllegalArgumentException> { downloadIntoCache(baseConfig(runtime, missingJar)) }

        assertEquals("Java version not specified", failure.message)
    }

    @Test
    fun `binary command with all configured arguments`() {
        val binary = Files.createTempFile(tempDir, "pumpkin", "")
        val runtime = RuntimeConfig.newBuilder()
            .setType(RuntimeType.RUNTIME_TYPE_BINARY)
            .putWith("options", "--log-level debug")
            .putWith("args", "[\"--port\", \"{{ runtime.port }}\"]")
        val baseConfig = baseConfig(runtime, binary)

        assertEquals(
            Program(listOf("./server-binary", "--log-level", "debug", "--port", "25566")),
            launchSpecBuilder.buildServerProgram(baseConfig, downloadIntoCache(baseConfig), deploymentInformation()),
        )
    }

    private fun baseConfig(runtime: RuntimeConfig.Builder, file: Path): BaseServerConfig = BaseServerConfig.newBuilder()
        .setMinMemory(512)
        .setMaxMemory(1024)
        .setSourceConfig(
            SourceConfig.newBuilder().setSourceType(SourceType.SOURCE_TYPE_BLUEPRINT).setBlueprint(
                BlueprintConfig.newBuilder().setServerUrl(file.toString()).setRuntime(runtime),
            ),
        )
        .build()

    private fun downloadIntoCache(baseConfig: BaseServerConfig) =
        ServerFileDownloader(ServerVersionLoader(testDownloader())).downloadIntoCache(cachePath, baseConfig)

    private fun deploymentInformation() = BasicConfigurationNode.root().apply {
        node("port").set(25566)
    }
}
