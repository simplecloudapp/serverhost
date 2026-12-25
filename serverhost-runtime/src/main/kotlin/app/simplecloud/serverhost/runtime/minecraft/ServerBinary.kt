package app.simplecloud.serverhost.runtime.minecraft

import java.nio.file.Path

/**
 * A server binary, and the shared libraries it loads from beside itself, such as Calcite's `libwasmtime.so`.
 */
data class ServerBinary(val executable: Path, val libraries: List<Path> = emptyList())
