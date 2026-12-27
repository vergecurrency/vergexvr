package com.vergepay.core.pq;

import org.bitcoinj.crypto.MnemonicCode;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class PqPrimitivesTest {
    @Test public void sharedMnemonicAndHkdfVectors() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (InputStream stream = getClass().getResourceAsStream("/pq/recovery-v1.json")) {
            assertNotNull(stream);
            byte[] chunk = new byte[4096];
            int count;
            while ((count = stream.read(chunk)) != -1) bytes.write(chunk, 0, count);
        }
        JSONObject fixture = new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
        List<String> words = Arrays.asList(fixture.getString("mnemonic").split(" "));
        assertEquals(18, words.size());
        MnemonicCode.INSTANCE.check(words);
        byte[] seed = PqDerivation.bip39Seed(words, fixture.getString("passphrase"));
        assertEquals(fixture.getString("bip39_seed"), PqCodec.hex(seed));
        assertEquals(fixture.getString("profile"), PqDerivation.PROFILE);
        JSONArray vectors = fixture.getJSONArray("vectors");
        for (int i = 0; i < vectors.length(); i++) {
            JSONObject vector = vectors.getJSONObject(i);
            PqNetwork network = PqNetwork.values()[vector.getInt("network_id") - 1];
            byte[] account = PqDerivation.accountSeed(seed, network, vector.getInt("account"));
            assertEquals(vector.getString("account_seed"), PqCodec.hex(account));
            assertEquals(vector.getString("key_seed"), PqCodec.hex(PqDerivation.keySeed(
                    account, vector.getInt("branch"), vector.getInt("index"))));
        }
    }

    @Test public void derivationRejectsInvalidPaths() {
        assertThrows(IllegalArgumentException.class, () -> PqDerivation.accountSeed(new byte[32], PqNetwork.MAIN, 0));
        assertThrows(IllegalArgumentException.class, () -> PqDerivation.accountSeed(new byte[64], PqNetwork.MAIN, -1));
        assertThrows(IllegalArgumentException.class, () -> PqDerivation.keySeed(new byte[64], 2, 0));
        assertThrows(IllegalArgumentException.class, () -> PqDerivation.keySeed(new byte[64], 0, -1));
    }

    @Test public void unicodePassphrasesUseCanonicalBip39Normalization() {
        List<String> words = Arrays.asList((String.join(" ", java.util.Collections.nCopies(17, "abandon")) + " agent").split(" "));
        byte[] expected = PqCodec.unhex("9e5158fc4b43ffdb7eac227f3fef2e94508106fe08cb893d2b31bd8a4736692f"
                + "529a847e01ec93ea9069bd5652252a70dc127b21402cf4b75302c27c8fabdab3");
        assertArrayEquals(expected, PqDerivation.bip39Seed(words, "\u00e9"));
        assertArrayEquals(expected, PqDerivation.bip39Seed(words, "e\u0301"));
        assertFalse(Arrays.equals(expected, MnemonicCode.toSeed(words, "\u00e9")));
        assertThrows(IllegalArgumentException.class, () -> PqDerivation.bip39Seed(words, null));
        assertThrows(IllegalArgumentException.class, () -> PqDerivation.bip39Seed(words.subList(0, 1), ""));
    }

    @Test public void nativeAddressVectorsMatchCoreAndElectrumX() {
        byte[] id = new byte[32];
        Arrays.fill(id, (byte) 0x11);
        String[][] addresses = {
            {"vergeqx1zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zygsm2pymu",
             "vergeqx1qyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3z2ccgnh"},
            {"vergeqxtest1zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zygs5a4haw",
             "vergeqxtest1qyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zzpcj70"},
            {"vergeqxreg1zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zygss3ex58",
             "vergeqxreg1qyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zp8tac4"},
        };
        for (PqNetwork network : PqNetwork.values()) {
            for (int policy = 0; policy < 2; policy++) {
                PqAddress address = new PqAddress(network, id, policy == 1);
                assertEquals(addresses[network.id - 1][policy], address.toString());
                assertEquals(address, PqAddress.decode(network, address.toString()));
                assertEquals(address, PqAddress.decode(network, address.toString().toUpperCase(java.util.Locale.US)));
                assertEquals(address, PqAddress.fromScript(network, address.script()));
                assertEquals(35, address.script().length);
                for (PqNetwork other : PqNetwork.values()) {
                    if (other != network) assertThrows(IllegalArgumentException.class,
                            () -> PqAddress.decode(other, address.toString()));
                }
                String text = address.toString();
                assertThrows(IllegalArgumentException.class, () -> PqAddress.decode(network, "V" + text.substring(1)));
                assertThrows(IllegalArgumentException.class, () -> PqAddress.decode(network, text.substring(0, text.length() - 1)));
            }
        }
        assertThrows(IllegalArgumentException.class, () -> new PqAddress(PqNetwork.MAIN, new byte[32], false));
    }

    @Test public void mldsaSignaturesAndChunkedProofs() {
        byte[] seed = PqCodec.unhex("7aec92b0534e2e6e8afa0d81fd01bee490c01eca12184ac8bc973a1ea7ba5553");
        byte[] originalSeed = seed.clone();
        byte[] publicKey = PqCrypto.publicKey(seed);
        assertEquals(1312, publicKey.length);
        assertArrayEquals(publicKey, PqCrypto.publicKey(seed));
        byte[] digest = PqCodec.sha256("public test message".getBytes(StandardCharsets.US_ASCII));
        byte[] signature = PqCrypto.signHash(seed, digest);
        assertArrayEquals(originalSeed, seed);
        assertEquals(2420, signature.length);
        assertTrue(PqCrypto.verifyHash(publicKey, digest, signature));
        byte[] changed = digest.clone();
        changed[0] ^= 1;
        assertFalse(PqCrypto.verifyHash(publicKey, changed, signature));
        assertFalse(PqCrypto.verifyHash(publicKey, digest, Arrays.copyOf(signature, signature.length + 1)));
        for (int hashType : new int[] {1, 0x41}) {
            byte[] script = PqCrypto.scriptSig(signature, publicKey, hashType);
            assertEquals(3757, script.length);
            PqCodec.Reader reader = new PqCodec.Reader(script, 3800);
            for (byte[] value : new byte[][] {Arrays.copyOf(signature, signature.length + 1), publicKey}) {
                if (value.length == 2421) value[2420] = (byte) hashType;
                for (int offset = 0; offset < value.length; offset += 520) {
                    int count = Math.min(520, value.length - offset);
                    assertEquals(0x4d, reader.octet());
                    assertEquals(count, reader.octet() | (reader.octet() << 8));
                    assertArrayEquals(Arrays.copyOfRange(value, offset, offset + count), reader.bytes(count));
                }
            }
            reader.end();
        }
    }

    @Test public void compactSizeAndTruncationAreBounded() {
        for (int count : new int[] {0, 1, 252, 253, 65535, 65536, Integer.MAX_VALUE}) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            PqCodec.compact(output, count);
            PqCodec.Reader reader = new PqCodec.Reader(output.toByteArray(), 9);
            assertEquals(count, reader.compact(Integer.MAX_VALUE));
            reader.end();
        }
        assertThrows(IllegalArgumentException.class, () -> new PqCodec.Reader(new byte[] {(byte) 253, 1, 0}, 9).compact(100));
        assertThrows(IllegalArgumentException.class, () -> new PqCodec.Reader(new byte[] {(byte) 254, 1}, 9).compact(100));
        assertThrows(IllegalArgumentException.class, () -> new PqCodec.Reader(new byte[] {100}, 9).compact(99));
    }
}
