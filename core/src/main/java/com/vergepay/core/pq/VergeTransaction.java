package com.vergepay.core.pq;

import com.vergepay.core.coins.CoinType;
import org.bitcoinj.core.Coin;
import org.bitcoinj.core.ECKey;
import org.bitcoinj.core.Sha256Hash;
import org.bitcoinj.core.Transaction;
import org.bitcoinj.core.TransactionInput;
import org.bitcoinj.core.TransactionOutput;
import org.bitcoinj.crypto.TransactionSignature;
import org.bitcoinj.script.Script;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/** Focused adapter for Verge timestamp/replay wire formats and Core signature domains. */
public final class VergeTransaction extends Transaction {
    private final PqNetwork network;

    public VergeTransaction(CoinType type) {
        super(type);
        network = PqNetwork.forCoinId(type.getId());
        if (network == null) throw new IllegalArgumentException("Not a supported Verge network");
    }

    public VergeTransaction(CoinType type, byte[] raw) {
        this(type);
        PqTransaction parsed = PqTransaction.parse(raw);
        setVersion(parsed.version & 0xffffffffL);
        setTime(parsed.timestamp);
        setLockTime(parsed.lockTime);
        for (PqTransaction.Input input : parsed.inputs) {
            TransactionInput added = addInput(new Sha256Hash(PqCodec.reverse(input.wireHash())),
                    input.index, new Script(input.script()));
            added.setSequenceNumber(input.sequence);
        }
        for (PqTransaction.Output output : parsed.outputs) {
            addOutput(Coin.valueOf(output.amount), new Script(output.script()));
        }
    }

    public static Transaction create(CoinType type) {
        return PqNetwork.forCoinId(type.getId()) == null ? new Transaction(type) : new VergeTransaction(type);
    }

    public static Transaction parse(CoinType type, byte[] raw) {
        return PqNetwork.forCoinId(type.getId()) == null ? new Transaction(type, raw) : new VergeTransaction(type, raw);
    }

    public PqTransaction toPqTransaction() {
        List<PqTransaction.Input> inputs = new ArrayList<>();
        for (TransactionInput input : getInputs()) {
            inputs.add(new PqTransaction.Input(PqCodec.reverse(input.getOutpoint().getHash().getBytes()),
                    input.getOutpoint().getIndex(), input.getScriptBytes(), input.getSequenceNumber()));
        }
        List<PqTransaction.Output> outputs = new ArrayList<>();
        for (TransactionOutput output : getOutputs()) {
            outputs.add(new PqTransaction.Output(output.getValue().value, output.getScriptBytes()));
        }
        return new PqTransaction((int) getVersion(), getTime(), inputs, outputs, getLockTime());
    }

    public boolean isPostPos() { return (int) getVersion() == PqTransaction.POS_VERSION; }

    @Override public TransactionOutput addOutput(Coin amount, Script script) {
        return addOutput(new VergeTransactionOutput(getParams(), this, amount, script.getProgram()));
    }

    @Override protected void bitcoinSerializeToStream(OutputStream stream) throws IOException {
        stream.write(toPqTransaction().serialize());
    }

    @Override protected void bitcoinSerializeToStream(OutputStream stream, boolean includeTime) throws IOException {
        // Core Verge txids and wire messages always commit nTime; only the explicit sighash codec varies.
        bitcoinSerializeToStream(stream);
    }

    @Override public synchronized Sha256Hash hashForSignature(int input, byte[] script, byte flags) {
        return new Sha256Hash(toPqTransaction().signatureHash(input, script, flags & 255,
                network, network.activationHeight, isPostPos()));
    }

    @Override public synchronized Sha256Hash hashForSignature(int input, byte[] script, SigHash mode, boolean anyone) {
        return hashForSignature(input, script, (byte) (TransactionSignature.calcSigHashValue(mode, anyone)
                | (isPostPos() ? 0x40 : 0)));
    }

    @Override public synchronized Sha256Hash hashForSignature(int input, Script script, SigHash mode, boolean anyone) {
        return hashForSignature(input, script.getProgram(), mode, anyone);
    }

    @Override public synchronized TransactionSignature calculateSignature(int input, ECKey key,
            byte[] script, SigHash mode, boolean anyone) {
        int flags = TransactionSignature.calcSigHashValue(mode, anyone) | (isPostPos() ? 0x40 : 0);
        ECKey.ECDSASignature signature = key.sign(hashForSignature(input, script, (byte) flags));
        return new TransactionSignature(signature.r, signature.s, flags);
    }

    @Override public synchronized TransactionSignature calculateSignature(int input, ECKey key,
            Script script, SigHash mode, boolean anyone) {
        return calculateSignature(input, key, script.getProgram(), mode, anyone);
    }
}
