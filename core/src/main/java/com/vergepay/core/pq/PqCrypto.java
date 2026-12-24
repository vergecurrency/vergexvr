package com.vergepay.core.pq;

import org.bouncycastle.crypto.CryptoException;
import org.bouncycastle.crypto.params.MLDSAParameters;
import org.bouncycastle.crypto.params.MLDSAPrivateKeyParameters;
import org.bouncycastle.crypto.params.MLDSAPublicKeyParameters;
import org.bouncycastle.crypto.params.ParametersWithContext;
import org.bouncycastle.crypto.params.ParametersWithRandom;
import org.bouncycastle.crypto.signers.MLDSASigner;

import java.io.ByteArrayOutputStream;
import java.security.SecureRandom;
import java.util.Arrays;

/** FIPS 204 ML-DSA-44 with Core's exact transaction context; no classical fallback. */
public final class PqCrypto {
    public static final int PUBLIC_KEY_BYTES = 1312;
    public static final int SIGNATURE_BYTES = 2420;
    public static final String KEY_ID_DOMAIN = "Verge/PQKey/MLDSA44/v1";
    public static final String TRANSACTION_CONTEXT = "Verge/Transaction/MLDSA44/v1";
    private static final SecureRandom RANDOM = new SecureRandom();

    private PqCrypto() {}

    private static MLDSAPrivateKeyParameters importSeed(byte[] seed) {
        if (seed == null || seed.length != 32) throw new IllegalArgumentException("ML-DSA-44 requires a 32-byte seed");
        // The backend may retain and erase its seed buffer when destroy() runs.
        byte[] owned = seed.clone();
        try {
            return new MLDSAPrivateKeyParameters(MLDSAParameters.ml_dsa_44, owned);
        } catch (RuntimeException e) {
            Arrays.fill(owned, (byte) 0);
            throw e;
        }
    }

    public static byte[] publicKey(byte[] seed) {
        MLDSAPrivateKeyParameters key = importSeed(seed);
        try {
            byte[] publicKey = key.getPublicKey();
            if (publicKey.length != PUBLIC_KEY_BYTES) throw new IllegalStateException("Incorrect ML-DSA backend");
            return publicKey;
        } finally {
            key.destroy();
        }
    }

    public static byte[] keyId(byte[] publicKey) {
        if (publicKey == null || publicKey.length != PUBLIC_KEY_BYTES) throw new IllegalArgumentException("Invalid PQ public key");
        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        PqCodec.vector(encoded, PqDerivation.ascii(KEY_ID_DOMAIN));
        PqCodec.vector(encoded, publicKey);
        return PqCodec.hash256(encoded.toByteArray());
    }

    public static byte[] signHash(byte[] seed, byte[] digest) {
        if (digest == null || digest.length != 32) throw new IllegalArgumentException("Expected Core transaction digest");
        return signWithKey(importSeed(seed), digest);
    }

    static byte[] signWithKey(MLDSAPrivateKeyParameters key, byte[] digest) {
        MLDSASigner signer = new MLDSASigner();
        try {
            signer.init(true, new ParametersWithContext(new ParametersWithRandom(key, RANDOM),
                    PqDerivation.ascii(TRANSACTION_CONTEXT)));
            signer.update(digest, 0, digest.length);
            byte[] signature = signer.generateSignature();
            if (signature.length != SIGNATURE_BYTES) throw new IllegalStateException("Incorrect ML-DSA backend");
            return signature;
        } catch (CryptoException e) {
            throw new IllegalStateException("PQ signing failed", e);
        } finally {
            // Drop the signer's private-parameter references before destroying the imported key.
            try {
                signer.init(false, new ParametersWithContext(key.getPublicKeyParameters(),
                        PqDerivation.ascii(TRANSACTION_CONTEXT)));
            } finally {
                key.destroy();
            }
        }
    }

    public static boolean verifyHash(byte[] publicKey, byte[] digest, byte[] signature) {
        if (publicKey == null || publicKey.length != PUBLIC_KEY_BYTES || digest == null || digest.length != 32
                || signature == null || signature.length != SIGNATURE_BYTES) return false;
        try {
            MLDSASigner verifier = new MLDSASigner();
            verifier.init(false, new ParametersWithContext(
                    new MLDSAPublicKeyParameters(MLDSAParameters.ml_dsa_44, publicKey),
                    PqDerivation.ascii(TRANSACTION_CONTEXT)));
            verifier.update(digest, 0, digest.length);
            return verifier.verifySignature(signature);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public static byte[] scriptSig(byte[] signature, byte[] publicKey, int hashType) {
        if (signature == null || signature.length != SIGNATURE_BYTES || publicKey == null
                || publicKey.length != PUBLIC_KEY_BYTES || (hashType != 1 && hashType != 0x41)) {
            throw new IllegalArgumentException("Invalid PQ signature proof");
        }
        byte[] encodedSignature = Arrays.copyOf(signature, signature.length + 1);
        encodedSignature[signature.length] = (byte) hashType;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        for (byte[] value : new byte[][] {encodedSignature, publicKey}) {
            for (int offset = 0; offset < value.length; offset += 520) {
                int size = Math.min(520, value.length - offset);
                output.write(0x4d); // All canonical chunks here are between 256 and 520 bytes.
                output.write(size & 255);
                output.write(size >>> 8);
                output.write(value, offset, size);
            }
        }
        return output.toByteArray();
    }
}
