package com.vergepay.wallet.ui;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;

import com.vergepay.core.wallet.TestnetWalletSetup;
import com.vergepay.core.wallet.TestnetWalletSetup.Result;
import com.vergepay.core.wallet.Wallet;
import com.vergepay.wallet.Constants;
import com.vergepay.wallet.NetworkMode;
import com.vergepay.wallet.R;

import java.io.File;

/** First testnet launch only. Existing wallets always go through the normal wallet loader. */
public final class TestnetSetupActivity extends BaseWalletActivity {
    private SetupModel model;
    private boolean observing;

    static boolean isNeeded(Context context) {
        return NetworkMode.isTestnet()
                && !context.getFileStreamPath(NetworkMode.walletFilename()).exists()
                && context.getFileStreamPath(Constants.WALLET_FILENAME_PROTOBUF).isFile();
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        setContentView(R.layout.activity_testnet_setup);
        WindowInsetsHelper.applyPaddingInsets(findViewById(R.id.setup_root), true, true);
        model = new ViewModelProvider(this).get(SetupModel.class);
        findViewById(R.id.setup_mainnet).setOnClickListener(v -> returnToMainnet());
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() { returnToMainnet(); }
        });
        findViewById(R.id.setup_submit).setOnClickListener(v -> {
            if (model.running || getWalletApplication().isLocked()) return;
            model.start(getApplicationContext(),
                    findViewById(R.id.pq_password_row).isShown()
                            ? takeText(findViewById(R.id.pq_wallet_password)) : null,
                    takeText(findViewById(R.id.pq_recovery_passphrase)));
        });
    }

    private static char[] takeText(EditText input) {
        char[] chars = new char[input.length()];
        input.getText().getChars(0, chars.length, chars, 0);
        input.getText().clear();
        return chars;
    }

    private void returnToMainnet() {
        if (!model.running) NetworkRestartActivity.switchTo(this, NetworkMode.MAINNET);
    }

    @Override protected void onResume() {
        super.onResume();
        if (!getWalletApplication().isLocked()) onAppUnlocked();
    }

    @Override protected void onAppUnlocked() {
        if (observing || isFinishing()) return;
        observing = true;
        if (!NetworkMode.isTestnet() || getWallet() != null) {
            openWallet();
            return;
        }
        model.result.observe(this, this::render);
        if (!model.running && model.result.getValue() == null) {
            model.start(getApplicationContext(), null, new char[0]);
        }
    }

    private void render(Result result) {
        model.running = result == null;
        if (result == Result.READY) {
            if (getWallet() == null) getWalletApplication().setWallet(model.wallet);
            openWallet();
            return;
        }
        boolean busy = result == null;
        boolean failed = result == Result.FAILED;
        if (result == Result.PASSWORD_REQUIRED) model.passwordRequired = true;
        if (result == Result.PASSPHRASE_REQUIRED) model.passphraseRequired = true;
        findViewById(R.id.setup_progress).setVisibility(busy ? View.VISIBLE : View.GONE);
        findViewById(R.id.setup_form).setVisibility(busy ? View.GONE : View.VISIBLE);
        findViewById(R.id.pq_password_row).setVisibility(model.passwordRequired && !failed ? View.VISIBLE : View.GONE);
        findViewById(R.id.pq_passphrase_row).setVisibility(model.passphraseRequired && !failed
                ? View.VISIBLE : View.GONE);
        ((TextView) findViewById(R.id.pq_passphrase_label)).setText(R.string.set_bip39_passphrase);
        TextView error = findViewById(R.id.pq_form_error);
        int message = failed ? R.string.testnet_setup_failed
                : result == Result.WRONG_PASSWORD ? R.string.password_failed
                : result == Result.PASSPHRASE_REQUIRED ? R.string.seed_password_protected : 0;
        if (message != 0) error.setText(message);
        error.setVisibility(message == 0 ? View.GONE : View.VISIBLE);
        Button submit = findViewById(R.id.setup_submit);
        submit.setText(failed ? R.string.button_retry : R.string.button_next);
        submit.setVisibility(busy ? View.GONE : View.VISIBLE);
        findViewById(R.id.setup_mainnet).setEnabled(!busy);
    }

    private void openWallet() {
        startActivity(new Intent(this, WalletActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        finish();
    }

    // Keep only progress and the finished wallet across rotation, never credentials in saved state.
    public static final class SetupModel extends ViewModel {
        final MutableLiveData<Result> result = new MutableLiveData<>();
        boolean passwordRequired;
        boolean passphraseRequired;
        boolean running;
        Wallet wallet;

        void start(Context app, char[] password, char[] phrase) {
            running = true;
            result.setValue(null);
            File source = app.getFileStreamPath(Constants.WALLET_FILENAME_PROTOBUF);
            File target = app.getFileStreamPath(NetworkMode.walletFilename());
            new Thread(() -> {
                Result status = TestnetWalletSetup.createIfMissing(source, target, password, phrase);
                if (status == Result.READY) {
                    try {
                        wallet = Wallet.loadFromFile(target);
                    } catch (Exception unreadable) {
                        status = Result.FAILED;
                    }
                }
                result.postValue(status);
            }, "testnet-setup").start();
        }
    }
}
