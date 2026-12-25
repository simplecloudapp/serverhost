package app.simplecloud.serverhost.runtime.rest.filebrowser.ignore

import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/**
 * The ignore rules of each directory, read at most once by one user of the cache: a tree walk, a check of one path, or
 * an extraction. A walk asks for the rules of the same directories for every entry, and this keeps it from re-reading
 * their ignore files each time. Each user creates its own, so one request can read an ignore file more than once, an
 * edited ignore file applies from the next use on, and nothing is kept between requests.
 */
class FileBrowserIgnoreRulesCache {

    private val rulesByDirectory = ConcurrentHashMap<Path, FileBrowserIgnoreRules>()

    fun rulesOf(directory: Path): FileBrowserIgnoreRules {
        return rulesByDirectory.computeIfAbsent(directory, FileBrowserIgnoreRules::load)
    }
}
