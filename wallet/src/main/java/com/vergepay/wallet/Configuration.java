package com.vergepay.wallet;

import java.util.Locale;
import android.content.SharedPreferences;
import android.content.SharedPreferences.OnSharedPreferenceChangeListener;
import androidx.annotation.NonNull;
import android.text.format.DateUtils;

import com.vergepay.core.coins.CoinType;
import com.vergepay.core.coins.Value;
import com.vergepay.stratumj.ServerAddress;
import com.vergepay.wallet.util.WalletUtils;
import com.google.common.collect.ImmutableMap;

import org.json.JSONException;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import javax.annotation.Nullable;

/**
 * @author John L. Jegutanis
 * @author Andreas Schildbach
 */
public class Configuration {
	
	private static final String PREFS_KEY_PINCODE_HASH = "pincode_hash";
	private static final String PREFS_KEY_FINGERPRINT_ENABLED = "fingerprint_enabled";
    public final int lastVersionCode;

    private final SharedPreferences prefs;

    private static final String PREFS_KEY_LAST_VERSION = "last_version";
    private static final String PREFS_KEY_LAST_USED = "last_used";
    @Deprecated
    private static final String PREFS_KEY_LAST_POCKET = "last_pocket";
    private static final String PREFS_KEY_LAST_ACCOUNT = "last_account";


    /* Preference keys. Check also res/xml/preferences.xml */
    public static final String PREFS_KEY_BTC_PRECISION = "btc_precision";
    public static final String PREFS_KEY_CONNECTIVITY_NOTIFICATION = "connectivity_notification";
    public static final String PREFS_KEY_EXCHANGE_CURRENCY = "exchange_currency";
    public static final String PREFS_KEY_FEES = "fees";
    public static final String PREFS_KEY_DISCLAIMER = "disclaimer";
    public static final String PREFS_KEY_SELECTED_ADDRESS = "selected_address";

    private static final String PREFS_KEY_LABS_QR_PAYMENT_REQUEST = "labs_qr_payment_request";

    private static final String PREFS_KEY_CACHED_EXCHANGE_LOCAL_CURRENCY = "cached_exchange_local_currency";
    private static final String PREFS_KEY_CACHED_EXCHANGE_RATES_JSON = "cached_exchange_rates_json";

    private static final String PREFS_KEY_LAST_EXCHANGE_DIRECTION = "last_exchange_direction";
    private static final String PREFS_KEY_CHANGE_LOG_VERSION = "change_log_version";
    public static final String PREFS_KEY_REMIND_BACKUP = "remind_backup";

    public static final String PREFS_KEY_MANUAL_RECEIVING_ADDRESSES = "manual_receiving_addresses";
    public static final String PREFS_KEY_KEEP_PQ_ADDRESS_STATIC = "keep_pq_address_static";
    public static final String PREFS_KEY_VERGE_CONNECTION_PROFILE = "verge_connection_profile";
    public static final String PREFS_KEY_VERGE_CUSTOM_CONNECTIONS = "verge_custom_connections";
    public static final String PREFS_VALUE_VERGE_CONNECTION_LEGACY_ONION = "legacy_onion";
    public static final String PREFS_VALUE_VERGE_CONNECTION_ELECTRUM_CLOUD = "electrum_cloud";
    public static final String PREFS_VALUE_VERGE_CONNECTION_ELECTRUM_CLOUD_SSL = "electrum_cloud_ssl";
    public static final String PREFS_VALUE_VERGE_CONNECTION_ELECTRUMX_CLOUD = "electrumx_cloud";
    public static final String PREFS_VALUE_VERGE_CONNECTION_ELECTRUMX_CLOUD_SSL = "electrumx_cloud_ssl";
    public static final String PREFS_VALUE_VERGE_CONNECTION_ELECTRUMX_TOR = "electrumx_tor";
    public static final String PREFS_VALUE_VERGE_CONNECTION_ELECTRUMX_HOST1 = "electrumX_host1";
    public static final String PREFS_VALUE_VERGE_CONNECTION_TESTNET_LOCAL = "testnet_local";
    public static final String PREFS_KEY_META_STARTUP_TARGET = "meta_startup_target";
    public static final String PREFS_VALUE_META_STARTUP_DISABLED = "disabled";
    public static final String PREFS_VALUE_META_STARTUP_GLANCE = "glance";
    public static final String PREFS_VALUE_META_STARTUP_WALLET = "wallet";

    public static final String PREFS_KEY_DEVICE_COMPATIBLE = "device_compatible";

    public static final String PREFS_KEY_TERMS_ACCEPTED = "terms_accepted";

    private static final int PREFS_DEFAULT_BTC_SHIFT = 3;
    private static final int PREFS_DEFAULT_BTC_PRECISION = 2;

    private static final Logger log = LoggerFactory.getLogger(Configuration.class);
    @Nullable
    private String sessionVergeConnectionProfile;

    public Configuration(final SharedPreferences prefs) {
        this.prefs = prefs;

        this.lastVersionCode = prefs.getInt(PREFS_KEY_LAST_VERSION, 0);
    }

    public void registerOnSharedPreferenceChangeListener(final OnSharedPreferenceChangeListener listener) {
        prefs.registerOnSharedPreferenceChangeListener(listener);
    }

    public void unregisterOnSharedPreferenceChangeListener(final OnSharedPreferenceChangeListener listener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener);
    }

    public void updateLastVersionCode(final int currentVersionCode) {
        if (currentVersionCode != lastVersionCode) {
            prefs.edit().putInt(PREFS_KEY_LAST_VERSION, currentVersionCode).apply();
        }

        if (currentVersionCode > lastVersionCode)
            log.info("detected app upgrade: " + lastVersionCode + " -> " + currentVersionCode);
        else if (currentVersionCode < lastVersionCode)
            log.warn("detected app downgrade: " + lastVersionCode + " -> " + currentVersionCode);

        applyUpdates();
    }

    private void applyUpdates() {
        if (prefs.contains(PREFS_KEY_LAST_POCKET)) {
            prefs.edit().remove(PREFS_KEY_LAST_POCKET).apply();
        }

        String vergeConnection = prefs.getString(PREFS_KEY_VERGE_CONNECTION_PROFILE, null);
        if (PREFS_VALUE_VERGE_CONNECTION_ELECTRUMX_TOR.equals(vergeConnection)) {
            prefs.edit().remove(PREFS_KEY_VERGE_CONNECTION_PROFILE).apply();
        }
    }

    public long getLastUsedAgo() {
        final long now = System.currentTimeMillis();

        return now - prefs.getLong(PREFS_KEY_LAST_USED, 0);
    }

    public void touchLastUsed() {
        final long prefsLastUsed = prefs.getLong(PREFS_KEY_LAST_USED, 0);
        final long now = System.currentTimeMillis();
        prefs.edit().putLong(PREFS_KEY_LAST_USED, now).apply();

        log.info("just being used - last used {} minutes ago", (now - prefsLastUsed) / DateUtils.MINUTE_IN_MILLIS);
    }

    @Nullable
    public String getLastAccountId() {
        return prefs.getString(networkKey(PREFS_KEY_LAST_ACCOUNT), null);
    }

    public void touchLastAccountId(String accountId) {
        String key = networkKey(PREFS_KEY_LAST_ACCOUNT);
        String lastAccountId = prefs.getString(key, Constants.DEFAULT_COIN.getId());
        if (!lastAccountId.equals(accountId)) {
            prefs.edit().putString(key, accountId).apply();
            log.info("last used wallet account id: {}", accountId);
        }
    }

    public Map<CoinType, Value> getFeeValues() {
        JSONObject feesJson = getFeesJson();
        ImmutableMap.Builder<CoinType, Value> feesMapBuilder = ImmutableMap.builder();

        for (CoinType type : Constants.SUPPORTED_COINS) {
            Value fee = getFeeFromJson(feesJson, type);
            feesMapBuilder.put(type, fee);
        }

        return feesMapBuilder.build();
    }

    public Value getFeeValue(CoinType type) {
        return getFeeFromJson(getFeesJson(), type);
    }

    public void resetFeeValue(CoinType type) {
        JSONObject feesJson = getFeesJson();
        feesJson.remove(type.getId());
        prefs.edit().putString(PREFS_KEY_FEES, feesJson.toString()).apply();

    }

    public void setFeeValue(final Value feeValue) {
        JSONObject feesJson = getFeesJson();
        try {
            feesJson.put(feeValue.type.getId(), feeValue.toUnitsString());
        } catch (JSONException e) {
            // Should not happen
            log.error("Error setting fee value", e);
        }
        prefs.edit().putString(PREFS_KEY_FEES, feesJson.toString()).apply();
    }

    private Value getFeeFromJson(JSONObject feesJson, CoinType type) {
        String feeStr = feesJson.optString(type.getId());
        if (feeStr.isEmpty()) {
            return type.getDefaultFeeValue();
        } else {
            return Value.valueOf(type, feeStr);
        }
    }

    private JSONObject getFeesJson() {
        try {
            return new JSONObject(prefs.getString(PREFS_KEY_FEES, ""));
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    /**
     * Returns the user selected currency. If defaultFallback is set to true it return a default
     * currency is no user selected setting found.
     */
    @Nullable
    public String getExchangeCurrencyCode(boolean useDefaultFallback) {
        String defaultCode = null;
        if (useDefaultFallback) {
            defaultCode = WalletUtils.localeCurrencyCode();
            defaultCode = defaultCode == null ? Constants.DEFAULT_EXCHANGE_CURRENCY : defaultCode;
        }
        return prefs.getString(PREFS_KEY_EXCHANGE_CURRENCY, defaultCode);
    }

    /**
     * Returns the user selected currency or if not set the default
     */
    public String getExchangeCurrencyCode() {
        return getExchangeCurrencyCode(true);
    }

    public void setExchangeCurrencyCode(final String exchangeCurrencyCode) {
        prefs.edit().putString(PREFS_KEY_EXCHANGE_CURRENCY, exchangeCurrencyCode).apply();
    }

    public JSONObject getCachedExchangeRatesJson() {
        try {
            return new JSONObject(prefs.getString(PREFS_KEY_CACHED_EXCHANGE_RATES_JSON, ""));
        } catch (JSONException e) {
            return null;
        }
    }

    public String getCachedExchangeLocalCurrency() {
        return prefs.getString(PREFS_KEY_CACHED_EXCHANGE_LOCAL_CURRENCY, null);
    }

    public void setCachedExchangeRates(String currency, JSONObject exchangeRatesJson) {
        final SharedPreferences.Editor edit = prefs.edit();
        edit.putString(PREFS_KEY_CACHED_EXCHANGE_LOCAL_CURRENCY, currency);
        edit.putString(PREFS_KEY_CACHED_EXCHANGE_RATES_JSON, exchangeRatesJson.toString());
        edit.apply();
    }

    public boolean getLastExchangeDirection() {
        return prefs.getBoolean(PREFS_KEY_LAST_EXCHANGE_DIRECTION, true);
    }

    public void setLastExchangeDirection(final boolean exchangeDirection) {
        prefs.edit().putBoolean(PREFS_KEY_LAST_EXCHANGE_DIRECTION, exchangeDirection).apply();
    }

    public boolean isManualAddressManagement() {
        return prefs.getBoolean(PREFS_KEY_MANUAL_RECEIVING_ADDRESSES, true);
    }

    public boolean keepPqAddressStatic() {
        return prefs.getBoolean(PREFS_KEY_KEEP_PQ_ADDRESS_STATIC, true);
    }

    @Nullable
    public String getVergeConnectionProfile() {
        if (PREFS_VALUE_VERGE_CONNECTION_ELECTRUMX_TOR.equals(sessionVergeConnectionProfile)) {
            return null;
        }
        return sessionVergeConnectionProfile;
    }

    public void setVergeConnectionProfile(@NonNull String connectionProfile) {
        String normalizedProfile = connectionProfile;
        if (PREFS_VALUE_VERGE_CONNECTION_ELECTRUMX_TOR.equals(normalizedProfile)) {
            normalizedProfile = null;
        }
        sessionVergeConnectionProfile = normalizedProfile;
    }

    public void clearVergeConnectionProfile() {
        sessionVergeConnectionProfile = null;
    }

    @NonNull
    public Set<String> getVergeCustomConnectionIds() {
        Set<String> customConnections = prefs.getStringSet(
                networkKey(PREFS_KEY_VERGE_CUSTOM_CONNECTIONS), null);
        if (customConnections == null) {
            return Collections.emptySet();
        }
        return new LinkedHashSet<>(customConnections);
    }

    public void addVergeCustomConnection(String connectionId) {
        LinkedHashSet<String> updated = new LinkedHashSet<>(getVergeCustomConnectionIds());
        updated.add(connectionId);
        prefs.edit()
                .putStringSet(networkKey(PREFS_KEY_VERGE_CUSTOM_CONNECTIONS), updated)
                .apply();
    }

    private static String networkKey(String baseKey) {
        return baseKey + NetworkMode.preferenceSuffix();
    }

    public static boolean isCustomVergeConnectionId(@Nullable String connectionId) {
        return connectionId != null && connectionId.startsWith("custom|");
    }

    @NonNull
    public static String buildCustomVergeConnectionId(String host, int port,
                                                      @NonNull ServerAddress.Protocol protocol,
                                                      @NonNull ServerAddress.Transport transport) {
        return "custom|" + host.trim().toLowerCase(Locale.ROOT) + "|" + port + "|"
                + protocol.name().toLowerCase(Locale.ROOT) + "|" + transport.name().toLowerCase(Locale.ROOT);
    }

    @Nullable
    public static String[] parseCustomVergeConnectionId(@Nullable String connectionId) {
        if (!isCustomVergeConnectionId(connectionId)) {
            return null;
        }

        String[] parts = connectionId.split("\\|", 5);
        if (parts.length < 3 || parts.length > 5) {
            return null;
        }
        String protocol = parts.length == 4 ? parts[3]
                : parts.length == 5 ? parts[3] : ServerAddress.Protocol.AUTO.name().toLowerCase(Locale.ROOT);
        String transport = parts.length == 5 ? parts[4]
                : ServerAddress.Transport.PLAIN_TCP.name().toLowerCase(Locale.ROOT);
        return new String[] { parts[1], parts[2], protocol, transport };
    }

    @NonNull
    public static ServerAddress.Protocol parseCustomVergeConnectionProtocol(@Nullable String protocolValue) {
        if (protocolValue == null) {
            return ServerAddress.Protocol.AUTO;
        }

        String normalized = protocolValue.trim().toUpperCase(Locale.ROOT);
        try {
            return ServerAddress.Protocol.valueOf(normalized);
        } catch (IllegalArgumentException e) {
            return ServerAddress.Protocol.AUTO;
        }
    }

    @NonNull
    public static ServerAddress.Transport parseCustomVergeConnectionTransport(
            @Nullable String transportValue) {
        if (transportValue == null) {
            return ServerAddress.Transport.PLAIN_TCP;
        }

        String normalized = transportValue.trim().toUpperCase(Locale.ROOT);
        try {
            return ServerAddress.Transport.valueOf(normalized);
        } catch (IllegalArgumentException e) {
            return ServerAddress.Transport.PLAIN_TCP;
        }
    }

    @NonNull
    public String getMetaStartupTarget() {
        return prefs.getString(PREFS_KEY_META_STARTUP_TARGET, PREFS_VALUE_META_STARTUP_DISABLED);
    }

    public void setDeviceCompatible(final boolean isDeviceCompatible) {
        prefs.edit().putBoolean(PREFS_KEY_DEVICE_COMPATIBLE, isDeviceCompatible).apply();
    }

    public boolean isDeviceCompatible() {
        return prefs.getBoolean(PREFS_KEY_DEVICE_COMPATIBLE, false);
    }

    public boolean getTermsAccepted() {
        return prefs.getBoolean(PREFS_KEY_TERMS_ACCEPTED, false);
    }

    public void setTermAccepted(final boolean isTermsAccepted) {
        prefs.edit().putBoolean(PREFS_KEY_TERMS_ACCEPTED, isTermsAccepted).apply();
    }
	
	public void setPincodeHash(String hashMD5) {
        prefs.edit().putString(PREFS_KEY_PINCODE_HASH, hashMD5).apply();
    }

    public void setFingerprintEnabled(boolean includeFingerprint) {
        prefs.edit().putBoolean(PREFS_KEY_FINGERPRINT_ENABLED, includeFingerprint).apply();
    }

    public boolean isFingerprintAuthEnabled() {
        return prefs.getBoolean(PREFS_KEY_FINGERPRINT_ENABLED, false);
    }

    public boolean isPincodeHashValid(@NonNull String hash) {
        return hash.equals(prefs.getString(PREFS_KEY_PINCODE_HASH, null));
    }

    public boolean hasPincodeHash() {
        return prefs.contains(PREFS_KEY_PINCODE_HASH);
    }
	
	public void removeAppLock() {
        prefs.edit().remove(PREFS_KEY_PINCODE_HASH).remove(PREFS_KEY_FINGERPRINT_ENABLED).apply();
    }
}
