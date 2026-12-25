package app.simplecloud.serverhost.configurator

/**
 * A local configurator whose file doesn't exist. It has its own type so that callers can report it in one line: the
 * [message] says which configurator and where it was looked for, and a stack trace would add nothing.
 */
class ConfiguratorNotFoundException(override val message: String) : Exception(message)
