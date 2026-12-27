package com.vergepay.core.wallet;

import com.vergepay.core.coins.VergeMain;
import com.vergepay.core.coins.VergeTest;

import org.bitcoinj.crypto.KeyCrypterException;
import org.bitcoinj.crypto.KeyCrypterScrypt;
import org.bitcoinj.wallet.DeterministicSeed;
import org.spongycastle.crypto.params.KeyParameter;

import java.io.File;
import java.nio.CharBuffer;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;

import javax.annotation.Nullable;

/** Derive a separate testnet account without modifying the mainnet wallet or copying its history. */
public final class TestnetWalletSetup {
    private TestnetWalletSetup() {}

    public enum Result { READY, PASSWORD_REQUIRED, WRONG_PASSWORD, PASSPHRASE_REQUIRED, FAILED }

    // The app process is the sole writer to its private wallet directory. Serialize the final
    // existence check and same-directory rename across overlapping setup attempts.
    static synchronized boolean publish(File completed, File destination) {
        return !destination.exists() && completed.renameTo(destination);
    }

    public static Result createIfMissing(File mainnet, File testnet, @Nullable char[] password,
                                         char[] passphrase) {
        KeyParameter sourceKey = null;
        KeyParameter targetKey = null;
        File staging = null;
        try {
            if (testnet.exists()) return Result.READY;
            Wallet source = Wallet.loadFromFile(mainnet);
            DeterministicSeed seed = source.getSeed();
            if (source.getAccounts(VergeMain.get()).isEmpty() || seed == null
                    || seed.isEncrypted() != source.isEncrypted()) return Result.FAILED;
            if (source.isEncrypted()) {
                if (password == null) return Result.PASSWORD_REQUIRED;
                sourceKey = source.getKeyCrypter().deriveKey(CharBuffer.wrap(password));
                try {
                    source.getMasterKey().decrypt(source.getKeyCrypter(), sourceKey);
                    seed = seed.decrypt(source.getKeyCrypter(), "", sourceKey);
                } catch (KeyCrypterException invalidPassword) {
                    return Result.WRONG_PASSWORD;
                }
            }

            // The optional BIP39 passphrase is never stored. Check the root before writing anything.
            String recoveryPassphrase = new String(passphrase);
            Wallet target = new Wallet(seed.getMnemonicCode(), recoveryPassphrase);
            if (!MessageDigest.isEqual(source.getMasterKey().getPubKey(), target.getMasterKey().getPubKey())
                    || !MessageDigest.isEqual(source.getMasterKey().getChainCode(), target.getMasterKey().getChainCode())) {
                return Result.PASSPHRASE_REQUIRED;
            }
            if (source.isEncrypted()) {
                KeyCrypterScrypt crypter = new KeyCrypterScrypt();
                targetKey = crypter.deriveKey(CharBuffer.wrap(password));
                target.encrypt(crypter, targetKey);
            }
            WalletAccount account = target.createAccount(VergeTest.get(), false, targetKey);
            staging = File.createTempFile("testnet-", ".tmp", testnet.getAbsoluteFile().getParentFile());
            target.autosaveToFile(staging, 1, TimeUnit.SECONDS, null);
            try {
                // This synchronously saves both the legacy and PQ accounts.
                target.enablePqAccount(account.getId(), targetKey, recoveryPassphrase);
            } finally {
                target.closePqDiscovery();
                target.shutdownAutosaveAndWait();
            }
            Wallet saved = Wallet.loadFromFile(staging);
            WalletPocketHD pocket = (WalletPocketHD) saved.getAccount(account.getId());
            if (saved.isEncrypted() != source.isEncrypted() || pocket == null || !pocket.hasPqKeys()
                    || !VergeTest.get().equals(pocket.getCoinType())) return Result.FAILED;
            if (targetKey != null) pocket.checkPqUnlock(targetKey);
            return publish(staging, testnet) ? Result.READY : Result.FAILED;
        } catch (Exception failure) {
            // Parsing errors can contain recovery material. Keep them out of logs and the UI.
            return Result.FAILED;
        } finally {
            if (sourceKey != null) Arrays.fill(sourceKey.getKey(), (byte) 0);
            if (targetKey != null) Arrays.fill(targetKey.getKey(), (byte) 0);
            if (password != null) Arrays.fill(password, '\0');
            Arrays.fill(passphrase, '\0');
            if (staging != null) staging.delete();
        }
    }
}
