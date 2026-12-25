package app.simplecloud.serverhost.workflows.action.defaults.archive

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.io.path.isDirectory

/**
 * A file or directory `simplecloud/compress` writes into an archive, under [name]. It exists so that one walk over the
 * source serves every format: 7z has its own writer, the other formats an archive stream.
 *
 * @property path Where the content is read from
 * @property name The entry name: the path below the compressed directory with `/` separators, or the file name of a
 * compressed file
 */
internal data class ArchiveSourceEntry(val path: Path, val name: String, val isDirectory: Boolean) {

    companion object {

        /**
         * The entries for [source]: the file itself, or everything below the directory, each directory before what it
         * contains. Links below the directory are not followed, like `simplecloud/copy` does: a link to a file is
         * stored as a copy of the file, a link to a directory as an empty directory.
         */
        fun listFor(source: Path): List<ArchiveSourceEntry> = when {
            source.isDirectory() -> listBelow(source, source)
            else -> listOf(ArchiveSourceEntry(source, source.fileName.toString(), isDirectory = false))
        }

        private fun listBelow(root: Path, directory: Path): List<ArchiveSourceEntry> {
            val children = Files.list(directory).use { paths -> paths.toList() }
            return children.flatMap { child -> listEntry(root, child) }
        }

        private fun listEntry(root: Path, path: Path): List<ArchiveSourceEntry> {
            val name = root.relativize(path).joinToString("/")
            return when {
                path.isDirectory(LinkOption.NOFOLLOW_LINKS) ->
                    listOf(ArchiveSourceEntry(path, name, isDirectory = true)) + listBelow(root, path)

                path.isDirectory() -> listOf(ArchiveSourceEntry(path, name, isDirectory = true))

                else -> listOf(ArchiveSourceEntry(path, name, isDirectory = false))
            }
        }
    }
}
