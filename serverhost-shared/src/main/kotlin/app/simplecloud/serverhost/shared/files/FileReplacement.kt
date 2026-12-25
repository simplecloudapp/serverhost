package app.simplecloud.serverhost.shared.files

import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * Moves [source] over [target]. The move is atomic where the file system allows it, so readers see either the old or
 * the new file; where it doesn't ([AtomicMoveNotSupportedException]), a plain move replaces [target].
 */
fun replaceAtomically(source: Path, target: Path) {
    try {
        Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
    }
}
