package com.vergepay.core.pq;

import com.vergepay.core.coins.CoinType;
import org.bitcoinj.core.Coin;
import org.bitcoinj.core.NetworkParameters;
import org.bitcoinj.core.Transaction;
import org.bitcoinj.core.TransactionBag;
import org.bitcoinj.core.TransactionOutput;

/** Native PQ ownership also applies to detached, persisted unspent outputs. */
public class VergeTransactionOutput extends TransactionOutput {
    public VergeTransactionOutput(NetworkParameters type, Transaction parent, Coin amount, byte[] script) {
        super(type, parent, amount, script);
    }

    @Override public boolean isMine(TransactionBag bag) {
        if (getParams() instanceof CoinType) {
            PqNetwork network = PqNetwork.forCoinId(((CoinType) getParams()).getId());
            byte[] script = getScriptBytes();
            if (network != null && script.length == 35 && (script[0] == 0x53 || script[0] == 0x54)) {
                try {
                    return bag instanceof PqKeyBag && ((PqKeyBag) bag).isPqAddressMine(PqAddress.fromScript(network, script));
                } catch (IllegalArgumentException invalid) { return false; }
            }
        }
        return super.isMine(bag);
    }
}
