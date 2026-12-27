package com.vergepay.core.wallet;

import com.vergepay.core.coins.VergeMain;
import com.vergepay.core.coins.VergeTest;
import com.vergepay.core.pq.PqNetwork;
import com.vergepay.core.pq.PqTransaction;
import com.vergepay.core.pq.VergeTransaction;
import com.vergepay.core.wallet.families.bitcoin.BitAddress;
import com.vergepay.core.wallet.families.bitcoin.BitSendRequest;
import com.vergepay.core.wallet.families.bitcoin.OutPointOutput;
import com.vergepay.core.wallet.families.bitcoin.TrimmedOutput;
import org.bitcoinj.core.ECKey;
import org.bitcoinj.core.Sha256Hash;
import org.bitcoinj.core.TransactionInput;
import org.bitcoinj.crypto.DeterministicHierarchy;
import org.bitcoinj.crypto.DeterministicKey;
import org.bitcoinj.crypto.KeyCrypter;
import org.bitcoinj.crypto.KeyCrypterScrypt;
import org.bitcoinj.crypto.TransactionSignature;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.spongycastle.crypto.params.KeyParameter;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

public class PqMixedSigningTest {
    @TempDir Path directory;
    private static class LocalPocket extends WalletPocketHD {
        LocalPocket(DeterministicKey key) { super(key, VergeMain.get(), null, null); }
        @Override public boolean isPqServerReady() { return true; }
    }

    private LocalPocket fundedLegacyPocket(long value) throws Exception {
        Wallet wallet = new Wallet(String.join(" ", java.util.Collections.nCopies(17, "abandon")) + " agent");
        LocalPocket pocket = new LocalPocket(new DeterministicHierarchy(wallet.getMasterKey()).get(
                VergeMain.get().getBip44Path(0), false, true));
        wallet.addAccount(pocket);
        pocket.setLastBlockSeenHeight(9_759_120);
        pocket.addUnspentOutput(new OutPointOutput(new TrimmedOutput(VergeMain.get(), value,
                new Sha256Hash(new byte[32]), 0, pocket.getLegacyReceiveAddress().getOutputScript().getProgram()), false));
        return pocket;
    }

    @Test public void pqRequiresAnObservedActivationBlockEvenWithACompatibleServer() throws Exception {
        LocalPocket pocket = fundedLegacyPocket(1_000_000);
        for (int height : new int[]{-1, PqNetwork.MAIN.preparationHeight - 1,
                PqNetwork.MAIN.preparationHeight, PqNetwork.MAIN.activationHeight,
                PqNetwork.MAIN.preparationHeight - 1}) {
            pocket.setLastBlockSeenHeight(height);
            assertEquals(height >= PqNetwork.MAIN.preparationHeight, pocket.isPqAvailable());
            assertEquals(height >= PqNetwork.MAIN.preparationHeight, pocket.isStealthPqActivated());
            assertFalse(pocket.isStealthPqReady());
        }
    }

    @Test public void testnetRequiresItsOwnPqAndStealthHeightsAndServerSupport() throws Exception {
        Wallet wallet = new Wallet(String.join(" ", java.util.Collections.nCopies(17, "abandon")) + " agent");
        WalletPocketHD pocket = new WalletPocketHD(new DeterministicHierarchy(wallet.getMasterKey()).get(
                VergeTest.get().getBip44Path(0), false, true), VergeTest.get(), null, null);
        wallet.addAccount(pocket);
        pocket.setLastBlockSeenHeight(0);
        assertFalse(pocket.isPqActivated());
        pocket.setLastBlockSeenHeight(PqNetwork.TEST.preparationHeight);
        assertTrue(pocket.isPqActivated());
        assertFalse(pocket.isPqAvailable());
        pocket.setLastBlockSeenHeight(PqNetwork.TEST.activationHeight - 1);
        assertFalse(pocket.isStealthPqActivated());
        pocket.setLastBlockSeenHeight(PqNetwork.TEST.activationHeight);
        assertTrue(pocket.isStealthPqActivated());
        assertFalse(pocket.isStealthPqReady());
    }

    private BitAddress policyDestination() {
        byte[] id = new byte[32];
        java.util.Arrays.fill(id, (byte) 0x11);
        return BitAddress.fromPq(VergeMain.get(), new com.vergepay.core.pq.PqAddress(
                com.vergepay.core.pq.PqNetwork.MAIN, id, true));
    }

    @Test public void policyDestinationUsesCoreDustMinimumBeforeSigning() throws Exception {
        LocalPocket pocket = fundedLegacyPocket(1_000_000);
        assertThrows(org.bitcoinj.core.Wallet.DustySendRequested.class, () -> pocket.completeTransaction(
                BitSendRequest.to(policyDestination(), VergeMain.get().value(200_919))));
        BitSendRequest valid = BitSendRequest.to(policyDestination(), VergeMain.get().value(200_920));
        pocket.completeTransaction(valid);
        assertTrue(valid.isCompleted());
        assertTrue(valid.tx.getOutputs().stream().anyMatch(output -> output.getValue().value == 200_920
                && java.util.Arrays.equals(output.getScriptBytes(), policyDestination().getOutputScript().getProgram())));
    }

    @Test public void sweepCannotLeaveADustPolicyOutputAfterFees() throws Exception {
        LocalPocket pocket = fundedLegacyPocket(400_000);
        assertThrows(org.bitcoinj.core.Wallet.CouldNotAdjustDownwards.class,
                () -> pocket.completeTransaction(BitSendRequest.emptyWallet(policyDestination())));
        byte[] id = new byte[32];
        java.util.Arrays.fill(id, (byte) 0x22);
        BitAddress single = BitAddress.fromPq(VergeMain.get(), new com.vergepay.core.pq.PqAddress(
                com.vergepay.core.pq.PqNetwork.MAIN, id, false));
        BitSendRequest valid = BitSendRequest.emptyWallet(single);
        pocket.completeTransaction(valid);
        assertEquals(200_000, valid.tx.getOutputs().get(0).getValue().value);
    }

    @Test public void encryptedWalletSignsLegacyAndPqInputsWithCorrectFeesAndChangeOwnership() throws Exception {
        String words = String.join(" ", java.util.Collections.nCopies(17, "abandon")) + " agent";
        for (boolean post : new boolean[] {false, true}) {
            Wallet wallet = new Wallet(words);
            DeterministicKey root = new DeterministicHierarchy(wallet.getMasterKey()).get(
                    VergeMain.get().getBip44Path(0), false, true);
            LocalPocket pocket = new LocalPocket(root);
            wallet.addAccount(pocket);
            pocket.setLastBlockSeenHeight(post ? 9_780_000 : 9_779_998);
            KeyCrypter crypter = new KeyCrypterScrypt();
            KeyParameter key = crypter.deriveKey("public test unlock password");
            wallet.encrypt(crypter, key);
            wallet.autosaveToFile(directory.resolve(post ? "post-wallet" : "pre-wallet").toFile(),
                    1, TimeUnit.SECONDS, null);
            try {
                wallet.enablePqAccount(pocket.getId(), key, "");
                BitAddress legacy = pocket.getLegacyReceiveAddress();
                BitAddress pq = pocket.getCurrentPqReceiveAddress();
                for (int index = 0; index < 2; index++) {
                    BitAddress address = index == 0 ? legacy : pq;
                    pocket.addUnspentOutput(new OutPointOutput(new TrimmedOutput(VergeMain.get(),
                            20_000_000, new Sha256Hash(new byte[32]), index,
                            address.getOutputScript().getProgram()), false));
                }
                BitAddress recipient = BitAddress.from(VergeMain.get(), new ECKey());
                BitSendRequest request = BitSendRequest.to(recipient, VergeMain.get().value(30_000_000));
                request.aesKey = key;
                pocket.completeTransaction(request);
                VergeTransaction tx = (VergeTransaction) request.tx.getRawTransaction();
                assertEquals(post ? PqTransaction.POS_VERSION : 1, tx.getVersion());
                assertEquals(2, tx.getInputs().size());
                assertTrue(tx.getTime() > 0);
                int classical = 0, quantum = 0;
                for (int index = 0; index < tx.getInputs().size(); index++) {
                    TransactionInput input = tx.getInput(index);
                    byte[] script = input.getConnectedOutput().getScriptBytes();
                    if (script.length == 35) {
                        assertEquals(3757, input.getScriptBytes().length);
                        quantum++;
                    } else {
                        TransactionSignature signature = TransactionSignature.decodeFromBitcoin(
                                input.getScriptSig().getChunks().get(0).data, false);
                        assertEquals(post ? 0x41 : 1, signature.sighashFlags);
                        ECKey publicKey = ECKey.fromPublicOnly(input.getScriptSig().getChunks().get(1).data);
                        assertTrue(publicKey.verify(tx.hashForSignature(index, script, (byte) signature.sighashFlags), signature));
                        classical++;
                    }
                }
                assertEquals(1, classical);
                assertEquals(1, quantum);
                assertEquals(tx.toPqTransaction().txId(), tx.getHashAsString());
                long fee = tx.getFee().value;
                assertTrue(fee >= (tx.bitcoinSerialize().length * 200_000L + 999) / 1000);
                assertEquals(40_000_000L - 30_000_000L - fee,
                        request.tx.getValueReceived(pocket).value);
                assertTrue(tx.getOutputs().stream().anyMatch(output -> output.getScriptBytes().length == 35
                        && output.isMine(pocket)));
                pocket.addWalletTransaction(new com.vergepay.core.wallet.families.bitcoin.BitWalletTransaction(
                        WalletTransaction.Pool.PENDING, request.tx));
                wallet.savePqNow();
                Wallet restoredWallet = Wallet.loadFromFile(directory.resolve(post ? "post-wallet" : "pre-wallet").toFile());
                WalletPocketHD restoredPocket = (WalletPocketHD) restoredWallet.getAccount(pocket.getId());
                com.vergepay.core.wallet.families.bitcoin.BitTransaction restoredTx = restoredPocket.getTransaction(tx.getHash());
                assertArrayEquals(tx.bitcoinSerialize(), restoredTx.getRawTransaction().bitcoinSerialize());
                assertTrue(restoredTx.getOutputs().stream().anyMatch(output -> output.getScriptBytes().length == 35
                        && output.isMine(restoredPocket)));
            } finally { wallet.closePqDiscovery(); wallet.shutdownAutosaveAndWait(); }
        }
    }
}
