package com.vergepay.core.pq;

import org.junit.jupiter.api.Test;
import java.util.Arrays;
import java.util.Collections;
import static org.junit.jupiter.api.Assertions.*;

public class StealthPqProfileTest {
    @Test public void matchesVergeSdkChildKey() {
        byte[] secret = new byte[32];
        Arrays.fill(secret, (byte) 9);
        // Verge SDK childPublicKey, current testnet domains, zero packed vector.
        assertEquals("64ff2886a1fd40b82fb35e435acc5d333076e4dc8a879e0a513e8c6ea664e548",
                PqCodec.hex(PqCodec.sha256(StealthPqDerivation.forNetwork(PqNetwork.TEST)
                        .child(new byte[2944], secret))));
    }

    @Test public void recoverAndSpend() throws Exception {
        byte[] root = new byte[64];
        try (StealthPqProfile a = new StealthPqProfile(PqNetwork.TEST, root);
             StealthPqProfile b = new StealthPqProfile(PqNetwork.TEST, root)) {
            assertArrayEquals(a.registration(), b.registration());
            PqTransaction tx = new PqTransaction(1, 0, Collections.emptyList(),
                    Collections.singletonList(new PqTransaction.Output(0, a.registration())), 0);
            String code = a.checkedCode(5500, tx);
            assertEquals(code, b.checkedCode(5500, tx));
            try (StealthPqRecipient recipient = StealthPqRecipient.decode(PqNetwork.TEST, code)) {
                StealthPqRecipient.Profile profile = recipient.match(tx);
                StealthPqProfile.Payment payment = StealthPqProfile.payment(profile);
                assertFalse(Arrays.equals(payment.destination.id(), StealthPqProfile.payment(profile).destination.id()));
                byte[] ciphertext = StealthPqFrame.SPQ.payload(payment.notice());
                assertArrayEquals(payment.destination.id(), PqCrypto.keyId(b.publicKey(ciphertext)));
                assertTrue(b.sign(ciphertext, payment.destination.id(), new byte[32], true).length > 3700);
                ciphertext[0] ^= 1;
                assertFalse(Arrays.equals(payment.destination.id(), PqCrypto.keyId(b.publicKey(ciphertext))));
            }
        }
    }

    @Test public void encryptedAccountFindsOnlyMatchingOutputsAndSignsAfterReload() throws Exception {
        byte[] seed = new byte[64], unlock = new byte[32];
        Arrays.fill(unlock, (byte) 42);
        PqKeyChain chain = PqKeyChain.fromBip39(seed, PqNetwork.TEST, 0);
        chain.encrypt(unlock);
        assertThrows(RuntimeException.class, () -> chain.openStealth(new byte[32]));
        assertThrows(IllegalStateException.class,
                () -> PqKeyChain.fromBip39(seed, PqNetwork.REGTEST, 0).openStealth(null));
        try (StealthPqProfile profile = chain.openStealth(unlock)) {
            PqTransaction tx = new PqTransaction(1, 0, Collections.emptyList(),
                    Collections.singletonList(new PqTransaction.Output(0, profile.registration())), 0);
            String code = profile.checkedCode(5500, tx);
            assertThrows(IllegalArgumentException.class, () -> StealthPqRecipient.decode(PqNetwork.MAIN, code));
            try (StealthPqRecipient recipient = StealthPqRecipient.decode(PqNetwork.TEST, code)) {
                StealthPqProfile.Payment payment = StealthPqProfile.payment(recipient.match(tx));
                PqTransaction.Output notice = new PqTransaction.Output(0, payment.notice());
                PqTransaction.Output paid = new PqTransaction.Output(5_000_000, payment.destination.script());
                PqTransaction.Input input = new PqTransaction.Input(new byte[32], 0, new byte[0], 0xffffffffL);
                PqTransaction other = new PqTransaction(PqTransaction.POS_VERSION, 1, Collections.singletonList(input),
                        Arrays.asList(notice, new PqTransaction.Output(1, chain.current(0).script())), 0);
                assertEquals(0, chain.discoverStealth(profile, other));
                PqTransaction received = new PqTransaction(PqTransaction.POS_VERSION, 1, Collections.singletonList(input),
                        Arrays.asList(notice, paid), 0);
                assertEquals(1, chain.discoverStealth(profile, received));
                assertEquals(0, chain.discoverStealth(profile, received));
                PqKeyChain restored = PqKeyChain.parse(chain.serialize(), PqNetwork.TEST, 0);
                assertFalse(restored.owns(payment.destination));
                restored.restoreNotices(chain.serializeNotices());
                assertTrue(restored.owns(payment.destination));
                assertTrue(restored.addresses().contains(payment.destination));
                assertFalse(restored.markUsed(payment.destination));
                PqTransaction spend = new PqTransaction(PqTransaction.POS_VERSION, 2,
                        Collections.singletonList(new PqTransaction.Input(PqCodec.hash256(received.serialize()),
                                1, new byte[0], 0xffffffffL)),
                        Collections.singletonList(new PqTransaction.Output(4_000_000, chain.current(0).script())), 0);
                assertEquals(3757, restored.signInput(spend, 0, paid.script(), paid.amount, unlock, true).length);
            }
        }
    }
}
