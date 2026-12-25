package app.simplecloud.serverhost.runtime.secrets.sharedkey

import app.simplecloud.serverhost.runtime.secrets.Sha256
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.interfaces.RSAPrivateCrtKey
import java.security.interfaces.RSAPrivateKey
import java.security.spec.MGF1ParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAPublicKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

/**
 * Shared key cryptography. The dashboard encrypts network secrets in this envelope format (`encryptNetworkSecret`),
 * and [encrypt] does for the Velocity forwarding secret that a serverhost creates. The controller's `internal/secrets`
 * package checks an envelope's version and size and computes the same key fingerprint.
 *
 * Envelope layout (v1), base64 (std) encoded:
 * ```
 * [0]                 version byte (0x01)
 * [1 : 1+modulusSize] RSA-OAEP-SHA256 encrypted AES-256 key
 * [.. +12]            AES-GCM nonce
 * [rest]              AES-256-GCM ciphertext (incl. tag), AAD-bound
 * ```
 */
object SharedKeyCrypto {

    private const val ENVELOPE_VERSION: Byte = 0x01
    private const val GCM_NONCE_SIZE = 12
    private const val GCM_TAG_BITS = 128
    private const val AES_KEY_SIZE = 32
    const val RSA_KEY_BITS = 4096

    // The dashboard's WebCrypto RSA-OAEP with SHA-256 uses SHA-256 for both the OAEP hash and MGF1. The JDK provider
    // defaults MGF1 to SHA-1, so it must be set explicitly.
    private val oaepParameters = OAEPParameterSpec(
        "SHA-256",
        "MGF1",
        MGF1ParameterSpec.SHA256,
        PSource.PSpecified.DEFAULT,
    )

    fun generateKeyPair(): KeyPair {
        val generator = KeyPairGenerator.getInstance("RSA")
        generator.initialize(RSA_KEY_BITS, SecureRandom())
        return generator.generateKeyPair()
    }

    fun encodePublicKeyPem(publicKey: PublicKey): String =
        encodePem("PUBLIC KEY", publicKey.encoded)

    fun encodePrivateKeyPem(privateKey: PrivateKey): String =
        encodePem("PRIVATE KEY", privateKey.encoded)

    fun parsePublicKeyPem(pem: String): PublicKey {
        val der = decodePem(pem, "PUBLIC KEY")
        return KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(der))
    }

    fun parsePrivateKeyPem(pem: String): PrivateKey {
        val der = decodePem(pem, "PRIVATE KEY")
        return KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(der))
    }

    fun publicKeyOf(privateKey: PrivateKey): PublicKey {
        val crtKey = privateKey as? RSAPrivateCrtKey
            ?: throw IllegalArgumentException("Private key does not carry the public exponent")
        return KeyFactory.getInstance("RSA")
            .generatePublic(RSAPublicKeySpec(crtKey.modulus, crtKey.publicExponent))
    }

    /**
     * Lowercase hex SHA-256 of the DER encoded SubjectPublicKeyInfo — identical
     * to the controller's fingerprint of the same key.
     */
    fun fingerprint(publicKey: PublicKey): String = Sha256.hex(publicKey.encoded)

    fun secretAad(networkId: String, secretKey: String): ByteArray =
        "$networkId/$secretKey".toByteArray(Charsets.UTF_8)

    fun encrypt(publicKey: PublicKey, plaintext: ByteArray, aad: ByteArray): String {
        val secureRandom = SecureRandom()
        val aesKey = ByteArray(AES_KEY_SIZE)
        secureRandom.nextBytes(aesKey)
        val nonce = ByteArray(GCM_NONCE_SIZE)
        secureRandom.nextBytes(nonce)

        val rsaCipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding")
        rsaCipher.init(Cipher.ENCRYPT_MODE, publicKey, oaepParameters)
        val wrappedKey = rsaCipher.doFinal(aesKey)

        val gcmCipher = Cipher.getInstance("AES/GCM/NoPadding")
        gcmCipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, nonce))
        gcmCipher.updateAAD(aad)
        val ciphertext = gcmCipher.doFinal(plaintext)

        val envelope = ByteArray(1 + wrappedKey.size + nonce.size + ciphertext.size)
        envelope[0] = ENVELOPE_VERSION
        wrappedKey.copyInto(envelope, 1)
        nonce.copyInto(envelope, 1 + wrappedKey.size)
        ciphertext.copyInto(envelope, 1 + wrappedKey.size + nonce.size)

        return Base64.getEncoder().encodeToString(envelope)
    }

    fun decrypt(privateKey: PrivateKey, envelopeBase64: String, aad: ByteArray): ByteArray {
        val envelope = Base64.getDecoder().decode(envelopeBase64)
        val modulusSize = modulusSizeBytes(privateKey)
        require(envelope.size > 1 + modulusSize + GCM_NONCE_SIZE) { "Envelope is truncated" }
        require(envelope[0] == ENVELOPE_VERSION) { "Unsupported envelope version ${envelope[0]}" }

        val wrappedKey = envelope.copyOfRange(1, 1 + modulusSize)
        val nonce = envelope.copyOfRange(1 + modulusSize, 1 + modulusSize + GCM_NONCE_SIZE)
        val ciphertext = envelope.copyOfRange(1 + modulusSize + GCM_NONCE_SIZE, envelope.size)

        val rsaCipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding")
        rsaCipher.init(Cipher.DECRYPT_MODE, privateKey, oaepParameters)
        val aesKey = rsaCipher.doFinal(wrappedKey)

        val gcmCipher = Cipher.getInstance("AES/GCM/NoPadding")
        gcmCipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, nonce))
        gcmCipher.updateAAD(aad)
        return gcmCipher.doFinal(ciphertext)
    }

    private fun modulusSizeBytes(privateKey: PrivateKey): Int {
        val rsaKey = privateKey as? RSAPrivateKey
            ?: throw IllegalArgumentException("Expected an RSA private key")
        return (rsaKey.modulus.bitLength() + 7) / 8
    }

    private fun encodePem(type: String, der: ByteArray): String {
        val base64 = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(der)
        return "-----BEGIN $type-----\n$base64\n-----END $type-----\n"
    }

    private fun decodePem(pem: String, type: String): ByteArray {
        val begin = "-----BEGIN $type-----"
        val end = "-----END $type-----"
        val beginIndex = pem.indexOf(begin)
        val endIndex = pem.indexOf(end)
        require(beginIndex >= 0 && endIndex > beginIndex) { "Expected a PEM encoded $type block" }
        val base64 = pem.substring(beginIndex + begin.length, endIndex).filterNot(Char::isWhitespace)
        return Base64.getDecoder().decode(base64)
    }
}
