package com.vergepay.wallet;

import android.app.ActivityManager;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.StrictMode;
import android.os.SystemClock;
import android.preference.PreferenceManager;
import android.widget.Toast;

import com.vergepay.core.coins.CoinType;
import com.vergepay.core.coins.Value;
import com.vergepay.core.exchange.shapeshift.ShapeShift;
import com.vergepay.core.util.HardwareSoftwareCompliance;
import com.vergepay.core.wallet.AbstractAddress;
import com.vergepay.core.wallet.Wallet;
import com.vergepay.core.wallet.WalletAccount;
import com.vergepay.core.wallet.WalletProtobufSerializer;
import com.vergepay.wallet.service.CoinService;
import com.vergepay.wallet.service.CoinServiceImpl;
import com.vergepay.wallet.tor.TorManager;
import com.vergepay.wallet.ui.summary.WalletSummaryRefresh;
import com.vergepay.wallet.util.Fonts;
import com.vergepay.wallet.util.LinuxSecureRandom;
import com.vergepay.wallet.util.NetworkUtils;
import com.google.common.collect.ImmutableList;
import com.google.common.io.Files;

import org.bitcoinj.crypto.MnemonicCode;
import org.bitcoinj.store.UnreadableWalletException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;

import javax.annotation.Nullable;

/**
 * @author John L. Jegutanis
 * @author Andreas Schildbach
 */
public class WalletApplication extends Application {
    private static final Logger log = LoggerFactory.getLogger(WalletApplication.class);

    private static HashMap<String, Typeface> typefaces;
    private Configuration config;
    private ActivityManager activityManager;

    private Intent coinServiceIntent;
    private Intent coinServiceConnectIntent;
    private Intent coinServiceCancelCoinsReceivedIntent;

    private File walletFile;
    @Nullable
    private Wallet wallet;
    private PackageInfo packageInfo;
    private String versionString;

    private long lastStop;
    private ConnectivityManager connManager;
    private ShapeShift shapeShift;
    private File txCachePath;
	private boolean isLocked;
    private TorManager torManager;

    @Override
    public void onCreate() {
        super.onCreate();
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P
                && getProcessName().endsWith(":network_restart")) {
            return;
        }
        NetworkMode.initialize(this);
        config = new Configuration(PreferenceManager.getDefaultSharedPreferences(this));
		
		isLocked = config.isFingerprintAuthEnabled() || config.hasPincodeHash();

        new LinuxSecureRandom(); // init proper random number generator
        performComplianceTests();

        initLogging();

        // TODO review this
        StrictMode.setThreadPolicy(
                new StrictMode.ThreadPolicy.Builder().detectAll().permitDiskReads().permitDiskWrites().penaltyLog().build());

        packageInfo = packageInfoFromContext(this);
        versionString = packageInfo.versionName.replace(" ", "_") + "__" +
                packageInfo.packageName + "_android";

        activityManager = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);

        coinServiceIntent = new Intent(this, CoinServiceImpl.class);
        coinServiceConnectIntent = new Intent(CoinService.ACTION_CONNECT_COIN,
                null, this, CoinServiceImpl.class);
        coinServiceCancelCoinsReceivedIntent = new Intent(CoinService.ACTION_CANCEL_COINS_RECEIVED,
                null, this, CoinServiceImpl.class);

        createTxCache();

        // Set MnemonicCode.INSTANCE if needed
        if (MnemonicCode.INSTANCE == null) {
            try {
                MnemonicCode.INSTANCE = new MnemonicCode();
            } catch (IOException e) {
                throw new RuntimeException("Could not set MnemonicCode.INSTANCE", e);
            }
        }

        config.updateLastVersionCode(packageInfo.versionCode);

        connManager = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);

        walletFile = getFileStreamPath(NetworkMode.walletFilename());
        loadWallet();

        afterLoadWallet();

        Fonts.initFonts(this.getAssets());
        torManager = new TorManager(this);
        WalletSummaryRefresh.refreshAll(this);
    }

    private void createTxCache() {
        txCachePath = new File(this.getCacheDir(), NetworkMode.transactionCacheName());
        if (!txCachePath.exists()) {
            if (!txCachePath.mkdirs()) {
                txCachePath = null;
                log.error("Error creating transaction cache folder");
                return;
            }
        }

        // Make cache dirs for all coins
        for (CoinType type : Constants.SUPPORTED_COINS) {
            File coinCachePath = new File(txCachePath, type.getId());
            if (!coinCachePath.exists()) {
                if (!coinCachePath.mkdirs()) {
                    txCachePath = null;
                    log.error("Error creating transaction cache folder");
                    return;
                }
            }
        }
    }

    public boolean isConnected() {
        NetworkInfo activeInfo = connManager.getActiveNetworkInfo();
        return activeInfo != null && activeInfo.isConnected();
    }

    public ShapeShift getShapeShift() {
        if (shapeShift == null) {
            shapeShift = new ShapeShift(NetworkUtils.getHttpClient(getApplicationContext()));
        }
        return shapeShift;
    }

    public File getTxCachePath() {
        return txCachePath;
    }

    /**
     * Some devices have software bugs that causes the EC crypto to malfunction.
     */
    private void performComplianceTests() {
        if (!config.isDeviceCompatible()) {
            if (!HardwareSoftwareCompliance.isEllipticCurveCryptographyCompliant()) {
                config.setDeviceCompatible(false);
                log.warn("Device failed EllipticCurveCryptographyCompliant test");
            } else {
                config.setDeviceCompatible(true);
            }
        }
    }

    private void afterLoadWallet() {
        setupFeeProvider();
//        wallet.autosaveToFile(walletFile, 1, TimeUnit.SECONDS, new WalletAutosaveEventListener());
//
        // clean up spam
//        wallet.cleanup();
//
//        ensureKey();
//
//        migrateBackup();
    }

    private void setupFeeProvider() {
        CoinType.setFeeProvider(new CoinType.FeeProvider() {
            @Override
            public Value getFeeValue(CoinType type) {
                return config.getFeeValue(type);
            }
        });
    }

    private void initLogging() {
//        final File logDir = getDir("log", Constants.TEST ? Context.MODE_WORLD_READABLE : MODE_PRIVATE);
//        final File logFile = new File(logDir, "wallet.log");
//
//        final LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
//
//        final PatternLayoutEncoder filePattern = new PatternLayoutEncoder();
//        filePattern.setContext(context);
//        filePattern.setPattern("%d{HH:mm:ss.SSS} [%thread] %logger{0} - %msg%n");
//        filePattern.start();
//
//        final RollingFileAppender<ILoggingEvent> fileAppender = new RollingFileAppender<ILoggingEvent>();
//        fileAppender.setContext(context);
//        fileAppender.setFile(logFile.getAbsolutePath());
//
//        final TimeBasedRollingPolicy<ILoggingEvent> rollingPolicy = new TimeBasedRollingPolicy<ILoggingEvent>();
//        rollingPolicy.setContext(context);
//        rollingPolicy.setParent(fileAppender);
//        rollingPolicy.setFileNamePattern(logDir.getAbsolutePath() + "/wallet.%d.log.gz");
//        rollingPolicy.setMaxHistory(7);
//        rollingPolicy.start();
//
//        fileAppender.setEncoder(filePattern);
//        fileAppender.setRollingPolicy(rollingPolicy);
//        fileAppender.start();
//
//        final PatternLayoutEncoder logcatTagPattern = new PatternLayoutEncoder();
//        logcatTagPattern.setContext(context);
//        logcatTagPattern.setPattern("%logger{0}");
//        logcatTagPattern.start();
//
//        final PatternLayoutEncoder logcatPattern = new PatternLayoutEncoder();
//        logcatPattern.setContext(context);
//        logcatPattern.setPattern("[%thread] %msg%n");
//        logcatPattern.start();
//
//        final LogcatAppender logcatAppender = new LogcatAppender();
//        logcatAppender.setContext(context);
//        logcatAppender.setTagEncoder(logcatTagPattern);
//        logcatAppender.setEncoder(logcatPattern);
//        logcatAppender.start();
//
//        final ch.qos.logback.classic.Logger log = context.getLogger(Logger.ROOT_LOGGER_NAME);
//        log.addAppender(fileAppender);
//        log.addAppender(logcatAppender);
//        log.setLevel(Level.INFO);
    }


    public Configuration getConfiguration() {
        return config;
    }

    /**
     * Get the current wallet.
     */
    @Nullable
    public Wallet getWallet() {
        return wallet;
    }

    @Nullable
    public WalletAccount getAccount(@Nullable String accountId) {
        if (wallet != null) {
            return wallet.getAccount(accountId);
        } else {
            return null;
        }
    }

    public List<WalletAccount> getAccounts(CoinType type) {
        if (wallet != null) {
            return wallet.getAccounts(type);
        } else {
            return ImmutableList.of();
        }
    }


    public List<WalletAccount> getAccounts(List<CoinType> types) {
        if (wallet != null) {
            return wallet.getAccounts(types);
        } else {
            return ImmutableList.of();
        }
    }

    public List<WalletAccount> getAccounts(AbstractAddress address) {
        if (wallet != null) {
            return wallet.getAccounts(address);
        } else {
            return ImmutableList.of();
        }
    }

    public List<WalletAccount> getAllAccounts() {
        if (wallet != null) {
            return wallet.getAllAccounts();
        } else {
            return ImmutableList.of();
        }
    }

    /**
     * Check if account exists
     */
    public boolean isAccountExists(String accountId) {
        if (wallet != null) {
            return wallet.isAccountExists(accountId);
        } else {
            return false;
        }
    }

    /**
     * Check if accounts exists for the spesific coin type
     */
    public boolean isAccountExists(CoinType type) {
        return wallet != null && wallet.isAccountExists(type);
    }

    public void setEmptyWallet() {
        setWallet(null);
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN && wallet != null) {
            wallet.closePqDiscovery();
        }
    }

    public void setWallet(@Nullable Wallet wallet) {
        // Disable auto-save of the previous wallet if exists, so it doesn't override the new one
        if (this.wallet != null) {
            this.wallet.closePqDiscovery();
            this.wallet.shutdownAutosaveAndWait();
        }

        this.wallet = wallet;
        if (this.wallet != null) {
            this.wallet.autosaveToFile(walletFile, Constants.WALLET_WRITE_DELAY,
                    Constants.WALLET_WRITE_DELAY_UNIT, null);
        }
        WalletSummaryRefresh.refreshAll(this);
    }

    private void loadWallet() {
        if (walletFile.exists()) {
            final long start = System.currentTimeMillis();

            FileInputStream walletStream = null;

            try {
                walletStream = new FileInputStream(walletFile);

                setWallet(WalletProtobufSerializer.readWallet(walletStream));

                log.info("wallet loaded from: '" + walletFile + "', took " + (System.currentTimeMillis() - start) + "ms");
            } catch (final FileNotFoundException e) {
                log.error("Could not open wallet file", e);
                Toast.makeText(WalletApplication.this, R.string.error_could_not_read_wallet, Toast.LENGTH_LONG).show();
            } catch (final UnreadableWalletException e) {
                Toast.makeText(WalletApplication.this, R.string.error_could_not_read_wallet, Toast.LENGTH_LONG).show();
                log.error("Could not read wallet file", e);
            } finally {
                if (walletStream != null) {
                    try {
                        walletStream.close();
                    } catch (final IOException x) { /* ignore */ }
                }
            }
        }
    }


    public void saveWalletNow() {
        if (wallet != null) {
            wallet.saveNow();
        }
        WalletSummaryRefresh.refreshAll(this);
    }

    public void saveWalletLater() {
        if (wallet != null) {
            wallet.saveLater();
        }
        WalletSummaryRefresh.refreshAll(this);
    }

    public void startBlockchainService(CoinService.ServiceMode mode) {
        switch (mode) {
            case CANCEL_COINS_RECEIVED:
                startCoinServiceSafely(coinServiceCancelCoinsReceivedIntent);
                break;
            case NORMAL:
            default:
                startCoinServiceSafely(coinServiceIntent);
                break;
        }
    }

    private boolean startCoinServiceSafely(Intent intent) {
        try {
            startService(intent);
            return true;
        } catch (IllegalStateException e) {
            // Android 8+ rejects ordinary service starts while the process is
            // considered background. Activity transitions can briefly race with
            // that state even when this call originates from onPostResume().
            log.warn("Coin service start deferred because background starts are not allowed", e);
            return false;
        }
    }

    public void stopBlockchainService() {
        stopService(coinServiceIntent);
    }


    public static PackageInfo packageInfoFromContext(final Context context) {
        try {
            return context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
        } catch (final PackageManager.NameNotFoundException x) {
            throw new RuntimeException(x);
        }
    }

    public PackageInfo packageInfo() {
        return packageInfo;
    }

    public String getVersionString() {
        return versionString;
    }

    public void touchLastResume() {
        lastStop = -1;
    }

    public void touchLastStop() {
        lastStop = SystemClock.elapsedRealtime();
    }

    public long getLastStop() {
        return lastStop;
    }

    public void maybeConnectAccount(WalletAccount account) {
        if (!account.isConnected()) {
            coinServiceConnectIntent.putExtra(Constants.ARG_ACCOUNT_ID, account.getId());
            startCoinServiceSafely(coinServiceConnectIntent);
        }
    }

    public void startTor() {
        if (NetworkMode.isTestnet()) {
            return;
        }
        if (torManager != null) {
            torManager.start();
        }
    }

    public boolean isTorReady() {
        return NetworkMode.isTestnet() || (torManager != null && torManager.isReady());
    }

    public String getTorStatus() {
        if (NetworkMode.isTestnet()) {
            return Constants.TOR_STATUS_READY;
        }
        return torManager != null ? torManager.getStatus() : Constants.TOR_STATUS_STOPPED;
    }
	
	public boolean isLocked() {
        return isLocked;
    }

    public void unlockApp() {
        isLocked = false;
    }
}
