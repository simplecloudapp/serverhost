package app.simplecloud.serverhost.runtime.update

/**
 * A serverhost version such as `0.0.1-beta.93`, split into its numeric core and its pre-release parts. It exists so the
 * coordinator can warn when the controller's update target is not newer than the running version; nothing else
 * depends on the order.
 */
internal data class ParsedVersion(
    val core: List<Int>,
    val preRelease: List<String>,
) {

    companion object {

        /**
         * Compares two versions like semantic versions do: by their core, numerically, missing parts counting as zero;
         * then a release is newer than its pre-releases, and pre-releases compare part by part. `null` if either
         * version can't be read.
         */
        fun compare(left: String, right: String): Int? {
            val leftVersion = parse(left) ?: return null
            val rightVersion = parse(right) ?: return null

            val coreComparison = compareCores(leftVersion.core, rightVersion.core)
            return when (coreComparison) {
                0 -> comparePreReleases(leftVersion.preRelease, rightVersion.preRelease)
                else -> coreComparison
            }
        }

        /** [version], with or without a leading `v`; `null` if its core isn't made of numbers. */
        fun parse(version: String): ParsedVersion? {
            val normalized = version.trim().removePrefix("v")
            if (normalized.isEmpty()) {
                return null
            }

            val parts = normalized.split('-', limit = 2)
            val coreTexts = parts[0].split('.')
            val coreParts = coreTexts.mapNotNull(String::toIntOrNull)
            if (coreParts.size != coreTexts.size) {
                return null
            }

            val preReleaseParts = when (parts.size) {
                2 -> parts[1].split('.').filter(String::isNotBlank)
                else -> emptyList()
            }
            return ParsedVersion(core = coreParts, preRelease = preReleaseParts)
        }

        private fun compareCores(left: List<Int>, right: List<Int>): Int {
            val size = maxOf(left.size, right.size)
            val partComparisons = (0 until size).map { index -> compareCorePart(left, right, index) }
            return partComparisons.firstOrNull { comparison -> comparison != 0 } ?: 0
        }

        private fun compareCorePart(left: List<Int>, right: List<Int>, index: Int): Int {
            val leftPart = left.getOrElse(index) { 0 }
            val rightPart = right.getOrElse(index) { 0 }
            return leftPart.compareTo(rightPart)
        }

        // A version without pre-release parts is the release, which is newer than its pre-releases.
        private fun comparePreReleases(left: List<String>, right: List<String>): Int = when {
            left.isEmpty() && right.isEmpty() -> 0
            left.isEmpty() -> 1
            right.isEmpty() -> -1
            else -> comparePreReleaseParts(left, right)
        }

        // Part by part; when one list is a prefix of the other, the shorter one is older.
        private fun comparePreReleaseParts(left: List<String>, right: List<String>): Int {
            val partComparisons = left.zip(right, ::comparePreReleasePart)
            val firstDifference = partComparisons.firstOrNull { comparison -> comparison != 0 }
            return firstDifference ?: left.size.compareTo(right.size)
        }

        // Numbers compare numerically and are older than words, which compare as text.
        private fun comparePreReleasePart(left: String, right: String): Int {
            val leftNumber = left.toIntOrNull()
            val rightNumber = right.toIntOrNull()
            return when {
                leftNumber != null && rightNumber != null -> leftNumber.compareTo(rightNumber)
                leftNumber != null -> -1
                rightNumber != null -> 1
                else -> left.compareTo(right)
            }
        }
    }
}
