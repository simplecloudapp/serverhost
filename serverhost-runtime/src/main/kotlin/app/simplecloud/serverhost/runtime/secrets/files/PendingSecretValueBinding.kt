package app.simplecloud.serverhost.runtime.secrets.files

import java.nio.file.Path

/** A binding that a configurator recorded for [file], waiting for the apply-secrets step to add it to the manifest. */
internal data class PendingSecretValueBinding(
    val file: Path,
    val binding: SecretValueBinding,
)
