package app.simplecloud.serverhost.runtime.process

/**
 * Builds `java -Xmx… -Xms… <jvm arguments> -jar <jar> <arguments>`, with `java` taken from `PATH`; run it with
 * [Runtime.Java].
 *
 * @param heap the JVM heap (`-Xms`/`-Xmx`); without one the JVM picks its own
 */
fun buildJavaCommand(
    jar: String,
    heap: JavaHeap? = null,
    jvmArguments: List<String> = emptyList(),
    arguments: List<String> = emptyList(),
): List<String> {
    return listOf("java") + heapOptions(heap) + jvmArguments + listOf("-jar", jar) + arguments
}

/**
 * Builds `java -Xmx… -Xms… <jvm arguments> @<argument file> <arguments>` like [buildJavaCommand], for a program whose
 * [argumentFile] holds its class path and main class.
 */
fun buildJavaArgumentFileCommand(
    argumentFile: String,
    heap: JavaHeap,
    jvmArguments: List<String>,
    arguments: List<String>,
): List<String> {
    return listOf("java") + heapOptions(heap) + jvmArguments + "@$argumentFile" + arguments
}

private fun heapOptions(heap: JavaHeap?): List<String> {
    return when (heap) {
        null -> emptyList()
        else -> listOf("-Xmx${heap.maxMegabytes}M", "-Xms${heap.minMegabytes}M")
    }
}
