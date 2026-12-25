package app.simplecloud.serverhost.runtime.server.deployment

import app.simplecloud.serverhost.runtime.minecraft.ServerVersionLoader
import build.buf.gen.simplecloud.controller.v2.BaseServerConfig
import build.buf.gen.simplecloud.controller.v2.BlueprintConfig
import build.buf.gen.simplecloud.controller.v2.RuntimeType
import java.nio.file.Path

/**
 * Downloads server files into the cache. It tells Java servers and binaries apart for the launch: the
 * [CachedServerFile] it returns carries what its kind decides. The configurator step tells them apart too, to find a
 * Java server's jar.
 */
class ServerFileDownloader(private val serverVersionLoader: ServerVersionLoader) {

    /**
     * Downloads the blueprint's server jar, archive or binary into [cachePath] unless it is there already. An archive
     * is unpacked, and a binary is made executable.
     */
    fun downloadIntoCache(cachePath: Path, baseConfig: BaseServerConfig): CachedServerFile {
        val blueprint = baseConfig.sourceConfig.blueprint
        val runtimeType = blueprint.runtime.type
        return when (runtimeType) {
            RuntimeType.RUNTIME_TYPE_JAVA -> downloadJavaServer(cachePath, blueprint)
            RuntimeType.RUNTIME_TYPE_BINARY -> downloadBinary(cachePath, blueprint)
            else -> throw IllegalArgumentException("Unsupported runtime type $runtimeType")
        }
    }

    // The version is checked first, so a blueprint without one fails without a download.
    private fun downloadJavaServer(cachePath: Path, blueprint: BlueprintConfig): CachedServerFile {
        val javaVersion = requireNotNull(blueprint.runtime.withMap["version"]) { "Java version not specified" }
        val serverUrl = blueprint.serverUrl
        return when {
            serverVersionLoader.isJavaServerArchive(serverUrl) -> {
                val server = serverVersionLoader.findOrDownloadJavaServerArchive(cachePath, serverUrl)
                CachedServerFile.JavaArgumentFile(server, javaVersion)
            }

            else -> {
                val jar = serverVersionLoader.findOrDownloadServerJar(cachePath, serverUrl)
                CachedServerFile.Jar(jar.toPath(), javaVersion)
            }
        }
    }

    private fun downloadBinary(cachePath: Path, blueprint: BlueprintConfig): CachedServerFile {
        val binary = serverVersionLoader.findOrDownloadServerBinary(cachePath, blueprint.serverUrl)
        return CachedServerFile.Binary(binary.executable, binary.libraries)
    }
}
