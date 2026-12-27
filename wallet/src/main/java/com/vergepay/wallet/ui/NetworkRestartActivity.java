package com.vergepay.wallet.ui;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Process;
import android.preference.PreferenceManager;
import android.widget.Toast;

import com.vergepay.wallet.NetworkMode;
import com.vergepay.wallet.R;
import com.vergepay.wallet.WalletApplication;

/** Foreground handoff used to restart the application after changing blockchain networks. */
public final class NetworkRestartActivity extends Activity {
    static void switchTo(Activity activity, String network) {
        if (!PreferenceManager.getDefaultSharedPreferences(activity).edit()
                .putString(NetworkMode.PREFS_KEY_NETWORK, network).commit()) {
            Toast.makeText(activity, R.string.network_change_failed, Toast.LENGTH_LONG).show();
            return;
        }

        WalletApplication application = (WalletApplication) activity.getApplication();
        application.stopBlockchainService();
        if (application.getWallet() != null) {
            application.getWallet().shutdownAutosaveAndWait();
        }

        Intent restartIntent = new Intent(activity, NetworkRestartActivity.class);
        restartIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        activity.startActivity(restartIntent);
        Process.killProcess(Process.myPid());
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Intent launchIntent = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            startActivity(launchIntent);
        }
        finishAndRemoveTask();
        Process.killProcess(Process.myPid());
    }
}
