package com.vergepay.wallet.ui;

import android.content.Intent;
import android.os.Bundle;
import android.os.Process;
import android.preference.PreferenceManager;

import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceFragmentCompat;

import com.vergepay.wallet.R;
import com.vergepay.wallet.NetworkMode;
import com.vergepay.wallet.WalletApplication;

/**
 * @author John L. Jegutanis
 */
public class SettingsFragment extends PreferenceFragmentCompat {
    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        addPreferencesFromResource(R.xml.preferences);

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

        ListPreference networkPreference = findPreference(NetworkMode.PREFS_KEY_NETWORK);
        if (networkPreference != null) {
            networkPreference.setSummaryProvider(ListPreference.SimpleSummaryProvider.getInstance());
            networkPreference.setOnPreferenceChangeListener((preference, newValue) -> {
                String network = String.valueOf(newValue);
                PreferenceManager.getDefaultSharedPreferences(requireContext()).edit()
                        .putString(NetworkMode.PREFS_KEY_NETWORK, network)
                        .commit();
                restartForNetworkChange();
                return false;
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
