// Copyright (c) 2026 The Verge developers. MIT license.
package com.vergepay.core.wallet;

import com.vergepay.core.coins.Value;
import com.vergepay.core.pq.PqKeyChain;
import com.vergepay.core.pq.StealthPqClient;
import com.vergepay.core.pq.StealthPqProfile;
import com.vergepay.core.pq.VergeTransaction;
import com.vergepay.core.wallet.families.bitcoin.BitAddress;
import com.vergepay.core.wallet.families.bitcoin.BitSendRequest;
import com.vergepay.core.wallet.families.bitcoin.BitTransaction;
import org.bitcoinj.core.Coin;
import org.bitcoinj.core.Transaction;
import org.bitcoinj.core.TransactionOutput;
import org.bitcoinj.script.Script;
import org.spongycastle.crypto.params.KeyParameter;

import java.util.Arrays;

/** Testnet only. Performs no broadcast. All operations must run off the UI thread. */
public final class StealthPqWallet {
    public final String code;
    public final BitSendRequest review;
    public final boolean pending;

    private StealthPqWallet(String code, BitSendRequest review, boolean pending) {
        this.code = code;
        this.review = review;
        this.pending = pending;
    }

    public static StealthPqWallet prepare(WalletPocketHD account, KeyParameter key, String recipient,
                                           Value amount, boolean lookupOnly) throws Exception {
        StealthPqClient client = account.stealthClient();
        int tip = account.getLastBlockSeenHeight();
        BitSendRequest request;
        if (recipient != null) {
            if (lookupOnly) throw new IllegalArgumentException("Expected receive lookup");
            if (amount == null || !amount.isPositive()) throw new IllegalArgumentException("Invalid amount");
            StealthPqProfile.Payment payment = client.preparePayment(recipient, tip);
            request = BitSendRequest.to(BitAddress.fromPq(account.getCoinType(), payment.destination), amount);
            request.tx.getRawTransaction().addOutput(Coin.ZERO, new Script(payment.notice()));
        } else {
            PqKeyChain keys = account.pqKeyChain();
            if (keys == null) throw new IllegalStateException("Enable PQ receiving first");
            byte[] registration;
            try (StealthPqProfile profile = keys.openStealth(key == null ? null : key.getKey())) {
                registration = profile.registration();
                String code = client.receiveCode(profile, keys, tip);
                if (Thread.currentThread().isInterrupted() || account.pqKeyChain() != keys) throw new InterruptedException();
                if (keys.isEncrypted()) account.openPqDiscovery(key);
                if (code != null) {
                    return new StealthPqWallet(code, null, false);
                }
            }
            // Do not pay for registration twice while waiting for mining or index catch-up.
            for (BitTransaction tx : account.getTransactions().values()) {
                for (TransactionOutput output : tx.getOutputs(false)) {
                    if (output != null && Arrays.equals(registration, output.getScriptBytes())) {
                        return new StealthPqWallet(null, null, true);
                    }
                }
            }
            if (lookupOnly) return new StealthPqWallet(null, null, false);
            Transaction tx = VergeTransaction.create(account.getCoinType());
            tx.addOutput(Coin.ZERO, new Script(registration));
            request = new BitSendRequest(account.getCoinType());
            request.tx = new BitTransaction(tx);
        }
        if (!account.isStealthPqReady() || Thread.currentThread().isInterrupted()) throw new InterruptedException();
        request.aesKey = key;
        try {
            account.completeAndSignTx(request);
        } finally {
            request.aesKey = null;
        }
        return new StealthPqWallet(null, request, false);
    }
}
