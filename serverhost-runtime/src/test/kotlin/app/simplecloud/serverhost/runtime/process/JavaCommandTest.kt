package app.simplecloud.serverhost.runtime.process

import kotlin.test.Test
import kotlin.test.assertEquals

class JavaCommandTest {

    @Test
    fun `heap, jvm arguments, jar and program arguments in order`() {
        assertEquals(
            listOf("java", "-Xmx1024M", "-Xms512M", "-Dexample=true", "-jar", "server.jar", "nogui", "--port", "25566"),
            buildJavaCommand(
                "server.jar",
                JavaHeap(512, 1024),
                listOf("-Dexample=true"),
                listOf("nogui", "--port", "25566"),
            ),
        )
    }

    @Test
    fun `an argument file takes the place of the jar`() {
        assertEquals(
            listOf("java", "-Xmx1024M", "-Xms512M", "-Dexample=true", "@libraries/unix_args.txt", "nogui"),
            buildJavaArgumentFileCommand(
                "libraries/unix_args.txt",
                JavaHeap(512, 1024),
                listOf("-Dexample=true"),
                listOf("nogui"),
            ),
        )
    }

    @Test
    fun `without a heap the JVM picks its own`() {
        assertEquals(
            listOf("java", "-Dexample=true", "-jar", "server.jar", "nogui"),
            buildJavaCommand("server.jar", jvmArguments = listOf("-Dexample=true"), arguments = listOf("nogui")),
        )
    }
}
