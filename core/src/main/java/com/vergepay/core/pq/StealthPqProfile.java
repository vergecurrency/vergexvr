// Copyright (c) 2026 The Verge developers. MIT license.
package com.vergepay.core.pq;

import org.bouncycastle.crypto.SecretWithEncapsulation;
import org.bouncycastle.crypto.kems.MLKEMExtractor;
import org.bouncycastle.crypto.kems.MLKEMGenerator;
import org.bouncycastle.crypto.params.MLDSAPrivateKeyParameters;
import org.bouncycastle.crypto.params.MLKEMParameters;
import org.bouncycastle.crypto.params.MLKEMPrivateKeyParameters;
import org.bouncycastle.crypto.params.MLKEMPublicKeyParameters;

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.security.auth.DestroyFailedException;

/** One recoverable profile per account. Only public ciphertexts are cached by the wallet. */
public final class StealthPqProfile implements AutoCloseable {
    private static final MLKEMParameters KEM = MLKEMParameters.ml_kem_768;
    private static final SecureRandom RNG = new SecureRandom();
    final PqNetwork network;
    private final StealthPqDerivation derivation;
    private final byte[] masterSeed, master, readKey, registration;
    private final MLKEMPrivateKeyParameters scan;
    private boolean closed;

    StealthPqProfile(PqNetwork network, byte[] root) {
        this.network = network;
        derivation = StealthPqDerivation.forNetwork(network);
        masterSeed = derive(root, "master", 32);
        master = derivation.master(masterSeed);
        byte[] seed = derive(root, "scan", 64);
        try {
            scan = new MLKEMPrivateKeyParameters(KEM, seed);
        } finally {
            Arrays.fill(seed, (byte) 0);
        }
        byte[] material = ByteBuffer.allocate(4128).put(master).put(scan.getPublicKey()).array();
        // A unique key/IV pair per immutable plaintext. Restore must reproduce exactly the same SPR.
        byte[] prk = derive(root, "registration", 64);
        byte[] pair = PqDerivation.hmac(prk, PqCodec.sha256(material));
        readKey = Arrays.copyOf(pair, 32);
        byte[] iv = Arrays.copyOfRange(pair, 32, 44);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(readKey, "AES"), new GCMParameterSpec(128, iv));
            cipher.updateAAD(PqDerivation.ascii(StealthPqRecipient.registrationDomain(network)));
            registration = StealthPqFrame.SPR.script(ByteBuffer.allocate(StealthPqFrame.SPR.payloadSize)
                    .put(iv).put(cipher.doFinal(material)).array());
        } catch (GeneralSecurityException e) {
            close();
            throw new IllegalStateException("Cannot seal registration", e);
        } finally {
            Arrays.fill(prk, (byte) 0);
            Arrays.fill(pair, (byte) 0);
            Arrays.fill(material, (byte) 0);
        }
    }

    private byte[] derive(byte[] root, String role, int length) {
        String chain = network == PqNetwork.MAIN ? "main" : "test";
        byte[] expanded = PqDerivation.hmac(root,
                PqDerivation.ascii("Verge/PQWallet/StealthPQ/" + chain + "/v1/" + role));
        try { return Arrays.copyOf(expanded, length); }
        finally { Arrays.fill(expanded, (byte) 0); }
    }

    public byte[] registration() { return registration.clone(); }

    String code(int height) {
        if (closed) throw new IllegalStateException("Closed StealthPQ profile");
        return StealthPqRecipient.code(network, height, readKey, registration);
    }

    public static final class Payment {
        public final PqAddress destination;
        private final byte[] ciphertext;

        private Payment(PqNetwork network, byte[] publicKey, byte[] ciphertext) {
            destination = new PqAddress(network, PqCrypto.keyId(publicKey), false);
            this.ciphertext = ciphertext.clone();
        }

        public byte[] notice() { return StealthPqFrame.SPQ.script(ciphertext); }
    }

    public static Payment payment(StealthPqRecipient.Profile recipient) throws GeneralSecurityException {
        if (!recipient.network.supportsStealthPq() || recipient.prerelease) {
            throw new IllegalArgumentException("Unsupported StealthPQ profile");
        }
        MLKEMPublicKeyParameters key = new MLKEMPublicKeyParameters(KEM, recipient.scanPublicKey());
        SecretWithEncapsulation result = new MLKEMGenerator(RNG).generateEncapsulated(key);
        byte[] secret = result.getSecret();
        try {
            byte[] publicKey = StealthPqDerivation.forNetwork(recipient.network).child(recipient.packedMaster(), secret);
            return new Payment(recipient.network, publicKey, result.getEncapsulation());
        } finally {
            Arrays.fill(secret, (byte) 0);
            try { result.destroy(); }
            catch (DestroyFailedException e) { throw new GeneralSecurityException(e); }
        }
    }

    private byte[] shared(byte[] ciphertext) {
        if (closed || ciphertext.length != StealthPqFrame.SPQ.payloadSize) throw new IllegalArgumentException();
        return new MLKEMExtractor(scan).extractSecret(ciphertext);
    }

    byte[] publicKey(byte[] ciphertext) {
        byte[] secret = shared(ciphertext);
        try { return derivation.child(master, secret); }
        finally { Arrays.fill(secret, (byte) 0); }
    }

    byte[] sign(byte[] ciphertext, byte[] expectedId, byte[] digest, boolean postPos) {
        byte[] secret = shared(ciphertext);
        try {
            MLDSAPrivateKeyParameters key = derivation.signingKey(masterSeed, master, secret);
            byte[] pub = key.getPublicKey();
            if (!MessageDigest.isEqual(PqCrypto.keyId(pub), expectedId) || digest.length != 32) {
                key.destroy();
                throw new IllegalStateException("StealthPQ key mismatch");
            }
            byte[] signature = PqCrypto.signWithKey(key, digest);
            if (!PqCrypto.verifyHash(pub, digest, signature)) throw new IllegalStateException("StealthPQ signing failed");
            return PqCrypto.scriptSig(signature, pub, postPos ? 0x41 : 1);
        } finally {
            Arrays.fill(secret, (byte) 0);
        }
    }

    /** Exercise the actual registration and child signing path before offering a code. */
    String checkedCode(int height, PqTransaction tx) throws GeneralSecurityException {
        String code = code(height);
        try (StealthPqRecipient recipient = StealthPqRecipient.decode(network, code)) {
            StealthPqRecipient.Profile opened = recipient.match(tx);
            if (opened == null) return null;
            Payment proof = payment(opened);
            sign(proof.ciphertext, proof.destination.id(), PqCodec.sha256(registration),
                    height >= network.activationHeight);
            return code;
        }
    }

    @Override public void close() {
        closed = true;
        Arrays.fill(readKey, (byte) 0);
        Arrays.fill(masterSeed, (byte) 0);
        Arrays.fill(master, (byte) 0);
        scan.destroy();
    }
}
