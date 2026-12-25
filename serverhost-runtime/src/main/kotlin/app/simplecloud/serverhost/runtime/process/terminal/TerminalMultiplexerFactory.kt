package app.simplecloud.serverhost.runtime.process.terminal

import org.apache.logging.log4j.LogManager

/**
 * Picks the terminal multiplexer that sessions run in, so the order of preference (screen before tmux) and the
 * fallback when the configured one is missing are decided in one place.
 */
object TerminalMultiplexerFactory {

    private val logger = LogManager.getLogger(TerminalMultiplexerFactory::class.java)

    private val knownMultiplexers = listOf(
        ScreenMultiplexer(),
        TmuxMultiplexer(),
    )

    /**
     * The first available multiplexer, screen before tmux; `null` if neither is available.
     */
    fun getDefault(): TerminalMultiplexer? {
        return knownMultiplexers.firstOrNull { it.isAvailable() }
    }

    /**
     * The multiplexer named [name] (in any case) if it is available. Without a [name], or if that one isn't
     * available, it is [getDefault].
     */
    fun getByNameOrDefault(name: String?): TerminalMultiplexer? = when (name) {
        null -> getDefault()
        else -> getAvailableByNameOrDefault(name)
    }

    private fun getAvailableByNameOrDefault(name: String): TerminalMultiplexer? {
        val multiplexer = knownMultiplexers.firstOrNull { it.name.equals(name, ignoreCase = true) }
        return when {
            multiplexer != null && multiplexer.isAvailable() -> multiplexer

            else -> {
                logger.warn("The requested multiplexer '$name' is not available; using the first available one")
                getDefault()
            }
        }
    }
}
