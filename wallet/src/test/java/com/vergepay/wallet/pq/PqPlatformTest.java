package com.vergepay.wallet.pq;

import com.vergepay.core.pq.PqAddress;
import com.vergepay.core.pq.PqCodec;
import com.vergepay.core.pq.PqCrypto;
import com.vergepay.core.pq.PqDerivation;
import com.vergepay.core.pq.PqKeyChain;
import com.vergepay.core.pq.PqNetwork;
import com.vergepay.core.pq.PqTransaction;
import com.vergepay.core.coins.VergeMain;
import com.vergepay.core.wallet.families.bitcoin.BitAddress;
import android.os.Bundle;
import android.os.Parcel;
import java.util.Arrays;
import java.util.Collections;
import org.junit.Test;
import static org.junit.Assert.*;

/** Runs against Android's runtime/providers, not a desktop JVM or a live wallet. */
public class PqPlatformTest {
    @Test public void androidMldsaAndEncryptedRecoveryMatchTheSharedProfile() {
        byte[] seed = PqCodec.unhex("7aec92b0534e2e6e8afa0d81fd01bee490c01eca12184ac8bc973a1ea7ba5553");
        byte[] original = seed.clone();
        byte[] publicKey = PqCrypto.publicKey(seed);
        byte[] message = new byte[32];
        byte[] signature = PqCrypto.signHash(seed, message);
        assertEquals(1312, publicKey.length);
        assertEquals(2420, signature.length);
        assertTrue(PqCrypto.verifyHash(publicKey, message, signature));
        assertArrayEquals(original, seed);
        message[0] = 1;
        assertFalse(PqCrypto.verifyHash(publicKey, message, signature));
        byte[] key = new byte[32];
        key[0] = 42;
        PqKeyChain chain = PqKeyChain.fromBip39(new byte[64], PqNetwork.MAIN, 0);
        PqKeyChain restored = null;
        try {
            PqAddress address = chain.issue(0, null);
            chain.encrypt(key);
            restored = PqKeyChain.parse(chain.serialize(), PqNetwork.MAIN, 0);
            assertTrue(restored.isEncrypted());
            assertEquals(address, restored.validatedCurrent(0, key));
            for (boolean post : new boolean[] {false, true}) {
                PqTransaction transaction = new PqTransaction(post ? PqTransaction.POS_VERSION : 1,
                        1800000000, Collections.singletonList(new PqTransaction.Input(new byte[32], 0,
                        new byte[0], 0xffffffffL)),
                        Collections.singletonList(new PqTransaction.Output(99_000_000, address.script())), 0);
                assertEquals(3757, restored.signInput(transaction, 0, address.script(), 100_000_000, key, post).length);
                assertArrayEquals(transaction.serialize(), PqTransaction.parse(transaction.serialize()).serialize());
            }
            try { restored.validateUnlock(new byte[32]); fail("Wrong unlock key accepted"); }
            catch (IllegalStateException expected) { }
        } finally {
            chain.destroy();
            if (restored != null) restored.destroy();
            Arrays.fill(seed, (byte) 0);
            Arrays.fill(key, (byte) 0);
        }
    }

    @Test public void androidNormalizesUnicodeRecoveryPassphrases() {
        String sentence = "abandon abandon abandon abandon abandon abandon abandon abandon abandon "
                + "abandon abandon abandon abandon abandon abandon abandon abandon agent";
        byte[] seed = PqDerivation.bip39Seed(Arrays.asList(sentence.split(" ")), "\u00e9");
        assertEquals("9e5158fc4b43ffdb7eac227f3fef2e94508106fe08cb893d2b31bd8a4736692f"
                + "529a847e01ec93ea9069bd5652252a70dc127b21402cf4b75302c27c8fabdab3", PqCodec.hex(seed));
        assertArrayEquals(seed, PqDerivation.bip39Seed(Arrays.asList(sentence.split(" ")), "e\u0301"));
    }

    @Test public void pqAddressSurvivesAndroidNavigationSerialization() {
        byte[] id = new byte[32];
        Arrays.fill(id, (byte) 0x11);
        BitAddress address = BitAddress.fromPq(VergeMain.get(), new PqAddress(PqNetwork.MAIN, id, false));
        Bundle original = new Bundle();
        original.putSerializable("address", address);
        Parcel parcel = Parcel.obtain();
        try {
            parcel.writeBundle(original);
            parcel.setDataPosition(0);
            Bundle restored = parcel.readBundle(BitAddress.class.getClassLoader());
            assertNotNull(restored);
            BitAddress copy = (BitAddress) restored.getSerializable("address");
            assertEquals(address, copy);
            assertArrayEquals(address.getOutputScript().getProgram(), copy.getOutputScript().getProgram());
        } finally { parcel.recycle(); }
    }
}
