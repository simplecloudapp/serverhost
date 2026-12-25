package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

/**
 * How much one file browser request may write, read into memory or extract. The limits keep a single request from
 * filling the disk or the serverhost's memory; tests lower them to reach them with small files.
 *
 * @param maxUploadBytes the largest file a single PUT may upload
 * @param maxChunkBytes the largest chunk of a chunked upload
 * @param maxChunkedUploadBytes the largest file a chunked upload may assemble
 * @param maxTextReadBytes the largest file read as text into memory: shown in the editor, or checked for secrets
 * @param maxArchiveExtractBytes the most bytes one archive may extract
 * @param maxArchiveEntries the most entries one archive may hold
 * @param archiveMemoryLimitKiB the most memory decompressing one archive may use
 */
data class FileBrowserLimits(
    val maxUploadBytes: Long,
    val maxChunkBytes: Long,
    val maxChunkedUploadBytes: Long,
    val maxTextReadBytes: Long,
    val maxArchiveExtractBytes: Long,
    val maxArchiveEntries: Int,
    val archiveMemoryLimitKiB: Int,
) {

    companion object {
        private const val MIB = 1024L * 1024L

        val DEFAULT = FileBrowserLimits(
            maxUploadBytes = 256L * MIB,
            maxChunkBytes = 32L * MIB,
            maxChunkedUploadBytes = 5L * 1024L * MIB,
            maxTextReadBytes = 5L * MIB,
            maxArchiveExtractBytes = 1024L * MIB,
            maxArchiveEntries = 100_000,
            archiveMemoryLimitKiB = 256 * 1024,
        )
    }
}
