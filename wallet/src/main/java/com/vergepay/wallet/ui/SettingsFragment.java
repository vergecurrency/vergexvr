package com.vergepay.wallet.ui;

import android.content.Intent;
import android.os.Bundle;
import android.os.Process;
import android.preference.PreferenceManager;
import android.widget.Toast;

import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.SwitchPreferenceCompat;

import com.vergepay.core.wallet.WalletAccount;
import com.vergepay.core.wallet.WalletPocketHD;
import com.vergepay.wallet.Configuration;
import com.vergepay.wallet.Constants;
import com.vergepay.wallet.R;
import com.vergepay.wallet.NetworkMode;
import com.vergepay.wallet.WalletApplication;
import com.vergepay.wallet.util.ThrottlingWalletChangeListener;

import java.util.Collections;
import java.util.List;

/**
 * @author John L. Jegutanis
 */
public class SettingsFragment extends PreferenceFragmentCompat {
    private List<WalletAccount> accounts = Collections.emptyList();
    private final ThrottlingWalletChangeListener walletListener = new ThrottlingWalletChangeListener() {
        @Override public void onThrottledWalletChanged() {
            updatePqPreference();
        }
    };

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        addPreferencesFromResource(R.xml.preferences);

        // Keep the existing string preference so previous explicit selections survive upgrades.
        SwitchPreferenceCompat networkPreference = findPreference(NetworkMode.PREFS_KEY_NETWORK);
        networkPreference.setChecked(NetworkMode.isTestnet());
        networkPreference.setOnPreferenceChangeListener((preference, newValue) -> {
            String network = Boolean.TRUE.equals(newValue) ? NetworkMode.TESTNET : NetworkMode.MAINNET;
            if (PreferenceManager.getDefaultSharedPreferences(requireContext()).edit()
                    .putString(NetworkMode.PREFS_KEY_NETWORK, network).commit()) {
                restartForNetworkChange();
            } else {
                Toast.makeText(requireContext(), R.string.network_change_failed, Toast.LENGTH_LONG).show();
            }
            return false;
        });

        WalletApplication application = (WalletApplication) requireActivity().getApplication();
        if (application.getWallet() == null) {
            // Allow switching back to an existing wallet before creating or restoring another.
            networkPreference.getParent().removePreference(networkPreference);
            getPreferenceScreen().removeAll();
            getPreferenceScreen().addPreference(networkPreference);
            return;
        }

        Preference connectionsPreference = findPreference("connections");
        if (connectionsPreference != null) {
            connectionsPreference.setSummary(R.string.pref_summary_connections);
        }

        ListPreference themePreference = findPreference(ThemeManager.PREFS_KEY_VISUAL_THEME);
        if (themePreference != null) {
            themePreference.setSummaryProvider(ListPreference.SimpleSummaryProvider.getInstance());
            themePreference.setOnPreferenceChangeListener((preference, newValue) -> {
                requireActivity().getWindow().getDecorView().post(requireActivity()::recreate);
                return true;
            });
        }

        PreferenceCategory metaCategory = findPreference("meta_preferences_category");
        if (!getResources().getBoolean(R.bool.wallet_meta_variant)) {
            if (metaCategory != null) {
                getPreferenceScreen().removePreference(metaCategory);
            }
            return;
        }

        ListPreference startupPreference = findPreference("meta_startup_target");
        if (startupPreference != null) {
            startupPreference.setSummaryProvider(ListPreference.SimpleSummaryProvider.getInstance());
        }
    }

    @Override public void onStart() {
        super.onStart();
        WalletApplication application = (WalletApplication) requireActivity().getApplication();
        accounts = application.getAccounts(Constants.DEFAULT_COIN);
        for (WalletAccount account : accounts) account.addEventListener(walletListener);
        updatePqPreference();
    }

    @Override public void onStop() {
        for (WalletAccount account : accounts) account.removeEventListener(walletListener);
        accounts = Collections.emptyList();
        walletListener.removeCallbacks();
        super.onStop();
    }

    private void updatePqPreference() {
        Preference pq = findPreference(Configuration.PREFS_KEY_KEEP_PQ_ADDRESS_STATIC);
        if (pq == null) return;
        for (WalletAccount account : accounts) {
            if (account instanceof WalletPocketHD && ((WalletPocketHD) account).isPqActivated()) {
                pq.setVisible(true);
                return;
            }
        }
        pq.setVisible(false);
    }

    private void restartForNetworkChange() {
        WalletApplication application = (WalletApplication) requireActivity().getApplication();
        application.stopBlockchainService();
        if (application.getWallet() != null) {
            application.getWallet().shutdownAutosaveAndWait();
        }

        Intent restartIntent = new Intent(requireContext(), NetworkRestartActivity.class);
        restartIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(restartIntent);
        Process.killProcess(Process.myPid());
    }
}
