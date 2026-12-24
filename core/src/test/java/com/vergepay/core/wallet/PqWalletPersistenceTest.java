package com.vergepay.core.wallet;

import com.google.protobuf.ByteString;
import com.google.protobuf.UnknownFieldSet;
import com.vergepay.core.coins.VergeMain;
import com.vergepay.core.coins.VergeTest;
import com.vergepay.core.pq.PqAddress;
import com.vergepay.core.pq.PqCodec;
import com.vergepay.core.pq.PqKeyChain;
import com.vergepay.core.pq.PqNetwork;
import com.vergepay.core.pq.StealthPqClient;
import org.json.JSONArray;
import org.json.JSONObject;
import com.vergepay.core.protos.Protos;
import com.vergepay.core.wallet.families.bitcoin.BitAddress;
import com.vergepay.core.wallet.families.bitcoin.OutPointOutput;
import com.vergepay.core.wallet.families.bitcoin.TrimmedOutput;
import org.bitcoinj.core.Sha256Hash;
import org.bitcoinj.crypto.KeyCrypterScrypt;
import org.bitcoinj.store.UnreadableWalletException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.spongycastle.crypto.params.KeyParameter;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

public class PqWalletPersistenceTest {
    @TempDir Path directory;
    private String words() { return String.join(" ", java.util.Collections.nCopies(17, "abandon")) + " agent"; }

    @Test public void testnetDiscoveryResumesFromDiskAndSurvivesRefresh() throws Exception {
        Wallet wallet = new Wallet(words());
        WalletPocketHD account = (WalletPocketHD) wallet.createAccount(VergeTest.get(), null);
        Path file = directory.resolve("testnet-wallet");
        wallet.autosaveToFile(file.toFile(), 1, TimeUnit.SECONDS, null);
        try {
            wallet.enablePqAccount(account.getId(), null, "");
            byte[] header = new byte[112];
            header[1] = (byte) 0x80; // Verge proof-of-stake header
            StealthPqClient client = new StealthPqClient(PqNetwork.TEST, call -> {
                if (call.getMethod().equals("blockchain.block.header")) return PqCodec.hex(header);
                assertEquals("blockchain.verge.stealthpq.get", call.getMethod());
                JSONArray args = call.getParams();
                return new JSONObject().put("kind", "SPR").put("start", args.getInt(1)).put("end", args.getInt(2))
                        .put("block_hash", PqCodec.hex(PqCodec.reverse(PqCodec.hash256(header))))
                        .put("transactions", new JSONArray()).put("next", JSONObject.NULL);
            }, Runnable::run);
            client.discover(account.pqKeyChain(), 5500);
            wallet.savePqNow();
            WalletPocketHD loaded = (WalletPocketHD) Wallet.loadFromFile(file.toFile()).getAccount(account.getId());
            loaded.refresh();
            byte[] saved = loaded.pqKeyChain().serializeStealthCheckpoint();
            assertTrue(saved.length > 0);
            assertArrayEquals(account.pqKeyChain().serializeStealthCheckpoint(), saved);
        } finally { wallet.shutdownAutosaveAndWait(); }
    }

    @Test public void failedInitialSaveNeverExposesAnUnpersistedPqAccount() throws Exception {
        Wallet wallet = new Wallet(words());
        WalletPocketHD account = (WalletPocketHD) wallet.createAccount(VergeMain.get(), null);
        BitAddress legacy = account.getLegacyReceiveAddress();
        assertThrows(IllegalStateException.class, () -> wallet.enablePqAccount(account.getId(), null, ""));
        assertFalse(account.hasPqKeys());
        assertEquals(legacy, account.getReceiveAddress());
        assertTrue(wallet.getVersion() < 4);
    }

    @Test public void existingMnemonicPassphraseAndEncryptedPqStateSurviveDiskReload() throws Exception {
        Wallet wallet = new Wallet(Arrays.asList(words().split(" ")), "TREZOR");
        WalletPocketHD account = (WalletPocketHD) wallet.createAccount(VergeMain.get(), null);
        BitAddress legacy = account.getLegacyReceiveAddress();
        KeyCrypterScrypt crypter = new KeyCrypterScrypt();
        KeyParameter key = crypter.deriveKey("public test unlock password");
        wallet.encrypt(crypter, key);
        Path file = directory.resolve("pq-wallet");
        wallet.autosaveToFile(file.toFile(), 1, TimeUnit.SECONDS, null);
        try {
            assertThrows(IllegalArgumentException.class, () -> wallet.enablePqAccount(account.getId(), key, "wrong"));
            assertFalse(account.hasPqKeys());
            wallet.enablePqAccount(account.getId(), key, "TREZOR");
            assertEquals(4, wallet.getVersion());
            BitAddress pq = account.getCurrentPqReceiveAddress();
            assertTrue(pq.isPq());
            assertTrue(account.isAddressMine(pq));
            assertEquals(legacy, account.getLegacyReceiveAddress());
            TrimmedOutput output = new TrimmedOutput(VergeMain.get(), 100_000_000,
                    new Sha256Hash(new byte[32]), 0, pq.getOutputScript().getProgram());
            account.addUnspentOutput(new OutPointOutput(output, false));
            assertTrue(output.isMine(account));
            wallet.savePqNow();
            Wallet loaded = Wallet.loadFromFile(file.toFile());
            WalletPocketHD restored = (WalletPocketHD) loaded.getAccount(account.getId());
            assertTrue(restored.hasPqKeys());
            assertTrue(restored.isEncrypted());
            assertEquals(pq, restored.getCurrentPqReceiveAddress());
            assertEquals(legacy, restored.getReceiveAddress());
            assertEquals(legacy, restored.getLegacyReceiveAddress());
            assertTrue(restored.isAddressMine(pq));
            assertTrue(restored.getActiveAddresses().contains(pq));
            assertTrue(restored.unspentOutputs.values().iterator().next().getOutput().isMine(restored));
            assertThrows(IllegalStateException.class, () -> restored.checkPqUnlock(new KeyParameter(new byte[32])));
            restored.checkPqUnlock(key);
            restored.refresh();
            assertTrue(restored.hasPqKeys());
            assertEquals(pq, restored.getCurrentPqReceiveAddress());
        } finally { wallet.shutdownAutosaveAndWait(); }
    }

    @Test public void corruptedPqStateFailsClosedInsteadOfSilentlyRefreshingToLegacy() throws Exception {
        Wallet wallet = new Wallet(words());
        WalletPocketHD account = (WalletPocketHD) wallet.createAccount(VergeMain.get(), null);
        wallet.autosaveToFile(directory.resolve("source-wallet").toFile(), 1, TimeUnit.SECONDS, null);
        try {
            wallet.enablePqAccount(account.getId(), null, "");
            Protos.Wallet stored = WalletProtobufSerializer.toProtobuf(wallet);
            Protos.WalletPocket pocket = stored.getPockets(0);
            byte[] damaged = pocket.getUnknownFields().getField(1000).getLengthDelimitedList().get(0).toByteArray();
            damaged[100] ^= 1;
            Protos.Wallet broken = stored.toBuilder().setPockets(0, pocket.toBuilder().setUnknownFields(
                    UnknownFieldSet.newBuilder().addField(1000, UnknownFieldSet.Field.newBuilder()
                            .addLengthDelimited(ByteString.copyFrom(damaged)).build()).build())).build();
            assertThrows(UnreadableWalletException.class, () -> WalletProtobufSerializer.readWallet(broken));
            assertThrows(UnreadableWalletException.class, () -> WalletProtobufSerializer.readWallet(stored.toBuilder().setVersion(3).build()));
        } finally { wallet.shutdownAutosaveAndWait(); }
    }

    @Test public void unicodeRecoveryKeepsLegacyKeysAndUsesCanonicalPqSeed() throws Exception {
        Wallet wallet = new Wallet(Arrays.asList(words().split(" ")), "\u00e9");
        WalletPocketHD account = (WalletPocketHD) wallet.createAccount(VergeMain.get(), null);
        BitAddress legacy = account.getLegacyReceiveAddress();
        Path file = directory.resolve("unicode-wallet");
        wallet.autosaveToFile(file.toFile(), 1, TimeUnit.SECONDS, null);
        PqKeyChain expected = PqKeyChain.fromBip39(PqCodec.unhex(
                "9e5158fc4b43ffdb7eac227f3fef2e94508106fe08cb893d2b31bd8a4736692f"
                        + "529a847e01ec93ea9069bd5652252a70dc127b21402cf4b75302c27c8fabdab3"), PqNetwork.MAIN, 0);
        try {
            wallet.enablePqAccount(account.getId(), null, "\u00e9");
            assertEquals(expected.current(0), account.getCurrentPqReceiveAddress().getPqAddress());
            assertEquals(legacy, account.getLegacyReceiveAddress());
            WalletPocketHD loaded = (WalletPocketHD) Wallet.loadFromFile(file.toFile()).getAccount(account.getId());
            assertEquals(legacy, loaded.getLegacyReceiveAddress());
            assertEquals(account.getCurrentPqReceiveAddress(), loaded.getCurrentPqReceiveAddress());
        } finally {
            expected.destroy();
            wallet.closePqDiscovery();
            wallet.shutdownAutosaveAndWait();
        }
    }
}
