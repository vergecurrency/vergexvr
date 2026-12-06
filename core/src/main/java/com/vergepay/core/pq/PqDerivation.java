package com.vergepay.core.pq;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.List;
import org.bouncycastle.crypto.digests.SHA512Digest;
import org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator;
import org.bouncycastle.crypto.params.KeyParameter;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Versioned symmetric HD derivation, independent of the classical BIP32 tree. */
public final class PqDerivation {
    public static final String PROFILE = "verge-pq-hd-v1";
    public static final int GAP_LIMIT = 20;
    private static final byte[] RECOVERY = ascii("Verge/PQWallet/Recovery/v1");
    private static final byte[] ACCOUNT = ascii("Verge/PQWallet/Account/v1");
    private static final byte[] SIGNING = ascii("Verge/PQWallet/MLDSA44/v1");

    private PqDerivation() {}

    /** Canonical BIP39 input for PQ recovery, without altering historical legacy derivation. */
    public static byte[] bip39Seed(List<String> words, String passphrase) {
        if (words == null || passphrase == null || words.size() < 12 || words.size() > 24 || words.size() % 3 != 0) {
            throw new IllegalArgumentException("Invalid BIP39 recovery input");
        }
        StringBuilder sentence = new StringBuilder();
        for (String word : words) {
            if (word == null || word.isEmpty()) throw new IllegalArgumentException("Invalid BIP39 word");
            if (sentence.length() != 0) sentence.append(' ');
            sentence.append(word);
        }
        byte[] password = Normalizer.normalize(sentence, Normalizer.Form.NFKD).getBytes(StandardCharsets.UTF_8);
        byte[] salt = ("mnemonic" + Normalizer.normalize(passphrase, Normalizer.Form.NFKD)).getBytes(StandardCharsets.UTF_8);
        try {
            PKCS5S2ParametersGenerator generator = new PKCS5S2ParametersGenerator(new SHA512Digest());
            generator.init(password, salt, 2048);
            return ((KeyParameter) generator.generateDerivedParameters(512)).getKey();
        } finally {
            Arrays.fill(password, (byte) 0);
            Arrays.fill(salt, (byte) 0);
        }
    }

    public static byte[] accountSeed(byte[] bip39Seed, PqNetwork network, int account) {
        if (bip39Seed == null || bip39Seed.length != 64 || network == null || account < 0) {
            throw new IllegalArgumentException("Invalid BIP39 seed or PQ account");
        }
        byte[] master = hmac(RECOVERY, bip39Seed);
        byte[] info = ByteBuffer.allocate(ACCOUNT.length + 40)
                .put(ACCOUNT).putInt(network.id).put(network.genesisBytes()).putInt(account).array();
        try {
            return expand(master, info, 64);
        } finally {
            Arrays.fill(master, (byte) 0);
        }
    }

    public static byte[] keySeed(byte[] accountSeed, int branch, int index) {
        if (accountSeed == null || accountSeed.length != 64 || (branch != 0 && branch != 1) || index < 0) {
            throw new IllegalArgumentException("Invalid PQ key path");
        }
        byte[] signing = hmac(SIGNING, accountSeed);
        byte[] info = ByteBuffer.allocate(11).put(ascii("key")).putInt(branch).putInt(index).array();
        try {
            return expand(signing, info, 32);
        } finally {
            Arrays.fill(signing, (byte) 0);
        }
    }

    static byte[] hmac(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA512");
            mac.init(new SecretKeySpec(key, "HmacSHA512"));
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA512 is unavailable", e);
        }
    }

    private static byte[] expand(byte[] prk, byte[] info, int size) {
        if (size <= 0 || size > 64) throw new IllegalArgumentException("Invalid HKDF length");
        byte[] input = Arrays.copyOf(info, info.length + 1);
        input[input.length - 1] = 1;
        byte[] block = hmac(prk, input);
        try {
            return Arrays.copyOf(block, size);
        } finally {
            Arrays.fill(block, (byte) 0);
        }
    }

    static byte[] ascii(String value) {
        return value.getBytes(StandardCharsets.US_ASCII);
    }
}
