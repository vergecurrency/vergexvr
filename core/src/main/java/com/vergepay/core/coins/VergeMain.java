package com.vergepay.core.coins;

import com.vergepay.core.coins.families.PeerFamily;

/**
 * @author John L. Jegutanis
 */
public class VergeMain extends PeerFamily {
    private static final VergeMain instance = new VergeMain();

    private VergeMain() {
        id = "verge.main";

        addressHeader = 30;
        p2shHeader = 33;
        acceptableAddressCodes = new int[]{addressHeader, p2shHeader};
        spendableCoinbaseDepth = 120;
        dumpedPrivateKeyHeader = 158;

        name = "Verge";
        symbol = "XVG";
        uriScheme = "verge";
        bip44Index = 77;
        unitExponent = 6;
        feeValue = value(200000);
        minNonDust = value(100000);
        softDustLimit = value(100000);
        softDustPolicy = SoftDustPolicy.BASE_FEE_FOR_EACH_SOFT_DUST_TXO;
    }

    public static synchronized VergeMain get() {
        return instance;
    }
}
