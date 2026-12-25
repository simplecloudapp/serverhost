package app.simplecloud.serverhost.runtime.secrets.files

/**
 * Writes the materialized content of a planned file and returns whether it changed the file. The materializer takes
 * it as a parameter so that tests can make a write fail and check what the manifest keeps.
 */
internal fun interface SecretFileWriter {

    fun write(plan: SecretMaterializationPlan): Boolean
}
