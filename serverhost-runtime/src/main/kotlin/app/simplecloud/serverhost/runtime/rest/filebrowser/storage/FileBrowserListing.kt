package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import app.simplecloud.serverhost.runtime.rest.RestApiRequestException
import app.simplecloud.serverhost.runtime.rest.filebrowser.ignore.FileBrowserIgnoreRulesCache
import app.simplecloud.serverhost.runtime.rest.filebrowser.model.FileBrowserEntry
import app.simplecloud.serverhost.runtime.rest.filebrowser.model.FileBrowserEntryType
import app.simplecloud.serverhost.runtime.rest.filebrowser.model.FileBrowserListResponse
import io.ktor.http.HttpStatusCode
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.FileVisitOption
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.exists
import kotlin.io.path.isDirectory

/**
 * Lists directories for the file browser: a few levels of one directory, or a whole tree at once or in pages. A paged
 * walk reads the tree once and keeps that snapshot for its later pages, so the pages fit together even when files
 * change in between. It is kept only while pages are left, and its pages can be read for two minutes; an older
 * snapshot is removed at the next paged request. Listings name paths below the configured root, also for a request
 * that named a path variable.
 */
internal class FileBrowserListing {

    private val treeSnapshotsById = ConcurrentHashMap<String, TreeSnapshot>()

    fun list(directory: FileBrowserPath, depth: Int?): FileBrowserListResponse {
        requireDirectory(directory.absolute)
        val requestedDepth = depth ?: 1
        if (requestedDepth !in 1..MAX_LIST_DEPTH) {
            throw RestApiRequestException(
                "File list depth must be between 1 and $MAX_LIST_DEPTH",
                HttpStatusCode.BadRequest,
            )
        }
        val entries = walkTree(directory, requestedDepth)
        return FileBrowserListResponse(
            root = directory.root.id,
            path = directory.root.formatRelativePath(directory.absolute),
            entries = entries,
            depth = requestedDepth,
        )
    }

    /** Lists everything below [tree]; in pages when the request passes a [limit], a [cursor] or a [snapshotId]. */
    fun listTree(tree: FileBrowserPath, limit: Int?, cursor: String?, snapshotId: String?): FileBrowserListResponse {
        val exists = tree.absolute.exists(LinkOption.NOFOLLOW_LINKS)
        val isDirectory = tree.absolute.isDirectory(LinkOption.NOFOLLOW_LINKS)
        val paged = limit != null || !cursor.isNullOrEmpty() || !snapshotId.isNullOrBlank()
        val path = tree.root.formatRelativePath(tree.absolute)
        return when {
            !exists -> FileBrowserListResponse(root = tree.root.id, path = path, entries = emptyList())
            !isDirectory -> throw RestApiRequestException("Path is not a directory", HttpStatusCode.BadRequest)
            paged -> listTreePage(tree, limit, cursor, snapshotId)
            else -> FileBrowserListResponse(root = tree.root.id, path = path, entries = walkTree(tree, Int.MAX_VALUE))
        }
    }

    private fun listTreePage(
        tree: FileBrowserPath,
        limit: Int?,
        cursor: String?,
        snapshotId: String?,
    ): FileBrowserListResponse {
        if (limit != null && limit !in 1..MAX_TREE_PAGE_SIZE) {
            throw RestApiRequestException(
                "Tree page limit must be between 1 and $MAX_TREE_PAGE_SIZE",
                HttpStatusCode.BadRequest,
            )
        }
        val pageSize = limit ?: DEFAULT_TREE_PAGE_SIZE
        purgeExpiredTreeSnapshots(System.currentTimeMillis())
        val snapshot = findOrBuildTreeSnapshot(tree, snapshotId)
        val startIndex = indexAfterCursor(snapshot.entries, cursor)
        val endIndex = minOf(startIndex + pageSize, snapshot.entries.size)
        val entries = snapshot.entries.subList(startIndex, endIndex)
        val hasMore = endIndex < snapshot.entries.size
        keepSnapshotWhilePagesAreLeft(snapshot, hasMore)
        val nextCursor = when {
            hasMore -> entries.last().path
            else -> null
        }
        return FileBrowserListResponse(
            root = tree.root.id,
            path = snapshot.key.path,
            entries = entries,
            nextCursor = nextCursor,
            hasMore = hasMore,
            snapshotId = snapshot.id,
            totalEntries = snapshot.entries.size,
        )
    }

    private fun keepSnapshotWhilePagesAreLeft(snapshot: TreeSnapshot, hasMore: Boolean) {
        when {
            hasMore -> treeSnapshotsById[snapshot.id] = snapshot
            else -> treeSnapshotsById.remove(snapshot.id)
        }
    }

    // The cursor is the path of the previous page's last entry, exactly as it was listed: a listed name can hold `\`
    // or start or end with spaces, so the cursor is compared as it is, not trimmed or normalized.
    private fun indexAfterCursor(entries: List<FileBrowserEntry>, cursor: String?): Int {
        if (cursor.isNullOrEmpty()) {
            return 0
        }
        val cursorIndex = entries.indexOfFirst { entry -> entry.path == cursor }
        if (cursorIndex < 0) {
            throw RestApiRequestException("Tree cursor is no longer valid", HttpStatusCode.BadRequest)
        }
        return cursorIndex + 1
    }

    // A request without a snapshot ID starts a new walk, so it reads the tree as it is now.
    private fun findOrBuildTreeSnapshot(tree: FileBrowserPath, snapshotId: String?): TreeSnapshot {
        val key = TreeSnapshotKey(tree.root.id, tree.root.formatRelativePath(tree.absolute))
        val requestedSnapshotId = snapshotId.orEmpty().trim()
        return when {
            requestedSnapshotId.isEmpty() -> buildTreeSnapshot(tree, key)
            else -> findTreeSnapshot(requestedSnapshotId, key)
        }
    }

    private fun findTreeSnapshot(snapshotId: String, key: TreeSnapshotKey): TreeSnapshot {
        val snapshot = treeSnapshotsById[snapshotId]
            ?: throw RestApiRequestException("Tree snapshot expired", HttpStatusCode.BadRequest)
        if (snapshot.key != key) {
            throw RestApiRequestException("Tree snapshot does not match the requested path", HttpStatusCode.BadRequest)
        }
        return snapshot
    }

    private fun buildTreeSnapshot(tree: FileBrowserPath, key: TreeSnapshotKey): TreeSnapshot = TreeSnapshot(
        id = UUID.randomUUID().toString().replace("-", ""),
        key = key,
        entries = walkTree(tree, Int.MAX_VALUE),
        createdAtMillis = System.currentTimeMillis(),
    )

    private fun purgeExpiredTreeSnapshots(now: Long) {
        treeSnapshotsById.values.removeIf { snapshot -> now - snapshot.createdAtMillis > TREE_SNAPSHOT_TTL_MILLIS }
    }

    /** The entries below [tree] down to [maxDepth], directories first; see [TreeListingVisitor]. */
    private fun walkTree(tree: FileBrowserPath, maxDepth: Int): List<FileBrowserEntry> {
        val ignoreRules = FileBrowserIgnoreRulesCache()
        val entries = buildList {
            val visitor = TreeListingVisitor(tree, ignoreRules) { entry -> add(entry) }
            Files.walkFileTree(tree.absolute, emptySet<FileVisitOption>(), maxDepth, visitor)
        }
        return entries.sortedWith(DIRECTORIES_FIRST)
    }

    /**
     * Passes each entry below [tree] to [listEntry] as the walk visits it. It skips symbolic links and ignored paths,
     * and entries that vanish while it runs. A directory it may not read is listed without its contents.
     */
    private class TreeListingVisitor(
        private val tree: FileBrowserPath,
        private val ignoreRules: FileBrowserIgnoreRulesCache,
        private val listEntry: (FileBrowserEntry) -> Unit,
    ) : SimpleFileVisitor<Path>() {

        override fun preVisitDirectory(directory: Path, attributes: BasicFileAttributes): FileVisitResult {
            val isTreeRoot = directory == tree.absolute
            val isIgnored = !isTreeRoot && tree.root.isIgnored(directory, isDirectory = true, ignoreRules)
            if (!isTreeRoot && !isIgnored) {
                listEntry(toEntry(directory, tree.root.formatRelativePath(directory), attributes))
            }
            return when {
                isIgnored -> FileVisitResult.SKIP_SUBTREE
                else -> FileVisitResult.CONTINUE
            }
        }

        override fun visitFile(file: Path, attributes: BasicFileAttributes): FileVisitResult {
            val isListed = !attributes.isSymbolicLink &&
                !tree.root.isIgnored(file, attributes.isDirectory, ignoreRules)
            if (isListed) {
                listEntry(toEntry(file, tree.root.formatRelativePath(file), attributes))
            }
            return FileVisitResult.CONTINUE
        }

        override fun visitFileFailed(file: Path, error: IOException): FileVisitResult {
            val isUnreadableEntry = error is AccessDeniedException && file != tree.absolute
            return when {
                isUnreadableEntry -> visitUnreadableEntry(file)
                else -> continueIfVanished(error)
            }
        }

        // Lists an entry, mostly a directory, whose contents may not be read.
        private fun visitUnreadableEntry(file: Path): FileVisitResult {
            val attributes = Files.readAttributes(file, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            return visitFile(file, attributes)
        }
    }

    private data class TreeSnapshotKey(
        val root: String,
        val path: String,
    )

    private class TreeSnapshot(
        val id: String,
        val key: TreeSnapshotKey,
        val entries: List<FileBrowserEntry>,
        val createdAtMillis: Long,
    )

    companion object {
        private const val MAX_LIST_DEPTH = 5
        private const val MAX_TREE_PAGE_SIZE = 5_000
        private const val DEFAULT_TREE_PAGE_SIZE = 1_000
        private const val TREE_SNAPSHOT_TTL_MILLIS = 120_000L

        // Directories before files, each by path, ignoring case.
        private val DIRECTORIES_FIRST = compareBy<FileBrowserEntry>(
            { entry -> entry.type != FileBrowserEntryType.DIRECTORY },
            { entry -> entry.path.lowercase() },
        )
    }
}
