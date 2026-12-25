package app.simplecloud.serverhost.runtime.minecraft

import java.nio.file.Path

/**
 * A Java server that starts from an argument file instead of a jar, such as NeoForge. The argument file names its main
 * class and its libraries by their paths relative to the server directory, so all files must keep those paths there.
 *
 * @param argumentFileName the path of [argumentFile] in the server directory
 * @param libraries the other files, by their paths in the server directory
 */
data class UnpackedJavaServer(
    val argumentFileName: String,
    val argumentFile: Path,
    val libraries: Map<String, Path>,
)
