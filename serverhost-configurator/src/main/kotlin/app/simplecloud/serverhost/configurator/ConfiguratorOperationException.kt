package app.simplecloud.serverhost.configurator

/**
 * An operation of a configurator failed, whatever failed in it: its path, the download of its defaults, the disk or its
 * data. It exists so that the message names the operation, which the cause's own message doesn't.
 */
class ConfiguratorOperationException(message: String, cause: Exception) : Exception(message, cause)
