package com.vergepay.core.pq;

import org.junit.jupiter.api.Test;
import java.util.Arrays;
import java.util.Collections;
import static org.junit.jupiter.api.Assertions.*;

public class PqKeyChainTest {
    private byte[] seed() { return new byte[64]; }
    private byte[] passwordKey() { byte[] key = new byte[32]; key[0] = 42; return key; }

    @Test public void recoveryExtendsUntilAnUnusedGapAndSecretSessionIsNotPersisted() {
        PqKeyChain source = PqKeyChain.fromBip39(seed(), PqNetwork.MAIN, 0);
        PqAddress deep = null;
        for (int i = 0; i < 65; i++) {
            deep = source.issue(0, null);
            source.markUsed(deep);
        }
        PqKeyChain restored = PqKeyChain.fromBip39(seed(), PqNetwork.MAIN, 0);
        restored.encrypt(passwordKey());
        byte[] stored = restored.serialize();
        restored.openDiscovery(passwordKey(), 300_000);
        assertArrayEquals(stored, restored.serialize());
        java.util.List<PqAddress> history = source.issuedAddresses();
        java.util.Collections.reverse(history);
        for (PqAddress address : history) {
            assertTrue(restored.owns(address));
            restored.markUsed(address);
        }
        assertTrue(restored.owns(deep));
        assertEquals(source.current(0), restored.current(0));
        PqKeyChain lockedCopy = PqKeyChain.parse(restored.serialize(), PqNetwork.MAIN, 0);
        restored.closeDiscovery();
        assertThrows(IllegalStateException.class, () -> lockedCopy.extendLookahead(null));
    }

    @Test public void deterministicRestoreAndGapLimitKeepLegacyTreeIndependent() {
        PqKeyChain first = PqKeyChain.fromBip39(seed(), PqNetwork.MAIN, 0);
        PqKeyChain restored = PqKeyChain.fromBip39(seed(), PqNetwork.MAIN, 0);
        assertEquals(first.addresses(), restored.addresses());
        assertNotEquals(first.current(0), PqKeyChain.fromBip39(seed(), PqNetwork.TEST, 0).current(0));
        PqAddress last = null;
        for (int i = 0; i < 20; i++) last = first.issue(0, null);
        assertThrows(IllegalStateException.class, () -> first.issue(0, null));
        first.markUsed(last);
        assertTrue(first.owns(first.issue(0, null)));
        assertEquals(21, first.issuedAddresses().size());
    }

    @Test public void authenticatedEncryptionAndMetadataRoundTrip() {
        PqKeyChain chain = PqKeyChain.fromBip39(seed(), PqNetwork.MAIN, 0);
        PqAddress first = chain.issue(0, null);
        byte[] clear = chain.serialize();
        chain.encrypt(passwordKey());
        byte[] stored = chain.serialize();
        assertFalse(Arrays.equals(clear, stored));
        PqKeyChain parsed = PqKeyChain.parse(stored, PqNetwork.MAIN, 0);
        assertTrue(parsed.isEncrypted());
        assertEquals(first, parsed.current(0));
        assertThrows(IllegalStateException.class, () -> parsed.issue(0, null));
        assertThrows(IllegalStateException.class, () -> parsed.decrypt(new byte[32]));
        assertArrayEquals(stored, parsed.serialize());
        parsed.validateUnlock(passwordKey());
        assertEquals(chain.issue(0, passwordKey()), parsed.issue(0, passwordKey()));
        parsed.decrypt(passwordKey());
        assertFalse(parsed.isEncrypted());
        assertTrue(parsed.owns(first));
        assertThrows(IllegalArgumentException.class, () -> PqKeyChain.parse(stored, PqNetwork.TEST, 0));
        assertThrows(IllegalArgumentException.class, () -> PqKeyChain.parse(stored, PqNetwork.MAIN, 1));
        stored[100] ^= 1;
        assertThrows(IllegalArgumentException.class, () -> PqKeyChain.parse(stored, PqNetwork.MAIN, 0));
    }

    @Test public void lockedDiscoveryAndEncryptedSigningDoNotRequireKeepingPrivateKeysInCache() {
        PqKeyChain chain = PqKeyChain.fromBip39(seed(), PqNetwork.MAIN, 0);
        PqAddress address = chain.issue(0, null);
        chain.encrypt(passwordKey());
        assertTrue(chain.markUsed(address));
        assertFalse(chain.markUsed(address));
        assertNotEquals(address, chain.current(0));
        for (boolean post : new boolean[] {false, true}) {
            PqTransaction transaction = new PqTransaction(post ? PqTransaction.POS_VERSION : 1,
                    1800000000, Collections.singletonList(new PqTransaction.Input(new byte[32], 0,
                    new byte[0], 0xffffffffL)),
                    Collections.singletonList(new PqTransaction.Output(99_000_000, address.script())), 0);
            assertEquals(3757, chain.signInput(transaction, 0, address.script(), 100_000_000,
                    passwordKey(), post).length);
            assertThrows(IllegalStateException.class, () -> chain.signInput(transaction, 0,
                    address.script(), 100_000_000, null, post));
        }
    }
}
