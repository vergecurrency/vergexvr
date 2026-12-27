package com.vergepay.core.coins;

import com.vergepay.core.coins.families.PeerFamily;

/** Verge testnet parameters, kept separate from the production wallet network. */
public class VergeTest extends PeerFamily {
    private static final VergeTest instance = new VergeTest();

    private VergeTest() {
        id = "verge.test";

        addressHeader = 115;
        p2shHeader = 198;
        acceptableAddressCodes = new int[]{addressHeader, p2shHeader};
        spendableCoinbaseDepth = 120;
        dumpedPrivateKeyHeader = 243;

        name = "Verge Testnet";
        symbol = "tXVG";
        uriScheme = "verge";
        bip44Index = 1;
        unitExponent = 6;
        feeValue = value(200000);
        minNonDust = value(100000);
        softDustLimit = value(100000);
        softDustPolicy = SoftDustPolicy.BASE_FEE_FOR_EACH_SOFT_DUST_TXO;
    }

    public static synchronized VergeTest get() {
        return instance;
    }
}
