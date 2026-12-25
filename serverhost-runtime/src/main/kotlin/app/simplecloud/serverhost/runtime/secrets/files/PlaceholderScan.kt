package app.simplecloud.serverhost.runtime.secrets.files

/**
 * When the materializer scans the whole server directory for files with placeholders, beyond the files that the
 * manifest, the copy steps and the configurators named. A manifest that asks for a scan always gets one.
 */
internal enum class PlaceholderScan {
    /** The copy steps couldn't name every copied file. */
    ALWAYS,

    /** Files from before, which nothing named, may hold placeholders until a manifest lists them. */
    WITHOUT_MANIFEST,

    /** The copy steps named every file of a freshly built server directory. */
    WHEN_MANIFEST_ASKS,
}
