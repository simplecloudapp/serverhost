package app.simplecloud.serverhost.runtime.secrets.files

import kotlinx.serialization.Serializable

@Serializable
data class SecretFileReference(
    val secret: String,
    val status: SecretFileReferenceStatus,
    /** Semantic path, or `null` when only an exact text occurrence is known. */
    val configurationPath: List<String>? = null,
    val source: SecretExpressionSource = SecretExpressionSource.SECRETS,
)
