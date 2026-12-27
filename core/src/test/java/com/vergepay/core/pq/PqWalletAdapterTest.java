package com.vergepay.core.pq;

import com.vergepay.core.coins.BitcoinMain;
import com.vergepay.core.coins.VergeMain;
import com.vergepay.core.exceptions.AddressMalformedException;
import com.vergepay.core.wallet.families.bitcoin.BitAddress;
import com.vergepay.core.wallet.families.bitcoin.BitSendRequest;
import com.vergepay.core.wallet.families.bitcoin.BitTransaction;
import org.bitcoinj.core.ECKey;
import org.bitcoinj.core.Sha256Hash;
import org.bitcoinj.script.Script;
import org.junit.jupiter.api.Test;
import java.util.Collections;
import static org.junit.jupiter.api.Assertions.*;

public class PqWalletAdapterTest {
    @Test public void nativeAddressRetainsFullIdentifierAndNeverCoercesToLegacy() throws Exception {
        byte[] id = new byte[32];
        id[31] = 1;
        BitAddress address = BitAddress.fromPq(VergeMain.get(), new PqAddress(PqNetwork.MAIN, id, false));
        assertEquals(address, BitAddress.from(VergeMain.get(), address.toString().toUpperCase(java.util.Locale.US)));
        assertEquals(address, BitAddress.from(VergeMain.get(), address.getOutputScript()));
        assertThrows(IllegalStateException.class, address::getHash160);
        assertThrows(AddressMalformedException.class, () -> BitAddress.from(BitcoinMain.get(), address.toString()));
        id[30] = 1;
        assertNotEquals(address, BitAddress.fromPq(VergeMain.get(), new PqAddress(PqNetwork.MAIN, id, false)));
        BitSendRequest request = BitSendRequest.to(address, VergeMain.get().value(1_000_000));
        assertArrayEquals(address.getOutputScript().getProgram(), request.tx.getRawTransaction().getOutput(0).getScriptBytes());
    }

    @Test public void walletAdapterPreservesCoreWireBytesAndIdsAcrossFork() {
        for (int version : new int[] {1, PqTransaction.POS_VERSION}) {
            PqTransaction transaction = new PqTransaction(version, 1800000000L,
                    Collections.singletonList(new PqTransaction.Input(new byte[32], 0,
                            new byte[] {0x51}, 0xfffffffdL)),
                    Collections.singletonList(new PqTransaction.Output(1_000_000, new byte[] {0x51})), 42);
            BitTransaction wrapped = new BitTransaction(VergeMain.get(), transaction.serialize());
            assertArrayEquals(transaction.serialize(), wrapped.getRawTransaction().bitcoinSerialize());
            assertEquals(transaction.txId(), wrapped.getRawTransaction().getHashAsString());
            assertEquals(0xfffffffdL, wrapped.getRawTransaction().getInput(0).getSequenceNumber());
        }
    }

    @Test public void classicalSigningIncludesPostForkFlagAndDomain() {
        VergeTransaction transaction = new VergeTransaction(VergeMain.get());
        transaction.setVersion(PqTransaction.POS_VERSION);
        transaction.setTime(1800000000L);
        transaction.addInput(Sha256Hash.ZERO_HASH, 0, new Script(new byte[0]));
        transaction.addOutput(org.bitcoinj.core.Coin.valueOf(1_000_000), new Script(new byte[] {0x51}));
        ECKey key = new ECKey();
        org.bitcoinj.crypto.TransactionSignature signature = transaction.calculateSignature(0, key,
                new byte[] {0x51}, org.bitcoinj.core.Transaction.SigHash.ALL, false);
        assertEquals(0x41, signature.sighashFlags);
        assertTrue(key.verify(transaction.hashForSignature(0, new byte[] {0x51}, (byte) 0x41), signature));
    }
}
