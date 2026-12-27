// Copyright (c) 2026 The Verge developers. MIT license.
// Testnet v1 port of Verge Core src/wallet/stealthpq.cpp.
package com.vergepay.core.pq;

import org.bouncycastle.crypto.digests.SHAKEDigest;
import org.bouncycastle.crypto.params.MLDSAParameters;
import org.bouncycastle.crypto.params.MLDSAPrivateKeyParameters;

import java.nio.ByteBuffer;
import java.util.Arrays;

final class StealthPqDerivation {
    private static final String DOMAIN = "Verge StealthPQ testnet ";
    private static final int Q = 8380417, N = 256;
    private static final byte[] RHO = shake(256, 32, PqDerivation.ascii(DOMAIN + "shared matrix"));
    private static final int[] ROOTS = new int[N];
    private static final int[][][] MATRIX = new int[4][4][N];

    static {
        int power = 1;
        for (int i = 0; i < N; i++) {
            ROOTS[Integer.reverse(i) >>> 24] = power;
            power = reduce(1753L * power);
        }
        for (byte row = 0; row < 4; row++) {
            for (byte col = 0; col < 4; col++) {
                byte[] samples = shake(128, 2048, RHO, new byte[]{col, row});
                int count = 0;
                for (int i = 0; i + 2 < samples.length && count < N; i += 3) {
                    int v = (samples[i] & 255) | ((samples[i + 1] & 255) << 8) | ((samples[i + 2] & 127) << 16);
                    if (v < Q) MATRIX[row][col][count++] = v;
                }
                if (count != N) throw new IllegalStateException("Invalid shared matrix");
            }
        }
    }

    private StealthPqDerivation() {}

    private static byte[] shake(int strength, int size, byte[]... parts) {
        SHAKEDigest digest = new SHAKEDigest(strength);
        for (byte[] part : parts) digest.update(part, 0, part.length);
        byte[] out = new byte[size];
        digest.doFinal(out, 0, size);
        return out;
    }

    private static int reduce(long value) {
        int result = (int) (value % Q);
        return result < 0 ? result + Q : result;
    }

    private static void transform(int[] v, boolean inverse) {
        int root = inverse ? N : 0;
        for (int width = inverse ? 1 : N / 2; width > 0 && width < N; width = inverse ? width * 2 : width / 2) {
            for (int start = 0; start < N; start += 2 * width) {
                long factor = ROOTS[inverse ? --root : ++root];
                for (int i = start; i < start + width; i++) {
                    int x = v[i], y = v[i + width];
                    if (!inverse) y = reduce(factor * y);
                    v[i] = reduce(x + y);
                    v[i + width] = inverse ? reduce(factor * (y - x)) : reduce(x - y);
                }
            }
        }
        if (inverse) for (int i = 0; i < N; i++) v[i] = reduce(8347681L * v[i]);
    }

    private static int[][] expand(String label, byte[] seed) {
        byte[] expansion = shake(256, 64, PqDerivation.ascii(DOMAIN + label), seed);
        int[][] result = new int[8][N];
        try {
            for (byte j = 0; j < 8; j++) {
                byte[] samples = shake(256, 512, expansion, new byte[]{j, 0});
                int count = 0;
                for (byte b : samples) {
                    for (int shift = 0; shift <= 4; shift += 4) {
                        int nibble = (b >>> shift) & 15;
                        if (nibble < 15 && count < N) result[j][count++] = 1 - nibble % 3;
                    }
                }
                Arrays.fill(samples, (byte) 0);
                if (count != N) throw new IllegalStateException("Invalid StealthPQ expansion");
            }
            return result;
        } finally {
            Arrays.fill(expansion, (byte) 0);
        }
    }

    private static void clear(int[][] vector) {
        for (int[] row : vector) Arrays.fill(row, 0);
    }

    // Consumes the private vector, returning A*s1 + s2 in Core's coefficient order.
    private static int[][] product(int[][] secret) {
        int[][] result = new int[4][N];
        try {
            for (int j = 0; j < 4; j++) transform(secret[j], false);
            for (int row = 0; row < 4; row++) {
                int[] out = result[row];
                for (int col = 0; col < 4; col++) {
                    for (int i = 0; i < N; i++) {
                        out[i] = reduce(out[i] + (long) MATRIX[row][col][i] * secret[col][i]);
                    }
                }
                transform(out, true);
                for (int i = 0; i < N; i++) out[i] = reduce(out[i] + secret[row + 4][i]);
            }
            return result;
        } finally {
            clear(secret);
        }
    }

    private static void pack(ByteBuffer out, int[][] rows, int width) {
        long bits = 0;
        int count = 0;
        for (int[] row : rows) for (int v : row) {
            if (v < 0 || v >= (1 << width)) throw new IllegalArgumentException("Invalid coefficient");
            bits |= (long) v << count;
            count += width;
            while (count >= 8) {
                out.put((byte) bits);
                bits >>>= 8;
                count -= 8;
            }
        }
    }

    static byte[] master(byte[] seed) {
        ByteBuffer out = ByteBuffer.allocate(2944);
        pack(out, product(expand("master", seed)), 23);
        return out.array();
    }

    static byte[] child(byte[] packed, byte[] shared) {
        return child(packed, shared, null);
    }

    private static byte[] child(byte[] packed, byte[] shared, int[][] low) {
        if (packed.length != 2944 || shared.length != 32) throw new IllegalArgumentException();
        int[][] rows = product(expand("payment tweak", shared));
        long bits = 0;
        int count = 0, offset = 0;
        try {
            for (int row = 0; row < 4; row++) for (int i = 0; i < N; i++) {
                while (count < 23) {
                    bits |= (packed[offset++] & 255L) << count;
                    count += 8;
                }
                int v = (int) (bits & 0x7fffff);
                bits >>>= 23;
                count -= 23;
                if (v >= Q) throw new IllegalArgumentException("Invalid StealthPQ master");
                int t = reduce(v + rows[row][i]);
                int high = (t + 4095) >>> 13;
                rows[row][i] = high;
                if (low != null) low[row][i] = 4096 - (t - (high << 13));
            }
            ByteBuffer out = ByteBuffer.allocate(PqCrypto.PUBLIC_KEY_BYTES).put(RHO);
            pack(out, rows, 10);
            return out.array();
        } finally {
            clear(rows);
        }
    }

    static MLDSAPrivateKeyParameters signingKey(byte[] seed, byte[] master, byte[] shared) {
        int[][] base = expand("master", seed), tweak = expand("payment tweak", shared), low = new int[4][N];
        byte[] nonce = shake(256, 32, PqDerivation.ascii(DOMAIN + "child nonce"), seed, shared);
        ByteBuffer key = ByteBuffer.allocate(2560);
        try {
            byte[] pub = child(master, shared, low);
            for (int j = 0; j < 8; j++) for (int i = 0; i < N; i++) {
                base[j][i] = 2 - (base[j][i] + tweak[j][i]);
            }
            key.put(RHO).put(nonce).put(shake(256, 64, pub));
            pack(key, base, 3);
            pack(key, low, 13);
            MLDSAPrivateKeyParameters result = new MLDSAPrivateKeyParameters(MLDSAParameters.ml_dsa_44, key.array());
            if (!Arrays.equals(result.getPublicKey(), pub)) {
                result.destroy();
                throw new IllegalStateException("StealthPQ public key mismatch");
            }
            return result;
        } finally {
            clear(base);
            clear(tweak);
            clear(low);
            Arrays.fill(nonce, (byte) 0);
            Arrays.fill(key.array(), (byte) 0);
        }
    }
}
