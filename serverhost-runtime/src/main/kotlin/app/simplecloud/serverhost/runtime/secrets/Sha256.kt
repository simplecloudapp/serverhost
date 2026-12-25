package app.simplecloud.serverhost.runtime.secrets

import java.security.MessageDigest
import java.util.HexFormat

/** The lowercase hex SHA-256 of a value: the fingerprint of a shared public key and of secret-managed file content. */
internal object Sha256 {
    fun hex(value: String): String = hex(value.toByteArray(Charsets.UTF_8))

    fun hex(value: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value)
        return HexFormat.of().formatHex(digest)
    }
}
