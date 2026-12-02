package io.github.bytejuno.thetacore.plugin.market

import org.bouncycastle.math.ec.rfc8032.Ed25519

// RFC 8410 DER SubjectPublicKeyInfo: id-Ed25519, absent parameters, 32-byte BIT STRING.
private val ed25519SpkiPrefix = byteArrayOf(0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00)

internal fun isMarketPublicKey(encoded: ByteArray): Boolean =
    encoded.size == ed25519SpkiPrefix.size + Ed25519.PUBLIC_KEY_SIZE &&
        ed25519SpkiPrefix.indices.all { encoded[it] == ed25519SpkiPrefix[it] } &&
        Ed25519.validatePublicKeyFull(encoded, ed25519SpkiPrefix.size)

internal fun verifiesMarketSignature(encoded: ByteArray, message: ByteArray, signature: ByteArray): Boolean =
    signature.size == Ed25519.SIGNATURE_SIZE && isMarketPublicKey(encoded) &&
        Ed25519.verify(signature, 0, encoded, ed25519SpkiPrefix.size, message, 0, message.size)
