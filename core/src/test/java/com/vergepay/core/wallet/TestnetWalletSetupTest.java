package com.vergepay.core.wallet;

import com.vergepay.core.coins.VergeMain;
import com.vergepay.core.coins.VergeTest;
import org.bitcoinj.crypto.KeyCrypterScrypt;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static com.vergepay.core.wallet.TestnetWalletSetup.Result.*;
import static org.junit.jupiter.api.Assertions.*;

class TestnetWalletSetupTest {
    @TempDir Path directory;
    private final List<String> words = java.util.Arrays.asList(
            (String.join(" ", Collections.nCopies(17, "abandon")) + " agent").split(" "));
    private File mainnet() { return directory.resolve("wallet").toFile(); }
    private File testnet() { return directory.resolve("wallet-testnet").toFile(); }

    private Wallet createSource(String password, String phrase) throws Exception {
        Wallet source = new Wallet(words, phrase);
        source.createAccount(VergeMain.get(), null);
        if (password != null) {
            KeyCrypterScrypt crypter = new KeyCrypterScrypt();
            source.encrypt(crypter, crypter.deriveKey(password));
        }
        source.saveToFile(directory.resolve("source.tmp").toFile(), mainnet());
        return source;
    }

    private TestnetWalletSetup.Result setup(String password, String phrase) {
        return TestnetWalletSetup.createIfMissing(mainnet(), testnet(),
                password == null ? null : password.toCharArray(), phrase.toCharArray());
    }

    @Test void matchesAnIndependentTestnetRestoreAndPreservesBothFilesOnRepeat() throws Exception {
        Wallet source = createSource(null, "");
        byte[] before = Files.readAllBytes(mainnet().toPath());
        assertEquals(READY, setup(null, ""));
        Wallet loaded = Wallet.loadFromFile(testnet());
        assertEquals(1, loaded.getAllAccounts().size());
        WalletPocketHD actual = (WalletPocketHD) loaded.getAccounts(VergeTest.get()).get(0);
        assertFalse(loaded.isEncrypted());
        assertEquals(words, loaded.getSeed().getMnemonicCode());
        assertNotEquals(((WalletPocketHD) source.getAccounts(VergeMain.get()).get(0))
                .getLegacyReceiveAddress(), actual.getLegacyReceiveAddress());
        Wallet restore = new Wallet(words, "");
        WalletPocketHD expected = (WalletPocketHD) restore.createAccount(VergeTest.get(), null);
        restore.autosaveToFile(directory.resolve("restore").toFile(), 1, TimeUnit.SECONDS, null);
        try {
            restore.enablePqAccount(expected.getId(), null, "");
            assertEquals(expected.getLegacyReceiveAddress(), actual.getLegacyReceiveAddress());
            assertEquals(expected.getCurrentPqReceiveAddress(), actual.getCurrentPqReceiveAddress());
        } finally {
            restore.closePqDiscovery();
            restore.shutdownAutosaveAndWait();
        }
        byte[] testnetBefore = Files.readAllBytes(testnet().toPath());
        assertEquals(READY, setup(null, "different"));
        assertArrayEquals(testnetBefore, Files.readAllBytes(testnet().toPath()));
        assertArrayEquals(before, Files.readAllBytes(mainnet().toPath()));
    }

    @Test void verifiesPasswordAndOptionalBip39PassphraseBeforeCreatingEncryptedWallet() throws Exception {
        String password = "test wallet password";
        String phrase = "separate passphrase";
        Wallet source = createSource(password, phrase);
        byte[] before = Files.readAllBytes(mainnet().toPath());
        assertEquals(PASSWORD_REQUIRED, setup(null, ""));
        assertEquals(WRONG_PASSWORD, setup("incorrect", ""));
        assertEquals(PASSPHRASE_REQUIRED, setup(password, ""));
        assertEquals(PASSPHRASE_REQUIRED, setup(password, "incorrect"));
        assertFalse(testnet().exists());
        assertEquals(READY, setup(password, phrase));
        Wallet loaded = Wallet.loadFromFile(testnet());
        assertTrue(loaded.isEncrypted());
        assertTrue(loaded.getSeed().isEncrypted());
        assertArrayEquals(source.getMasterKey().getPubKey(), loaded.getMasterKey().getPubKey());
        WalletPocketHD test = (WalletPocketHD) loaded.getAccounts(VergeTest.get()).get(0);
        assertTrue(test.isEncrypted());
        test.checkPqUnlock(loaded.getKeyCrypter().deriveKey(password));
        assertEquals(READY, setup(null, ""));
        assertArrayEquals(before, Files.readAllBytes(mainnet().toPath()));
    }

    @Test void neverOverwritesAnExistingFileEvenIfItAppearsDuringSetup() throws Exception {
        createSource(null, "");
        byte[] existing = {1, 2, 3};
        File staged = Files.write(directory.resolve("complete.tmp"), new byte[] {4, 5, 6}).toFile();
        Files.write(testnet().toPath(), existing);
        assertFalse(TestnetWalletSetup.publish(staged, testnet()));
        assertArrayEquals(existing, Files.readAllBytes(testnet().toPath()));
        assertTrue(staged.isFile());
    }

    @Test void unreadableSourceDoesNotCreateEmptyWallet() throws Exception {
        Files.write(mainnet().toPath(), new byte[] {1, 2, 3});
        assertEquals(FAILED, setup(null, ""));
        assertFalse(testnet().exists());
    }
}
