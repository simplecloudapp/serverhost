package app.simplecloud.serverhost.detekt

import dev.detekt.api.Finding

/**
 * Where each finding points: its line and the first line of the reported element's text.
 */
fun List<Finding>.reported(): List<Pair<Int, String>> =
    map { it.entity.location.source.line to it.entity.ktElement.text.lines().first() }

/**
 * Like [reported], for findings of `lintWithContext`, whose analysed file is gone after linting: the element's text
 * is cut out of the linted [code].
 */
fun List<Finding>.reportedIn(code: String): List<Pair<Int, String>> = map {
    val text = it.entity.location.text
    it.entity.location.source.line to code.substring(text.start, text.end).lines().first()
}
