package app.simplecloud.serverhost.configurator.format

/** One line of a file without its line break; [start] is the offset of its first character in the file. */
internal data class ScalarLine(
    val start: Int,
    val text: String,
)
