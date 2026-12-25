package app.simplecloud.serverhost.runtime.secrets.sharedkey

import app.simplecloud.serverhost.runtime.secrets.controller.EncryptionKey
import app.simplecloud.serverhost.runtime.secrets.controller.FakeControllerSharedKeyGateway
import java.nio.file.Path
import java.security.KeyPair
import kotlin.io.path.writeText
import kotlin.test.assertEquals

/** A controller that has registered the public half of [keyPair]. */
internal fun controllerWithKey(keyPair: KeyPair): FakeControllerSharedKeyGateway =
    FakeControllerSharedKeyGateway().apply {
        getEncryptionKeyHandler = { encryptionKeyOf(keyPair) }
    }

internal fun encryptionKeyOf(keyPair: KeyPair): EncryptionKey =
    EncryptionKey(
        publicKeyPem = SharedKeyCrypto.encodePublicKeyPem(keyPair.public),
        fingerprint = SharedKeyCrypto.fingerprint(keyPair.public),
    )

/** A manager that holds [keyPair], saved in [keyPath] and confirmed by the controller. */
internal suspend fun readySharedKeyManager(keyPath: Path, keyPair: KeyPair): SharedKeyManager {
    keyPath.writeText(SharedKeyCrypto.encodePrivateKeyPem(keyPair.private))
    val manager = SharedKeyManager.load(controllerWithKey(keyPair), keyPath)
    assertEquals(SharedKeyManager.Status.READY, manager.synchronizeWithController("holder"))
    return manager
}
