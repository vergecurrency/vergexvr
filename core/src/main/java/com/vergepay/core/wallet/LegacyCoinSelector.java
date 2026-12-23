package com.vergepay.core.wallet;

import com.vergepay.core.wallet.families.bitcoin.OutPointOutput;

/** Selects spendable legacy outputs while leaving native post-quantum outputs untouched. */
public final class LegacyCoinSelector extends WalletCoinSelector {
    @Override
    protected boolean shouldSelect(OutPointOutput utxo) {
        return !isPqOutput(utxo);
    }

    public static boolean isPqOutput(OutPointOutput utxo) {
        return isPqScript(utxo.getScriptBytes());
    }

    public static boolean isPqScript(byte[] script) {
        return script.length == 35
                && (script[0] == 0x53 || script[0] == 0x54)
                && script[1] == 32
                && (script[34] & 0xff) == 0xb3;
    }
}
