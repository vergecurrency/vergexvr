package com.vergepay.wallet.ui;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.SystemClock;
import android.widget.EditText;

import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;

import com.vergepay.core.coins.VergeMain;
import com.vergepay.core.coins.VergeTest;
import com.vergepay.core.wallet.Wallet;
import com.vergepay.core.wallet.WalletPocketHD;
import com.vergepay.wallet.Constants;
import com.vergepay.wallet.NetworkMode;
import com.vergepay.wallet.R;
import com.vergepay.wallet.WalletApplication;

import org.bitcoinj.crypto.KeyCrypterScrypt;
import org.junit.Test;

import java.io.File;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/** Run only on a fresh, disposable install with testnet selected and -e pqDisposable true. */
public class TestnetSetupUiTest {
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();

    @Test public void firstTestnetLaunchUsesExistingEncryptedMainnetSeed() throws Exception {
        assertEquals("true", InstrumentationRegistry.getArguments().getString("pqDisposable"));
        WalletApplication app = (WalletApplication) instrumentation.getTargetContext().getApplicationContext();
        assertTrue(NetworkMode.isTestnet());
        assertNull(app.getWallet());
        File main = app.getFileStreamPath(Constants.WALLET_FILENAME_PROTOBUF);
        File test = app.getFileStreamPath(NetworkMode.walletFilename());
        assertFalse(main.exists());
        assertFalse(test.exists());
        assertFalse(TestnetSetupActivity.isNeeded(app));
        Wallet source = new Wallet(Wallet.generateMnemonic(192), "");
        source.createAccount(VergeMain.get(), null);
        String password = "disposable wallet test";
        KeyCrypterScrypt crypter = new KeyCrypterScrypt();
        source.encrypt(crypter, crypter.deriveKey(password));
        source.saveToFile(File.createTempFile("main", ".tmp", app.getFilesDir()), main);
        app.getConfiguration().setTermAccepted(true);
        assertTrue(TestnetSetupActivity.isNeeded(app));
        instrumentation.runOnMainSync(() -> app.startActivity(new Intent(app, WalletActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK)));
        Activity setup = awaitActivity(TestnetSetupActivity.class);
        instrumentation.runOnMainSync(() -> {
            ((EditText) setup.findViewById(R.id.pq_wallet_password)).setText(password);
            setup.findViewById(R.id.setup_submit).performClick();
        });
        awaitActivity(WalletActivity.class);
        assertFalse(TestnetSetupActivity.isNeeded(app));
        Wallet target = Wallet.loadFromFile(test);
        assertArrayEquals(source.getMasterKey().getPubKey(), target.getMasterKey().getPubKey());
        assertTrue(target.isEncrypted());
        assertTrue(((WalletPocketHD) target.getAccounts(VergeTest.get()).get(0)).hasPqKeys());
        assertEquals(1, Wallet.loadFromFile(main).getAccounts(VergeMain.get()).size());
    }

    private Activity awaitActivity(Class<? extends Activity> type) {
        AtomicReference<Activity> found = new AtomicReference<>();
        long deadline = SystemClock.elapsedRealtime() + 20000;
        while (found.get() == null && SystemClock.elapsedRealtime() < deadline) {
            instrumentation.runOnMainSync(() -> {
                for (Activity screen : ActivityLifecycleMonitorRegistry.getInstance()
                        .getActivitiesInStage(Stage.RESUMED)) {
                    if (type.isInstance(screen) && (!(screen instanceof TestnetSetupActivity)
                            || screen.findViewById(R.id.pq_wallet_password).isShown())) found.set(screen);
                }
            });
            if (found.get() == null) SystemClock.sleep(100);
        }
        assertNotNull("Expected " + type.getSimpleName(), found.get());
        return found.get();
    }
}
