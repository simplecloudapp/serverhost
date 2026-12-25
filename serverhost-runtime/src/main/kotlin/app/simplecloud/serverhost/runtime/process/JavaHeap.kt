package app.simplecloud.serverhost.runtime.process

/**
 * The JVM heap of a Java program in megabytes: `-Xms` and `-Xmx` (see [buildJavaCommand]).
 */
data class JavaHeap(
    val minMegabytes: Int,
    val maxMegabytes: Int,
)
