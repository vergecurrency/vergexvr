package com.vergepay.wallet;

import android.content.Context;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;

/** Process-pinned wallet network. Changes take effect after the app restarts. */
public final class NetworkMode {
    public static final String PREFS_KEY_NETWORK = "verge_network";
    public static final String MAINNET = "mainnet";
    public static final String TESTNET = "testnet";

    private static volatile boolean initialized;
    private static volatile boolean testnet;

    private NetworkMode() {
    }

    public static void initialize(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        String defaultNetwork = BuildConfig.TESTNET ? TESTNET : MAINNET;
        testnet = TESTNET.equals(prefs.getString(PREFS_KEY_NETWORK, defaultNetwork));
        initialized = true;
    }

    public static boolean isTestnet() {
        if (!initialized) {
            throw new IllegalStateException("NetworkMode must be initialized by WalletApplication");
        }
        return testnet;
    }

    public static String preferenceSuffix() {
        return isTestnet() ? "_testnet" : "_mainnet";
    }

    public static String walletFilename() {
        return isTestnet() ? "wallet-testnet" : Constants.WALLET_FILENAME_PROTOBUF;
    }

    public static String transactionCacheName() {
        return isTestnet() ? Constants.TX_CACHE_NAME + "-testnet" : Constants.TX_CACHE_NAME;
    }
}
