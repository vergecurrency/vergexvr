package com.vergepay.core.pq;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;

public class PqTransactionTest {
    private PqTransaction transaction(int version) {
        return new PqTransaction(version, 1800000000L, Arrays.asList(
                new PqTransaction.Input(new byte[32], 0, new byte[] {0x51}, 0xfffffffdL),
                new PqTransaction.Input(new byte[32], 1, new byte[] {0x52}, 0xfffffffcL)),
                Arrays.asList(new PqTransaction.Output(8000000, new byte[] {0x51}),
                        new PqTransaction.Output(9000000, new byte[] {0x52})), 42);
    }

    @Test public void powAndPosWireRoundTripsAreExact() {
        for (int version : new int[] {1, 2, 4, PqTransaction.POS_VERSION}) {
            PqTransaction transaction = transaction(version);
            byte[] raw = transaction.serialize();
            PqTransaction decoded = PqTransaction.parse(raw);
            assertArrayEquals(raw, decoded.serialize());
            assertEquals(transaction.txId(), decoded.txId());
            assertEquals(version, decoded.version);
            assertEquals(1800000000L, decoded.timestamp);
            assertEquals(42, decoded.lockTime);
            assertEquals(2, decoded.inputs.size());
            assertEquals(2, decoded.outputs.size());
            assertThrows(IllegalArgumentException.class, () -> PqTransaction.parse(Arrays.copyOf(raw, raw.length + 1)));
            for (int cut : new int[] {0, 1, 4, 7, 8, 11, 12, 20, raw.length - 1}) {
                assertThrows(IllegalArgumentException.class, () -> PqTransaction.parse(Arrays.copyOf(raw, cut)));
            }
        }
        byte[] raw = transaction(PqTransaction.POS_VERSION).serialize();
        raw[8] ^= 1;
        assertThrows(IllegalArgumentException.class, () -> PqTransaction.parse(raw));
    }

    @Test public void signatureDomainsAndAmountsAreBound() {
        byte[] script = {0x51};
        for (boolean postPos : new boolean[] {false, true}) {
            PqTransaction transaction = transaction(postPos ? PqTransaction.POS_VERSION : 1);
            byte[] hash = transaction.pqSignatureHash(0, script, 10000000, PqNetwork.REGTEST, 1500, postPos);
            assertFalse(Arrays.equals(hash, transaction.pqSignatureHash(0, script, 10000001,
                    PqNetwork.REGTEST, 1500, postPos)));
            assertFalse(Arrays.equals(hash, transaction.pqSignatureHash(0, script, 10000000,
                    PqNetwork.MAIN, 1500, postPos)));
            assertEquals(postPos, !Arrays.equals(hash, transaction.pqSignatureHash(0, script, 10000000,
                    PqNetwork.REGTEST, 1501, postPos)));
        }
        assertThrows(IllegalArgumentException.class, () -> transaction(1).signatureHash(
                0, script, 1, PqNetwork.REGTEST, 1500, true));
    }

    @Test public void separatorsInsidePushesAreNotDeleted() {
        PqTransaction transaction = transaction(1);
        assertArrayEquals(transaction.signatureHash(0, new byte[] {1, (byte) 0xab}, 1, PqNetwork.REGTEST, 1500, false),
                transaction.signatureHash(0, new byte[] {1, (byte) 0xab, (byte) 0xab}, 1, PqNetwork.REGTEST, 1500, false));
    }

    @Test public void singleAndAnyoneCanPayKeepLegacySemantics() {
        PqTransaction transaction = transaction(1);
        PqTransaction changed = new PqTransaction(1, transaction.timestamp, Arrays.asList(transaction.inputs.get(0),
                new PqTransaction.Input(new byte[32], 99, new byte[0], 0xffffffffL)), transaction.outputs, 42);
        byte[] script = {0x51};
        assertArrayEquals(transaction.signatureHash(0, script, 0x81, PqNetwork.REGTEST, 1500, false),
                changed.signatureHash(0, script, 0x81, PqNetwork.REGTEST, 1500, false));
        assertFalse(Arrays.equals(transaction.signatureHash(0, script, 1, PqNetwork.REGTEST, 1500, false),
                changed.signatureHash(0, script, 1, PqNetwork.REGTEST, 1500, false)));
        PqTransaction single = new PqTransaction(1, transaction.timestamp, transaction.inputs,
                Collections.singletonList(transaction.outputs.get(0)), 42);
        byte[] one = new byte[32];
        one[0] = 1;
        assertArrayEquals(one, single.signatureHash(1, script, 3, PqNetwork.REGTEST, 1500, false));
    }
}
