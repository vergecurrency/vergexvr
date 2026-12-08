package com.vergepay.core.pq;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Verge wire encoding and Core BASE signature hashing; no SegWit serialization. */
public final class PqTransaction {
    public static final int POS_VERSION = 0x05475658;
    public static final long REPLAY_MARKER = 0x47565800L;
    public static final int MAX_BYTES = 1_000_000;
    public static final long MAX_MONEY = 16555000000L * 1_000_000L;
    public final int version;
    public final long timestamp;
    public final long lockTime;
    public final List<Input> inputs;
    public final List<Output> outputs;

    public static final class Input {
        private final byte[] wireHash;
        private final byte[] script;
        public final long index;
        public final long sequence;

        public Input(byte[] wireHash, long index, byte[] script, long sequence) {
            if (wireHash == null || wireHash.length != 32 || script == null || script.length > MAX_BYTES
                    || index < 0 || index > 0xffffffffL || sequence < 0 || sequence > 0xffffffffL) {
                throw new IllegalArgumentException("Invalid transaction input");
            }
            this.wireHash = wireHash.clone();
            this.index = index;
            this.script = script.clone();
            this.sequence = sequence;
        }

        public byte[] wireHash() { return wireHash.clone(); }
        public byte[] script() { return script.clone(); }
    }

    public static final class Output {
        public final long amount;
        private final byte[] script;

        public Output(long amount, byte[] script) {
            money(amount);
            if (script == null || script.length > MAX_BYTES) throw new IllegalArgumentException("Invalid output script");
            this.amount = amount;
            this.script = script.clone();
        }

        public byte[] script() { return script.clone(); }
    }

    public PqTransaction(int version, long timestamp, List<Input> inputs, List<Output> outputs, long lockTime) {
        if (timestamp < 0 || timestamp > 0xffffffffL || lockTime < 0 || lockTime > 0xffffffffL
                || inputs == null || outputs == null || inputs.size() > MAX_BYTES / 41 || outputs.size() > MAX_BYTES / 9) {
            throw new IllegalArgumentException("Invalid transaction envelope");
        }
        long size = 12 + (version == POS_VERSION ? 4 : 0)
                + compactSize(inputs.size()) + compactSize(outputs.size());
        long sum = 0;
        for (Input input : inputs) {
            if (input == null) throw new IllegalArgumentException("Null input");
            size += 40L + compactSize(input.script.length) + input.script.length;
        }
        for (Output output : outputs) {
            if (output == null || output.amount > MAX_MONEY - sum) throw new IllegalArgumentException("Invalid output total");
            sum += output.amount;
            size += 8L + compactSize(output.script.length) + output.script.length;
        }
        if (size > MAX_BYTES) throw new IllegalArgumentException("Oversized transaction");
        this.version = version;
        this.timestamp = timestamp;
        this.inputs = Collections.unmodifiableList(new ArrayList<>(inputs));
        this.outputs = Collections.unmodifiableList(new ArrayList<>(outputs));
        this.lockTime = lockTime;
    }

    public static PqTransaction parse(byte[] raw) {
        PqCodec.Reader input = new PqCodec.Reader(raw, MAX_BYTES);
        int version = (int) input.uint32();
        long timestamp = input.uint32();
        if (version == POS_VERSION && input.uint32() != REPLAY_MARKER) {
            throw new IllegalArgumentException("Invalid Verge replay marker");
        }
        int count = input.compact(input.remaining() / 41);
        List<Input> inputs = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            inputs.add(new Input(input.bytes(32), input.uint32(), input.vector(MAX_BYTES), input.uint32()));
        }
        count = input.compact(input.remaining() / 9);
        List<Output> outputs = new ArrayList<>(count);
        for (int i = 0; i < count; i++) outputs.add(new Output(input.int64(), input.vector(MAX_BYTES)));
        long lockTime = input.uint32();
        input.end();
        return new PqTransaction(version, timestamp, inputs, outputs, lockTime);
    }

    public byte[] serialize() {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        PqCodec.uint32(output, version & 0xffffffffL);
        PqCodec.uint32(output, timestamp);
        if (version == POS_VERSION) PqCodec.uint32(output, REPLAY_MARKER);
        PqCodec.compact(output, inputs.size());
        for (Input input : inputs) writeInput(output, input, input.script, input.sequence);
        PqCodec.compact(output, outputs.size());
        for (Output txout : outputs) writeOutput(output, txout.amount, txout.script);
        PqCodec.uint32(output, lockTime);
        return output.toByteArray();
    }

    public String txId() { return PqCodec.hex(PqCodec.reverse(PqCodec.hash256(serialize()))); }

    public PqTransaction withInputScript(int index, byte[] script) {
        List<Input> changed = new ArrayList<>(inputs);
        Input input = changed.get(index);
        changed.set(index, new Input(input.wireHash, input.index, script, input.sequence));
        return new PqTransaction(version, timestamp, changed, outputs, lockTime);
    }

    public byte[] signatureHash(int index, byte[] script, int hashType, PqNetwork network,
                                int activationHeight, boolean postPos) {
        if (index < 0 || index >= inputs.size() || script == null || script.length > MAX_BYTES
                || network == null || activationHeight < 0 || (postPos && version != POS_VERSION)
                || (postPos && (hashType & 0x40) == 0)) {
            throw new IllegalArgumentException("Invalid signing context");
        }
        int mode = hashType & 0x1f;
        if (hashType < 0 || hashType > 255 || mode < 1 || mode > 3 || (hashType & ~0xc3) != 0) {
            throw new IllegalArgumentException("Invalid signature hash type");
        }
        byte[] hash;
        if (mode == 3 && index >= outputs.size()) {
            hash = new byte[32];
            hash[0] = 1;
        } else {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            PqCodec.uint32(output, version & 0xffffffffL);
            PqCodec.uint32(output, timestamp);
            // Core CTransactionSignatureSerializer omits the wire replay marker.
            boolean anyoneCanPay = (hashType & 0x80) != 0;
            PqCodec.compact(output, anyoneCanPay ? 1 : inputs.size());
            byte[] scriptCode = withoutCodeSeparators(script);
            for (int i = 0; i < inputs.size(); i++) {
                if (anyoneCanPay && i != index) continue;
                Input input = inputs.get(i);
                long sequence = i != index && (mode == 2 || mode == 3) ? 0 : input.sequence;
                writeInput(output, input, i == index ? scriptCode : new byte[0], sequence);
            }
            int outputCount = mode == 2 ? 0 : (mode == 3 ? index + 1 : outputs.size());
            PqCodec.compact(output, outputCount);
            for (int i = 0; i < outputCount; i++) {
                if (mode == 3 && i != index) writeOutput(output, -1, new byte[0]);
                else writeOutput(output, outputs.get(i).amount, outputs.get(i).script);
            }
            PqCodec.uint32(output, lockTime);
            PqCodec.uint32(output, hashType);
            hash = PqCodec.hash256(output.toByteArray());
        }
        if (!postPos) return hash;
        ByteArrayOutputStream domain = new ByteArrayOutputStream();
        PqCodec.bytes(domain, PqDerivation.ascii("VergePoS/TxSignature/v1"));
        PqCodec.uint32(domain, network.id);
        PqCodec.uint32(domain, activationHeight);
        PqCodec.bytes(domain, hash);
        return PqCodec.hash256(domain.toByteArray());
    }

    public byte[] pqSignatureHash(int index, byte[] script, long amount, PqNetwork network,
                                  int activationHeight, boolean postPos) {
        money(amount);
        ByteArrayOutputStream domain = new ByteArrayOutputStream();
        PqCodec.vector(domain, PqDerivation.ascii(PqCrypto.TRANSACTION_CONTEXT));
        if (network == null) throw new IllegalArgumentException("Missing signing network");
        PqCodec.uint32(domain, network.id);
        // Core enables the network domain before PoS, but uses height zero until the fork.
        PqCodec.uint32(domain, postPos ? activationHeight : 0);
        PqCodec.int64(domain, amount);
        PqCodec.bytes(domain, signatureHash(index, script, postPos ? 0x41 : 1,
                network, activationHeight, postPos));
        return PqCodec.hash256(domain.toByteArray());
    }

    private static void writeInput(ByteArrayOutputStream output, Input input, byte[] script, long sequence) {
        PqCodec.bytes(output, input.wireHash);
        PqCodec.uint32(output, input.index);
        PqCodec.vector(output, script);
        PqCodec.uint32(output, sequence);
    }

    private static void writeOutput(ByteArrayOutputStream output, long amount, byte[] script) {
        PqCodec.int64(output, amount);
        PqCodec.vector(output, script);
    }

    private static void money(long amount) {
        if (amount < 0 || amount > MAX_MONEY) throw new IllegalArgumentException("Amount out of range");
    }

    private static int compactSize(int count) {
        return count < 253 ? 1 : (count <= 65535 ? 3 : 5);
    }

    private static byte[] withoutCodeSeparators(byte[] script) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        int cursor = 0;
        while (cursor < script.length) {
            int start = cursor;
            int opcode = script[cursor++] & 255;
            long size = opcode <= 75 ? opcode : 0;
            int lengthBytes = opcode == 76 ? 1 : (opcode == 77 ? 2 : (opcode == 78 ? 4 : 0));
            if (lengthBytes > script.length - cursor) throw new IllegalArgumentException("Truncated script push");
            for (int i = 0; i < lengthBytes; i++) size |= (script[cursor++] & 255L) << (8 * i);
            if (size > script.length - cursor) throw new IllegalArgumentException("Truncated script data");
            cursor += (int) size;
            if (opcode != 0xab) output.write(script, start, cursor - start);
        }
        return output.toByteArray();
    }
}
