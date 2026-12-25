package app.simplecloud.serverhost.configurator.format

import app.simplecloud.serverhost.configurator.ScalarValue

internal object TomlScalarEditor {

    fun render(content: String, values: Map<List<String>, ScalarValue>): String? {
        if (values.keys.any(List<String>::isEmpty)) {
            return null
        }

        // A line inside a multiline string can look exactly like a setting.
        if (content.contains("\"\"\"") || content.contains("'''")) return null

        val scan = ScalarText.lines(content).fold(Scan(remainingPaths = values.keys)) { scan, line ->
            scanLine(scan, line, values) ?: return null
        }
        return when {
            scan.remainingPaths.isNotEmpty() -> null
            else -> ScalarText.applyReplacements(content, scan.replacements)
        }
    }

    /** Returns the scan state after [line], or null if the content can't be edited line by line. */
    private fun scanLine(scan: Scan, line: ScalarLine, values: Map<List<String>, ScalarValue>): Scan? {
        val commentStart = findComment(line.text)
        val statement = line.text.substring(0, commentStart).trim()
        return when {
            statement.startsWith("[[") && statement.endsWith("]]") ->
                enterArrayTable(scan, statement.substring(2, statement.length - 2))

            statement.startsWith('[') && statement.endsWith(']') ->
                enterTable(scan, statement.substring(1, statement.length - 1))

            statement.isNotEmpty() -> scanKeyValue(scan, line, statement, commentStart, values)

            else -> scan
        }
    }

    private fun enterArrayTable(scan: Scan, header: String): Scan? {
        val rawTablePath = parseDottedKey(header) ?: return null
        val collectionPath = resolveArrayCollectionPath(rawTablePath, scan.currentArrayIndices)
        val index = scan.nextArrayIndices.getOrDefault(collectionPath, 0)
        val outerArrayIndices = scan.currentArrayIndices.filterKeys { path ->
            !(path.size > rawTablePath.size && path.take(rawTablePath.size) == rawTablePath)
        }
        return scan.copy(
            tablePath = collectionPath + index.toString(),
            currentArrayIndices = outerArrayIndices + (rawTablePath to index),
            nextArrayIndices = scan.nextArrayIndices + (collectionPath to index + 1),
        )
    }

    private fun enterTable(scan: Scan, header: String): Scan? = when (val rawTablePath = parseDottedKey(header)) {
        null -> null
        else -> scan.copy(tablePath = resolveTablePath(rawTablePath, scan.currentArrayIndices))
    }

    private fun scanKeyValue(
        scan: Scan,
        line: ScalarLine,
        statement: String,
        commentStart: Int,
        values: Map<List<String>, ScalarValue>,
    ): Scan? {
        val separator = ScalarText.indexOfUnquoted(statement, '=')
        val keyPath = when {
            separator > 0 -> parseDottedKey(statement.substring(0, separator).trim())
            else -> null
        }
        val path = when (keyPath) {
            null -> null
            else -> scan.tablePath + keyPath
        }
        if (path == null || path !in scan.remainingPaths) return scan

        val valueStart = ScalarText.skipWhitespace(line.text, line.text.indexOf(statement) + separator + 1)
        val valueEnd = ScalarText.trimWhitespaceBefore(line.text, commentStart)
        return scan.copy(
            remainingPaths = scan.remainingPaths - setOf(path),
            replacements = scan.replacements + ScalarReplacement(
                start = line.start + valueStart,
                end = line.start + valueEnd,
                value = values.getValue(path).literal,
            ),
        )
    }

    /** Resolves `[[a.b]]` to the path of its array, with the current index of every enclosing array of tables. */
    private fun resolveArrayCollectionPath(
        rawPath: List<String>,
        currentArrayIndices: Map<List<String>, Int>,
    ): List<String> = when {
        rawPath.isEmpty() -> emptyList()
        else -> resolveTablePath(rawPath.dropLast(1), currentArrayIndices) + rawPath.last()
    }

    /** Resolves `[a.b]` to its path, with the current index after every segment that is an array of tables. */
    private fun resolveTablePath(
        rawPath: List<String>,
        currentArrayIndices: Map<List<String>, Int>,
    ): List<String> = rawPath.indices.flatMap { index ->
        when (val arrayIndex = currentArrayIndices[rawPath.take(index + 1)]) {
            null -> listOf(rawPath[index])
            else -> listOf(rawPath[index], arrayIndex.toString())
        }
    }

    /** Parses a dotted key like `a."b.c".d` into its segments, or returns null if a segment is invalid. */
    private tailrec fun parseDottedKey(
        value: String,
        segmentStart: Int = 0,
        segments: List<String> = emptyList(),
    ): List<String>? {
        if (segmentStart >= value.length) return segments

        val separator = when (val dot = ScalarText.indexOfUnquoted(value, '.', segmentStart)) {
            -1 -> value.length
            else -> dot
        }
        return when (val segment = parseKeySegment(value.substring(segmentStart, separator).trim())) {
            null -> null
            else -> parseDottedKey(value, separator + 1, segments + segment)
        }
    }

    private fun parseKeySegment(segment: String): String? = when {
        segment.isEmpty() -> null

        segment.startsWith('\'') && segment.endsWith('\'') -> segment.substring(1, segment.length - 1)

        segment.startsWith('"') && segment.endsWith('"') && '\\' !in segment ->
            segment.substring(1, segment.length - 1)

        segment.all { character -> character.isLetterOrDigit() || character == '_' || character == '-' } -> segment

        else -> null
    }

    private fun findComment(line: String): Int = when (val comment = ScalarText.indexOfUnquoted(line, '#')) {
        -1 -> line.length
        else -> comment
    }

    /**
     * The state while scanning the lines: paths still to find, replacements found so far, the resolved path of
     * the current table, the current index of every open array of tables (by its header path) and the next index
     * of every array of tables (by its resolved path).
     */
    private data class Scan(
        val remainingPaths: Set<List<String>>,
        val replacements: List<ScalarReplacement> = emptyList(),
        val tablePath: List<String> = emptyList(),
        val currentArrayIndices: Map<List<String>, Int> = emptyMap(),
        val nextArrayIndices: Map<List<String>, Int> = emptyMap(),
    )
}
