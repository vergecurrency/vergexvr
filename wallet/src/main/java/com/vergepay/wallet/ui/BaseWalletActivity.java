package com.vergepay.wallet.ui;

import java.util.Locale;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;
import androidx.biometric.BiometricManager;
import androidx.biometric.BiometricPrompt;
import androidx.core.content.ContextCompat;
import androidx.appcompat.app.AppCompatActivity;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.ImageButton;
import android.widget.TextView;
import android.widget.Toast;

import com.vergepay.core.coins.CoinType;
import com.vergepay.core.wallet.Wallet;
import com.vergepay.core.wallet.WalletAccount;
import com.vergepay.wallet.Configuration;
import com.vergepay.wallet.R;
import com.vergepay.wallet.WalletApplication;

import java.util.List;

import javax.annotation.Nullable;

import static com.vergepay.wallet.util.Crypto.hashMD5;

/**
 * @author John L. Jegutanis
 */
abstract public class BaseWalletActivity extends AppCompatActivity {
    private String appliedTheme;
    private BiometricPrompt biometricPrompt;
    private boolean authenticating;
    private boolean usePin;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        appliedTheme = ThemeManager.getTheme(this);
        ThemeManager.apply(this, this instanceof SignTransactionActivity);
        super.onCreate(savedInstanceState);
        biometricPrompt = new BiometricPrompt(this, ContextCompat.getMainExecutor(this),
                new BiometricPrompt.AuthenticationCallback() {
                    @Override
                    public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                        authenticating = false;
                        if (!isFinishing() && !isDestroyed() && !getSupportFragmentManager().isStateSaved()) {
                            getWalletApplication().unlockApp();
                            onAppUnlocked();
                        }
                    }

                    @Override
                    public void onAuthenticationError(int code, CharSequence message) {
                        authenticating = false;
                        usePin = true;
                        if (!isFinishing() && !isDestroyed() && !getSupportFragmentManager().isStateSaved()) {
                            lockCheck(false);
                        }
                    }
                });
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && !ThemeManager.THEME_DEFAULT.equals(appliedTheme)) {
            ThemeManager.decorate(getWindow().getDecorView(), appliedTheme);
            getWindow().getDecorView().postDelayed(
                    () -> ThemeManager.decorate(getWindow().getDecorView(), appliedTheme), 500);
        }
    }

    protected void setupWrapperHeader() {
        setupWrapperHeader(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                getOnBackPressedDispatcher().onBackPressed();
            }
        });
    }

    protected void setupWrapperHeader(View.OnClickListener backClickListener) {
        ImageButton backButton = findViewById(R.id.wrapper_back);
        TextView titleView = findViewById(R.id.wrapper_title);

        if (backButton != null) {
            backButton.setOnClickListener(backClickListener);
        }
        if (titleView != null) {
            titleView.setText(getTitle());
        }
        if (getSupportActionBar() != null) {
            getSupportActionBar().hide();
        }

        // Apply system bars to the outer wrapper.  Applying the top inset to the
        // nested header is unreliable once the root has already dispatched its
        // insets, and can leave the back button underneath the status bar.
        WindowInsetsHelper.applyPaddingInsets(findViewById(R.id.wrapper_root), true, true);
    }

    protected int getNavbarCutoutExtraTop() {
        String manufacturer = Build.MANUFACTURER != null ? Build.MANUFACTURER.toLowerCase(Locale.ROOT) : "";
        String model = Build.MODEL != null ? Build.MODEL.toLowerCase(Locale.ROOT) : "";
        String fingerprint = Build.FINGERPRINT != null ? Build.FINGERPRINT.toLowerCase(Locale.ROOT) : "";

        boolean isGoogleDevice = manufacturer.contains("google");
        boolean isPixelLikeEmulator = model.contains("sdk_gphone") || fingerprint.contains("generic");

        if (isGoogleDevice || isPixelLikeEmulator) {
            return getResources().getDimensionPixelSize(R.dimen.navbar_cutout_extra_top_pixel);
        }
        return 0;
    }

    public WalletApplication getWalletApplication() {
        return (WalletApplication) getApplication();
    }

    @Nullable
    public WalletAccount getAccount(String accountId) {
        return getWalletApplication().getAccount(accountId);
    }

    public List<WalletAccount> getAllAccounts() {
        return getWalletApplication().getAllAccounts();
    }

    public List<WalletAccount> getAccounts(CoinType type) {
        return getWalletApplication().getAccounts(type);
    }

    public List<WalletAccount> getAccounts(List<CoinType> types) {
        return getWalletApplication().getAccounts(types);
    }

    public boolean isAccountExists(String accountId) {
        return getWalletApplication().isAccountExists(accountId);
    }

    public Configuration getConfiguration() {
        return getWalletApplication().getConfiguration();
    }

    public FragmentManager getFM() {
        return getSupportFragmentManager();
    }

    public void replaceFragment(Fragment fragment, int container) {
        replaceFragment(fragment, container, null);
    }

    public void replaceFragment(Fragment fragment, int container, @Nullable String tag) {
        FragmentTransaction transaction = getFM().beginTransaction();

        transaction.setTransition(FragmentTransaction.TRANSIT_FRAGMENT_OPEN);
        // Replace whatever is in the fragment_container view with this fragment,
        // and add the transaction to the back stack so the user can navigate back
        transaction.replace(container, fragment, tag);
        transaction.addToBackStack(null);

        // Commit the transaction
        transaction.commit();
    }

    @Nullable
    public Wallet getWallet() {
        return getWalletApplication().getWallet();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!appliedTheme.equals(ThemeManager.getTheme(this))) {
            recreate();
            return;
        }
        getWalletApplication().touchLastResume();
        lockCheck(false);
    }

    /** Called after successful PIN or biometric authentication. */
    protected void onAppUnlocked() {}

    private void lockCheck(boolean ignoreFragmentCheck) {
        if (!getWalletApplication().isLocked() || authenticating) return;
        Fragment current = getSupportFragmentManager().findFragmentByTag("AuthCheck");
        if (!ignoreFragmentCheck && current instanceof EnterPincodeFragment) {
            bindPinCallback((EnterPincodeFragment) current);
            return;
        }
        if (!usePin && !getResources().getBoolean(R.bool.wallet_meta_variant)
                && getWalletApplication().getConfiguration().isFingerprintAuthEnabled()
                && BiometricManager.from(this).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                == BiometricManager.BIOMETRIC_SUCCESS) {
            authenticating = true;
            biometricPrompt.authenticate(new BiometricPrompt.PromptInfo.Builder()
                    .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                    .setTitle(getString(R.string.touch_fingerprint_label))
                    .setNegativeButtonText(getString(R.string.enter_your_pincode))
                    .build());
            return;
        }
        EnterPincodeFragment pincodeFragment = new EnterPincodeFragment();
        pincodeFragment.setCancelable(false);
        bindPinCallback(pincodeFragment);
        pincodeFragment.show(getSupportFragmentManager(), "AuthCheck");
    }

    private void bindPinCallback(EnterPincodeFragment pincodeFragment) {
        pincodeFragment.setResultCallback(new EnterPincodeFragment.Callback() {
            @Override
            public void onResult(String pincode) {
                if (getWalletApplication().getConfiguration().isPincodeHashValid(hashMD5(pincode))) {
                    usePin = false;
                    getWalletApplication().unlockApp();
                    onAppUnlocked();
                } else {
                    Toast.makeText(getApplicationContext(), R.string.wrong_pincode, Toast.LENGTH_SHORT).show();
                    lockCheck(true);
                }
            }
        });
    }

    @Override
    protected void onStop() {
        super.onStop();
        getWalletApplication().touchLastStop();
    }
}
