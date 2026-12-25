package app.simplecloud.serverhost.configurator

internal data class StructuredConfiguratorFileCase(
    val fileName: String,
    val type: ConfiguratorType,
    val content: String,
    val usernamePath: List<String>,
    val databasePath: List<String>,
)
