package com.vergepay.core.pq;

import java.io.ByteArrayOutputStream;
import java.io.Serializable;
import java.util.Arrays;
import java.util.Locale;

/** Core-compatible Bech32m payloads, not SegWit witness programs. */
public final class PqAddress implements Serializable {
    private static final String CHARSET = "qpzry9x8gf2tvdw0s3jn54khce6mua7l";
    private static final int[] GENERATORS = {0x3b6a57b2, 0x26508e6d, 0x1ea119fa, 0x3d4233dd, 0x2a1462b3};
    public final PqNetwork network;
    public final boolean multisig;
    private final byte[] id;

    public PqAddress(PqNetwork network, byte[] id, boolean multisig) {
        if (network == null || id == null || id.length != 32) throw new IllegalArgumentException("Invalid PQ address");
        int nonzero = 0;
        for (byte value : id) nonzero |= value;
        if (nonzero == 0) throw new IllegalArgumentException("Null PQ identifier");
        this.network = network;
        this.id = id.clone();
        this.multisig = multisig;
    }

    public byte[] id() { return id.clone(); }

    public byte[] script() {
        byte[] result = new byte[35];
        result[0] = (byte) (multisig ? 0x54 : 0x53);
        result[1] = 32;
        System.arraycopy(id, 0, result, 2, 32);
        result[34] = (byte) 0xb3;
        return result;
    }

    public String scriptHash() { return PqCodec.hex(PqCodec.reverse(PqCodec.sha256(script()))); }

    public static PqAddress fromScript(PqNetwork network, byte[] script) {
        if (script == null || script.length != 35 || (script[0] != 0x53 && script[0] != 0x54)
                || script[1] != 32 || (script[34] & 255) != 0xb3) {
            throw new IllegalArgumentException("Not a native PQ script");
        }
        return new PqAddress(network, Arrays.copyOfRange(script, 2, 34), script[0] == 0x54);
    }

    public static PqAddress decode(PqNetwork network, String address) {
        if (network == null || address == null || address.length() > 90) throw new IllegalArgumentException("Invalid PQ encoding");
        boolean lower = false, upper = false;
        for (int i = 0; i < address.length(); i++) {
            char character = address.charAt(i);
            if (character < 33 || character > 126) throw new IllegalArgumentException("Invalid PQ character");
            lower |= character >= 'a' && character <= 'z';
            upper |= character >= 'A' && character <= 'Z';
        }
        if (lower && upper) throw new IllegalArgumentException("Mixed PQ address case");
        String normalized = address.toLowerCase(Locale.US);
        int separator = normalized.lastIndexOf('1');
        if (separator < 1 || separator + 7 > normalized.length()) throw new IllegalArgumentException("Invalid PQ separator");
        String hrp = normalized.substring(0, separator);
        if (!hrp.equals(network.hrp) && !hrp.equals(network.previousHrp)) throw new IllegalArgumentException("Wrong PQ network");
        byte[] words = new byte[normalized.length() - separator - 1];
        for (int i = 0; i < words.length; i++) {
            int word = CHARSET.indexOf(normalized.charAt(separator + 1 + i));
            if (word < 0) throw new IllegalArgumentException("Invalid PQ character");
            words[i] = (byte) word;
        }
        if (checksum(hrp, words) != 0x2bc830a3) throw new IllegalArgumentException("Invalid PQ checksum");
        byte[] payload = convert(Arrays.copyOf(words, words.length - 6), 5, 8, false);
        if (payload.length == 32) return new PqAddress(network, payload, false);
        if (payload.length == 33 && payload[0] == 1) {
            return new PqAddress(network, Arrays.copyOfRange(payload, 1, 33), true);
        }
        throw new IllegalArgumentException("Invalid PQ payload");
    }

    @Override public String toString() {
        byte[] payload;
        if (multisig) {
            payload = new byte[33];
            payload[0] = 1;
            System.arraycopy(id, 0, payload, 1, id.length);
        } else payload = id;
        byte[] words = convert(payload, 8, 5, true);
        byte[] withChecksum = Arrays.copyOf(words, words.length + 6);
        int checksum = checksum(network.hrp, withChecksum) ^ 0x2bc830a3;
        for (int i = 0; i < 6; i++) withChecksum[words.length + i] = (byte) ((checksum >>> (5 * (5 - i))) & 31);
        StringBuilder encoded = new StringBuilder(network.hrp).append('1');
        for (byte word : withChecksum) encoded.append(CHARSET.charAt(word));
        return encoded.toString();
    }

    private static int checksum(String hrp, byte[] words) {
        int checksum = 1;
        for (int i = 0; i < hrp.length(); i++) checksum = polymod(checksum, hrp.charAt(i) >>> 5);
        checksum = polymod(checksum, 0);
        for (int i = 0; i < hrp.length(); i++) checksum = polymod(checksum, hrp.charAt(i) & 31);
        for (byte word : words) checksum = polymod(checksum, word & 255);
        return checksum;
    }

    private static int polymod(int checksum, int word) {
        int top = checksum >>> 25;
        checksum = ((checksum & 0x1ffffff) << 5) ^ word;
        for (int i = 0; i < 5; i++) if ((top & (1 << i)) != 0) checksum ^= GENERATORS[i];
        return checksum;
    }

    private static byte[] convert(byte[] input, int from, int to, boolean pad) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        int accumulator = 0, bits = 0;
        int mask = (1 << (from + to - 1)) - 1;
        for (byte value : input) {
            int word = value & 255;
            if ((word >>> from) != 0) throw new IllegalArgumentException("Invalid PQ word");
            accumulator = ((accumulator << from) | word) & mask;
            bits += from;
            while (bits >= to) {
                bits -= to;
                output.write((accumulator >>> bits) & ((1 << to) - 1));
            }
        }
        if (pad && bits != 0) output.write((accumulator << (to - bits)) & ((1 << to) - 1));
        else if (!pad && (bits >= from || ((accumulator << (to - bits)) & ((1 << to) - 1)) != 0)) {
            throw new IllegalArgumentException("Invalid PQ padding");
        }
        return output.toByteArray();
    }

    @Override public boolean equals(Object other) {
        if (!(other instanceof PqAddress)) return false;
        PqAddress address = (PqAddress) other;
        return network == address.network && multisig == address.multisig && Arrays.equals(id, address.id);
    }

    @Override public int hashCode() { return 31 * (31 * network.id + (multisig ? 1 : 0)) + Arrays.hashCode(id); }
}
