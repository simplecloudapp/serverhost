package app.simplecloud.serverhost.runtime.test

import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Writes [files], as names with their content, as a `.zip` to [archive], replacing it, and returns [archive]. */
fun writeZip(archive: Path, vararg files: Pair<String, String>): Path {
    ZipOutputStream(Files.newOutputStream(archive)).use { zip ->
        for ((name, content) in files) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(content.toByteArray())
            zip.closeEntry()
        }
    }
    return archive
}
