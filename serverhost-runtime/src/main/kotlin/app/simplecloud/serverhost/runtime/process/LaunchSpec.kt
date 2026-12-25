package app.simplecloud.serverhost.runtime.process

import java.nio.file.Path

/**
 * Everything a [ProcessHost] needs to start a process. Request-specific code (a controller server start, a custom
 * backend request, ...) builds one; hosts know nothing about where it came from.
 *
 * @property name session name on terminal hosts, container name (with a `simplecloud-` prefix) on Docker
 * @property workingDirectory must exist and hold the program's files; mounted at `/server` and used as the working
 * directory in containers
 * @property ports the ports the process is reachable at: containers publish them, on this machine the process binds
 * them itself
 * @property memoryLimits applied by Docker; screen/tmux ignores them, so there only the program bounds its memory
 * (servers through their Java heap)
 */
data class LaunchSpec(
    val name: String,
    val program: Program,
    val workingDirectory: Path,
    val environment: Map<String, String> = emptyMap(),
    val ports: List<PublishedPort> = emptyList(),
    val memoryLimits: MemoryLimits? = null,
)
