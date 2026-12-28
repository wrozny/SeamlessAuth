package seamlessauth.core;

import java.security.GeneralSecurityException;
import java.security.InvalidKeyException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import javax.crypto.KeyAgreement;

/** Thin wrapper over the JDK's X25519 that uses raw 32-byte public keys. */
final class X25519 {
    static final int KEY_BYTES = 32;
    /** DER header of a SubjectPublicKeyInfo with the X25519 OID; the raw key follows it. */
    private static final byte[] DER_PREFIX = {0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x6e, 0x03, 0x21, 0x00};

    private X25519() {}

    static KeyPair generate() {
        try {
            return KeyPairGenerator.getInstance("X25519").generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("X25519 unavailable", e);
        }
    }

    static byte[] rawPublic(PublicKey key) {
        byte[] der = key.getEncoded();
        if (der.length != DER_PREFIX.length + KEY_BYTES
                || !Arrays.equals(der, 0, DER_PREFIX.length, DER_PREFIX, 0, DER_PREFIX.length)) {
            throw new IllegalArgumentException("Not an X25519 public key");
        }
        return Arrays.copyOfRange(der, DER_PREFIX.length, der.length);
    }

    static byte[] agree(PrivateKey own, byte[] peerPublic) throws GeneralSecurityException {
        if (peerPublic.length != KEY_BYTES) {
            throw new InvalidKeyException("Bad X25519 key length");
        }
        byte[] der = Arrays.copyOf(DER_PREFIX, DER_PREFIX.length + KEY_BYTES);
        System.arraycopy(peerPublic, 0, der, DER_PREFIX.length, KEY_BYTES);
        PublicKey peer = KeyFactory.getInstance("X25519").generatePublic(new X509EncodedKeySpec(der));
        KeyAgreement agreement = KeyAgreement.getInstance("X25519");
        agreement.init(own);
        agreement.doPhase(peer, true); // The JDK rejects small-order points here.
        return agreement.generateSecret();
    }
}
