package app.simplecloud.serverhost.runtime.secrets.sharedkey

import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SharedKeyCryptoTest {

    @Test
    fun `encrypt and decrypt round trip with aad`() {
        val keyPair = SharedKeyCrypto.generateKeyPair()
        val aad = SharedKeyCrypto.secretAad("network-id", "MY_SECRET")
        val plaintext = "super-secret-value".toByteArray()

        val envelope = SharedKeyCrypto.encrypt(keyPair.public, plaintext, aad)
        val decrypted = SharedKeyCrypto.decrypt(keyPair.private, envelope, aad)

        assertEquals("super-secret-value", String(decrypted))
    }

    @Test
    fun `decrypt with wrong aad fails`() {
        val keyPair = SharedKeyCrypto.generateKeyPair()
        val envelope = SharedKeyCrypto.encrypt(
            keyPair.public,
            "value".toByteArray(),
            SharedKeyCrypto.secretAad("network-id", "KEY_A"),
        )

        assertFailsWith<Exception> {
            SharedKeyCrypto.decrypt(keyPair.private, envelope, SharedKeyCrypto.secretAad("network-id", "KEY_B"))
        }
    }

    @Test
    fun `pem encoding round trips and fingerprint is stable`() {
        val keyPair = SharedKeyCrypto.generateKeyPair()

        val publicPem = SharedKeyCrypto.encodePublicKeyPem(keyPair.public)
        val privatePem = SharedKeyCrypto.encodePrivateKeyPem(keyPair.private)

        val parsedPublic = SharedKeyCrypto.parsePublicKeyPem(publicPem)
        val parsedPrivate = SharedKeyCrypto.parsePrivateKeyPem(privatePem)

        assertEquals(SharedKeyCrypto.fingerprint(keyPair.public), SharedKeyCrypto.fingerprint(parsedPublic))
        assertEquals(64, SharedKeyCrypto.fingerprint(parsedPublic).length)
        assertEquals(
            SharedKeyCrypto.fingerprint(keyPair.public),
            SharedKeyCrypto.fingerprint(SharedKeyCrypto.publicKeyOf(parsedPrivate)),
        )
    }

    /**
     * Decrypts a fixed envelope that another implementation of the format produced: the controller's Go encryption
     * (`rsa.EncryptOAEP`), which the controller has since dropped. The dashboard now encrypts secrets in the same
     * format with WebCrypto. The fixture guards against drift in the format, such as an MGF1 hash mismatch.
     */
    @Test
    fun `decrypts an envelope that another implementation of the format produced`() {
        val fixtureJson = checkNotNull(javaClass.getResource("/secrets/go-envelope-fixture.json")) {
            "missing go-envelope-fixture.json test resource"
        }.readText()
        val fixture = Gson().fromJson(fixtureJson, EnvelopeFixture::class.java)

        val privateKey = SharedKeyCrypto.parsePrivateKeyPem(fixture.privateKeyPem)
        val publicKey = SharedKeyCrypto.parsePublicKeyPem(fixture.publicKeyPem)

        assertEquals(fixture.fingerprint, SharedKeyCrypto.fingerprint(publicKey))
        assertEquals(fixture.fingerprint, SharedKeyCrypto.fingerprint(SharedKeyCrypto.publicKeyOf(privateKey)))

        val decrypted = SharedKeyCrypto.decrypt(
            privateKey,
            fixture.envelope,
            SharedKeyCrypto.secretAad(fixture.networkId, fixture.secretKey),
        )
        assertEquals(fixture.plaintext, String(decrypted))
    }

    private data class EnvelopeFixture(
        @SerializedName("private_key_pem") val privateKeyPem: String,
        @SerializedName("public_key_pem") val publicKeyPem: String,
        @SerializedName("fingerprint") val fingerprint: String,
        @SerializedName("network_id") val networkId: String,
        @SerializedName("secret_key") val secretKey: String,
        @SerializedName("envelope") val envelope: String,
        @SerializedName("plaintext") val plaintext: String,
    )
}
