package com.vergepay.core.pq;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

/** Canonical, bounded primitives for Verge's non-witness transaction encoding. */
public final class PqCodec {
    private PqCodec() {}

    public static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public static byte[] hash256(byte[] bytes) { return sha256(sha256(bytes)); }

    public static byte[] reverse(byte[] bytes) {
        byte[] copy = bytes.clone();
        for (int i = 0; i < copy.length / 2; i++) {
            byte swap = copy[i];
            copy[i] = copy[copy.length - 1 - i];
            copy[copy.length - 1 - i] = swap;
        }
        return copy;
    }

    public static String hex(byte[] bytes) {
        char[] result = new char[bytes.length * 2];
        char[] alphabet = "0123456789abcdef".toCharArray();
        for (int i = 0; i < bytes.length; i++) {
            result[i * 2] = alphabet[(bytes[i] & 255) >>> 4];
            result[i * 2 + 1] = alphabet[bytes[i] & 15];
        }
        return new String(result);
    }

    public static byte[] unhex(String value) {
        if (value == null || (value.length() & 1) != 0) throw new IllegalArgumentException("Invalid hex");
        byte[] result = new byte[value.length() / 2];
        for (int i = 0; i < result.length; i++) {
            int high = Character.digit(value.charAt(i * 2), 16);
            int low = Character.digit(value.charAt(i * 2 + 1), 16);
            if (high < 0 || low < 0) throw new IllegalArgumentException("Invalid hex");
            result[i] = (byte) ((high << 4) | low);
        }
        return result;
    }

    public static void bytes(ByteArrayOutputStream output, byte[] value) {
        output.write(value, 0, value.length);
    }

    public static void uint32(ByteArrayOutputStream output, long value) {
        if (value < 0 || value > 0xffffffffL) throw new IllegalArgumentException("Invalid uint32");
        bytes(output, ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt((int) value).array());
    }

    public static void int64(ByteArrayOutputStream output, long value) {
        bytes(output, ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array());
    }

    public static void compact(ByteArrayOutputStream output, long value) {
        if (value < 0) throw new IllegalArgumentException("Invalid CompactSize");
        if (value < 253) output.write((int) value);
        else if (value <= 0xffff) {
            output.write(253);
            output.write((int) value & 255);
            output.write((int) (value >>> 8));
        } else if (value <= 0xffffffffL) {
            output.write(254);
            uint32(output, value);
        } else {
            output.write(255);
            int64(output, value);
        }
    }

    public static void vector(ByteArrayOutputStream output, byte[] value) {
        compact(output, value.length);
        bytes(output, value);
    }

    public static final class Reader {
        private final ByteBuffer input;

        public Reader(byte[] bytes, int maximum) {
            if (bytes == null || bytes.length > maximum) throw new IllegalArgumentException("Oversized encoding");
            input = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        }

        private void need(int count) {
            if (count < 0 || count > input.remaining()) throw new IllegalArgumentException("Truncated encoding");
        }

        public int remaining() { return input.remaining(); }
        public int position() { return input.position(); }
        public int octet() { need(1); return input.get() & 255; }
        public long uint32() { need(4); return input.getInt() & 0xffffffffL; }
        public long int64() { need(8); return input.getLong(); }

        public int compact(int maximum) {
            int prefix = octet();
            long value;
            if (prefix < 253) value = prefix;
            else if (prefix == 253) {
                value = octet() | (octet() << 8);
                if (value < 253) throw new IllegalArgumentException("Noncanonical CompactSize");
            } else if (prefix == 254) {
                value = uint32();
                if (value <= 0xffff) throw new IllegalArgumentException("Noncanonical CompactSize");
            } else {
                value = int64();
                if (value < 0 || value <= 0xffffffffL) throw new IllegalArgumentException("Noncanonical CompactSize");
            }
            if (value > maximum) throw new IllegalArgumentException("Oversized CompactSize");
            return (int) value;
        }

        public byte[] bytes(int count) {
            need(count);
            byte[] result = new byte[count];
            input.get(result);
            return result;
        }

        public byte[] vector(int maximum) { return bytes(compact(maximum)); }

        public void end() {
            if (input.hasRemaining()) throw new IllegalArgumentException("Trailing encoding data");
        }
    }
}
