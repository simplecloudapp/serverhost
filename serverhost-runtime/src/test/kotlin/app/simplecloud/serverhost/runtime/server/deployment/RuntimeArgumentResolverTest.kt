package app.simplecloud.serverhost.runtime.server.deployment

import org.spongepowered.configurate.BasicConfigurationNode
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

class RuntimeArgumentResolverTest {

    private val deploymentInformation = BasicConfigurationNode.root().also {
        it.node("port").set(25565)
    }

    @Test
    fun `splits plain arguments at any whitespace`() {
        assertEquals(
            listOf("-Xmx1G", "-Dfoo=bar", "--nogui"),
            RuntimeArgumentResolver.resolve("  -Xmx1G \t -Dfoo=bar\n--nogui  ", deploymentInformation),
        )
    }

    @Test
    fun `keeps whitespace inside placeholders`() {
        assertEquals(
            listOf("--port=25565", "--other"),
            RuntimeArgumentResolver.resolve("--port={{ runtime.port }} --other", deploymentInformation),
        )
    }

    @Test
    fun `closing braces outside a placeholder are plain characters`() {
        assertEquals(
            listOf("a}}b", "c"),
            RuntimeArgumentResolver.resolve("a}}b c", deploymentInformation),
        )
    }

    @Test
    fun `blank or missing values have no arguments`() {
        assertEquals(emptyList(), RuntimeArgumentResolver.resolve(null, deploymentInformation))
        assertEquals(emptyList(), RuntimeArgumentResolver.resolve(" \t ", deploymentInformation))
    }

    @Test
    fun `a value that only starts like json is split as plain arguments`() {
        assertEquals(
            listOf("[-Xmx1G", "-Dfoo=bar"),
            RuntimeArgumentResolver.resolve("[-Xmx1G -Dfoo=bar", deploymentInformation),
        )
    }

    @Test
    fun `splits at unicode whitespace but keeps line breaks inside placeholders`() {
        assertEquals(
            listOf("--port=25565", "--other"),
            RuntimeArgumentResolver.resolve("--port={{\nruntime.port\n}}\u00A0--other", deploymentInformation),
        )
    }

    @Test
    fun `an unclosed placeholder runs to the end`() {
        assertEquals(
            listOf("-a", "{{b c"),
            RuntimeArgumentResolver.resolve("-a {{b c", deploymentInformation),
        )
    }

    @Test
    fun `a placeholder ends at the first closing braces`() {
        assertEquals(
            listOf("{{{x}}}", "y"),
            RuntimeArgumentResolver.resolve("{{{x}}} y", deploymentInformation),
        )
    }

    @Test
    fun `splits very long arguments without running out of stack`() {
        val classpath = "a".repeat(100_000)

        assertEquals(
            listOf("-cp", classpath, "--nogui"),
            RuntimeArgumentResolver.resolve("-cp $classpath --nogui", deploymentInformation),
        )
    }

    @Test
    fun `splits an argument made of many placeholders`() {
        val placeholders = "{{x}}".repeat(10_000)

        assertEquals(
            listOf("-a", placeholders, "-b"),
            RuntimeArgumentResolver.splitPlainArguments("-a $placeholders -b"),
        )
    }

    @Test
    fun `keeps a long placeholder with whitespace in one argument`() {
        val placeholder = "{{ ${"x ".repeat(50_000)}}}"

        assertEquals(listOf(placeholder, "-b"), RuntimeArgumentResolver.splitPlainArguments("$placeholder -b"))
    }

    @Test
    fun `splits at every kind of unicode whitespace`() {
        assertEquals(
            listOf("a", "b", "c", "d", "e", "f"),
            RuntimeArgumentResolver.splitPlainArguments("a\u2003b\u3000c\u2028d\u000Be\u001Ff"),
        )
    }

    @Test
    fun `keeps a newline inside a placeholder`() {
        assertEquals(
            listOf("-a={{\nx\n}}", "-b"),
            RuntimeArgumentResolver.splitPlainArguments("-a={{\nx\n}}\n-b"),
        )
    }

    @Test
    fun `an unclosed placeholder keeps the rest of the input including whitespace`() {
        assertEquals(
            listOf("-a", "{{b \n c }"),
            RuntimeArgumentResolver.splitPlainArguments("-a {{b \n c }"),
        )
    }

    @Test
    fun `splits random input exactly like a plain character loop`() {
        val random = Random(SEED)
        repeat(RANDOM_INPUTS) {
            val input = randomInput(random)

            assertEquals(referenceSplit(input), RuntimeArgumentResolver.splitPlainArguments(input), "input: $input")
        }
    }

    private fun randomInput(random: Random): String =
        (0 until random.nextInt(MAX_RANDOM_PARTS))
            .joinToString("") { RANDOM_PARTS[random.nextInt(RANDOM_PARTS.size)] }

    /**
     * A plain character loop with the same splitting rules, the reference the scanner must match on any input.
     */
    private fun referenceSplit(value: String): List<String> {
        val arguments = mutableListOf<String>()
        val currentArgument = StringBuilder()
        var insidePlaceholder = false
        var index = 0

        fun finishArgument() {
            if (currentArgument.isNotEmpty()) {
                arguments.add(currentArgument.toString())
                currentArgument.clear()
            }
        }

        while (index < value.length) {
            when {
                value.startsWith("{{", index) -> {
                    insidePlaceholder = true
                    currentArgument.append("{{")
                    index += 2
                }

                insidePlaceholder && value.startsWith("}}", index) -> {
                    insidePlaceholder = false
                    currentArgument.append("}}")
                    index += 2
                }

                value[index].isWhitespace() && !insidePlaceholder -> {
                    finishArgument()
                    index++
                }

                else -> {
                    currentArgument.append(value[index])
                    index++
                }
            }
        }
        finishArgument()
        return arguments
    }

    private companion object {
        const val SEED = 42
        const val RANDOM_INPUTS = 20_000
        const val MAX_RANDOM_PARTS = 24
        val RANDOM_PARTS = listOf(
            "a", "b", "-", "=", "{", "}", "{{", "}}", "{{{", "}}}", " ", "  ", "\t", "\n", "\r",
            "\u00A0", "\u2003", "\u2028", "\u3000", "\u001C", "\u200B", "\uFEFF", "é", "\uD83D\uDE00",
        )
    }
}
