package app.simplecloud.serverhost.configurator

import app.simplecloud.serverhost.shared.http.Downloader
import app.simplecloud.serverhost.shared.http.GuardedHttpClient
import app.simplecloud.serverhost.shared.http.HttpPolicy
import java.io.File
import java.nio.file.Path

/**
 * A downloader that may reach [trustedHosts] over plain HTTP and on private addresses; all other hosts must use
 * HTTPS and public addresses, like in production.
 */
internal fun testDownloader(vararg trustedHosts: String): Downloader =
    Downloader(GuardedHttpClient(HttpPolicy(trustedHosts = trustedHosts.toSet())))

/** An executor with its remote cache in `cache` and its local configurators in `configurators` below [directory]. */
internal fun testConfiguratorExecutor(
    directory: Path,
    downloader: Downloader = testDownloader(),
): ConfiguratorExecutor =
    ConfiguratorExecutor(
        RemoteConfiguratorCache(downloader, directory.resolve("cache")),
        downloader,
        directory.resolve("configurators"),
    )

/** Runs the configurator [yaml] below [destination] and returns the values it wrote. */
internal fun configurateYaml(
    yaml: String,
    destination: Path,
    forwardingSecret: String = "unused",
    replace: Boolean = true,
    templates: ConfiguratorTemplates = TestTemplates(),
    jarProvider: () -> File? = { null },
): List<MappedConfiguratorValue> {
    val executor = testConfiguratorExecutor(destination)
    val config = executor.loadConfig(yaml, emptyMap(), forwardingSecret)
    return executor.configurate(config, destination.toFile(), replace, templates, jarProvider)
}

/** Templates that [resolveValue] and [resolvePath] map with the given functions; both keep the text by default. */
internal class TestTemplates(
    private val mapValue: (String) -> String = { value -> value },
    private val mapPath: (String) -> String = { path -> path },
) : ConfiguratorTemplates {

    override fun resolveValue(value: String): String = mapValue(value)

    override fun resolvePath(path: String): String = mapPath(path)
}
