package app.simplecloud.serverhost.runtime.server.deployment

import app.simplecloud.serverhost.runtime.minecraft.UnpackedJavaServer
import app.simplecloud.serverhost.runtime.process.JavaHeap
import app.simplecloud.serverhost.runtime.process.Program
import app.simplecloud.serverhost.runtime.process.Runtime
import app.simplecloud.serverhost.runtime.process.buildJavaArgumentFileCommand
import app.simplecloud.serverhost.runtime.process.buildJavaCommand
import java.nio.file.Path

/**
 * A server's jar, argument file or binary in the cache, with everything its kind decides: the name it gets in the
 * server directory, how it gets there and how the command runs it. [ServerFileDownloader] picks the kind from the
 * blueprint's runtime type and server URL, so the launch decides none of these by them itself.
 */
sealed interface CachedServerFile {

    val path: Path

    /**
     * The name of the file in the server directory, which the command refers to. It may lie in a folder there.
     */
    val fileName: String

    val placement: Placement

    /**
     * The files the server file needs in the server directory, by their paths there.
     */
    val libraries: Map<String, Path> get() = emptyMap()

    /**
     * The program that runs the file in the server directory, with [options] before it and [arguments] after it.
     */
    fun buildProgram(heap: JavaHeap, options: List<String>, arguments: List<String>): Program

    /**
     * A Java server file, run with `java -jar` of [javaVersion] under its own file name.
     */
    data class Jar(override val path: Path, val javaVersion: String) : CachedServerFile {

        override val fileName: String = path.fileName.toString()

        override val placement: Placement = Placement.forFile(fileName)

        override fun buildProgram(heap: JavaHeap, options: List<String>, arguments: List<String>): Program {
            val command = buildJavaCommand(fileName, heap, options, arguments)
            return Program(command, Runtime.Java(javaVersion))
        }
    }

    /**
     * A Java server that starts from its argument file, run with `java @<argument file>` of [javaVersion]. Its
     * libraries get the paths the argument file names.
     */
    data class JavaArgumentFile(val server: UnpackedJavaServer, val javaVersion: String) : CachedServerFile {

        override val path: Path = server.argumentFile

        override val fileName: String = server.argumentFileName

        override val placement: Placement = Placement.forFile(fileName)

        override val libraries: Map<String, Path> = server.libraries

        override fun buildProgram(heap: JavaHeap, options: List<String>, arguments: List<String>): Program {
            val command = buildJavaArgumentFileCommand(fileName, heap, options, arguments)
            return Program(command, Runtime.Java(javaVersion))
        }
    }

    /**
     * A native server executable, copied as [BINARY_FILE_NAME] and made executable, with the shared
     * libraries it loads from beside itself. The heap doesn't apply to it.
     */
    data class Binary(
        override val path: Path,
        val sharedLibraries: List<Path> = emptyList(),
    ) : CachedServerFile {

        override val fileName: String = BINARY_FILE_NAME

        override val placement: Placement = Placement.COPY_EXECUTABLE

        override val libraries: Map<String, Path> = sharedLibraries.associateBy { library ->
            library.fileName.toString()
        }

        override fun buildProgram(heap: JavaHeap, options: List<String>, arguments: List<String>): Program {
            val command = listOf("./$fileName") + options + arguments
            return Program(command)
        }
    }

    /**
     * How a server file gets into the server directory.
     */
    enum class Placement {

        /**
         * Hard-linked, or copied where linking fails (another file system, missing permission, ...).
         */
        LINK_OR_COPY,
        COPY,

        /**
         * Copied and made executable.
         */
        COPY_EXECUTABLE,
        ;

        companion object {
            /**
             * How a file named [fileName] that isn't executable is placed. A `.jar` is hard-linked, so all servers
             * share the cached jar. Any other file is copied: workflows write into such files in place, which would
             * change the cached file through a link.
             */
            fun forFile(fileName: String): Placement = when {
                fileName.endsWith(".jar", ignoreCase = true) -> LINK_OR_COPY
                else -> COPY
            }
        }
    }

    companion object {
        // The file name is kept from earlier versions.
        const val BINARY_FILE_NAME = "server-binary"
    }
}
