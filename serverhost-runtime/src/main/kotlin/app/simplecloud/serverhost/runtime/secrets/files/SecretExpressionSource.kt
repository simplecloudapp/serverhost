package app.simplecloud.serverhost.runtime.secrets.files

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Where a placeholder takes its value from. [contextSection] is the workflow context section that holds the values
 * and the name a placeholder starts with: `{{ secrets.KEY }}` or `{{ env.KEY }}`. It is also the serialized name.
 */
@Serializable
enum class SecretExpressionSource(val contextSection: String) {
    @SerialName("secrets")
    SECRETS("secrets"),

    @SerialName("env")
    ENVIRONMENT_VARIABLES("env"),
    ;

    companion object {
        fun fromContextSection(contextSection: String): SecretExpressionSource =
            entries.first { source -> source.contextSection == contextSection }
    }
}
