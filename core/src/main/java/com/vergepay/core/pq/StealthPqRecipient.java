package com.vergepay.core.pq;

import com.google.common.io.BaseEncoding;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Sender-side only. Never serialize the code or its read key into an RPC. */
public final class StealthPqRecipient implements AutoCloseable {
    private static final BaseEncoding BASE64 = BaseEncoding.base64Url().omitPadding();
    public final PqNetwork network;
    public final int height;
    private final byte[] readKey;
    private final byte[] commitment;
    private boolean closed;

    private StealthPqRecipient(PqNetwork network, int height, byte[] body) {
        this.network = network;
        this.height = height;
        this.readKey = Arrays.copyOfRange(body, 4, 36);
        this.commitment = Arrays.copyOfRange(body, 36, 68);
    }

    static String code(PqNetwork network, int height, byte[] key, byte[] registration) {
        if (height < network.preparationHeight || key.length != 32) throw invalid();
        byte[] body = new byte[72];
        try {
            String prefix = prefix(network);
            ByteBuffer data = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN);
            data.putInt(height).put(key).put(PqCodec.sha256(registration));
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(PqDerivation.ascii(prefix));
            digest.update(body, 0, 68);
            data.put(digest.digest(), 0, 4);
            return prefix + BASE64.encode(body);
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException(unavailable);
        } finally {
            Arrays.fill(body, (byte) 0);
        }
    }

    private static String prefix(PqNetwork network) {
        if (network == PqNetwork.MAIN) return "vergespqmain";
        if (network == PqNetwork.TEST) return "vergetestspq";
        return "vergespqreg3";
    }

    public static StealthPqRecipient decode(PqNetwork network, String code) {
        if (network == null || code == null || code.length() != 108) throw invalid();
        String prefix = prefix(network);
        if (!code.startsWith(prefix)) {
            throw invalid();
        }
        String encoded = code.substring(prefix.length());
        if (!BASE64.canDecode(encoded)) throw invalid();
        byte[] body = BASE64.decode(encoded);
        try {
            if (body.length != 72) throw invalid();
            int height = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN).getInt();
            if (height < network.preparationHeight || zero(body, 4) || zero(body, 36)) throw invalid();
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(prefix.getBytes(StandardCharsets.US_ASCII));
            digest.update(body, 0, 68);
            if (!MessageDigest.isEqual(Arrays.copyOf(digest.digest(), 4), Arrays.copyOfRange(body, 68, 72))) {
                throw invalid();
            }
            return new StealthPqRecipient(network, height, body);
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException(unavailable);
        } finally {
            Arrays.fill(body, (byte) 0);
        }
    }

    private static boolean zero(byte[] body, int offset) {
        int value = 0;
        for (int i = offset; i < offset + 32; i++) value |= body[i];
        return value == 0;
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid StealthPQ receiving code for this network");
    }

    static String registrationDomain(PqNetwork network) {
        return "Verge StealthPQ " + chain(network) + " registration";
    }

    private static String chain(PqNetwork network) {
        return network == PqNetwork.MAIN ? "main" : network == PqNetwork.TEST ? "test" : "regtest";
    }

    /** Only call after checking the transaction's inclusion at the code's height. */
    synchronized Profile match(PqTransaction tx) throws GeneralSecurityException {
        if (closed) throw new IllegalStateException("StealthPQ recipient closed");
        for (PqTransaction.Output output : tx.outputs) {
            if (output.amount != 0) continue;
            byte[] script = output.script();
            byte[] record = StealthPqFrame.SPR.payload(script);
            if (record == null || !MessageDigest.isEqual(commitment, PqCodec.sha256(script))) continue;
            try {
                return new Profile(network, false, open(record, registrationDomain(network)));
            } catch (AEADBadTagException notCurrent) {
                // Core also recognizes prerelease registrations by their authenticated domain.
                return new Profile(network, true, open(record, "Verge " + chain(network) + " SPQ record v1"));
            }
        }
        return null;
    }

    private byte[] open(byte[] record, String domain) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(readKey, "AES"),
                new GCMParameterSpec(128, record, 0, 12));
        cipher.updateAAD(domain.getBytes(StandardCharsets.US_ASCII));
        return cipher.doFinal(record, 12, record.length - 12);
    }

    @Override public synchronized void close() {
        Arrays.fill(readKey, (byte) 0);
        closed = true;
    }

    /** Authenticated public material, not a spend key or a payment address. */
    public static final class Profile {
        public final PqNetwork network;
        public final boolean prerelease;
        private final byte[] data;

        private Profile(PqNetwork network, boolean prerelease, byte[] data) {
            if (data.length != 2944 + 1184) throw invalid();
            this.network = network;
            this.prerelease = prerelease;
            this.data = data;
        }

        public byte[] packedMaster() { return Arrays.copyOf(data, 2944); }
        public byte[] scanPublicKey() { return Arrays.copyOfRange(data, 2944, data.length); }
    }
}
