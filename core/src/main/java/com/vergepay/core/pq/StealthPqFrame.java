package com.vergepay.core.pq;

/** Core script/stealthpq.h: v1 registration records and payment notices. */
public enum StealthPqFrame {
    SPR('R', 4156, 4186), SPQ('Q', 1088, 1101);

    private final char tag;
    public final int payloadSize;
    private final int scriptSize;

    StealthPqFrame(char tag, int payloadSize, int scriptSize) {
        this.tag = tag;
        this.payloadSize = payloadSize;
        this.scriptSize = scriptSize;
    }

    public byte[] script(byte[] payload) {
        if (payload == null || payload.length != payloadSize) {
            throw new IllegalArgumentException("Invalid StealthPQ payload size");
        }
        byte[] script = new byte[scriptSize];
        script[0] = 0x6a;
        script[1] = 4;
        script[2] = 'S';
        script[3] = 'P';
        script[4] = (byte) tag;
        script[5] = 1;
        int pos = 6;
        for (int offset = 0; offset < payloadSize; offset += 520) {
            int count = Math.min(520, payloadSize - offset);
            if (count > 255) script[pos++] = 0x4d;
            script[pos++] = (byte) count;
            if (count > 255) script[pos++] = (byte) (count >>> 8);
            System.arraycopy(payload, offset, script, pos, count);
            pos += count;
        }
        return script;
    }

    /** Returns null for unrelated scripts, including noncanonical data pushes. */
    public byte[] payload(byte[] script) {
        if (script == null || script.length != scriptSize || script[0] != 0x6a || script[1] != 4
                || script[2] != 'S' || script[3] != 'P' || script[4] != tag || script[5] != 1) return null;
        byte[] data = new byte[payloadSize];
        int pos = 6;
        for (int offset = 0; offset < payloadSize; offset += 520) {
            int count = Math.min(520, payloadSize - offset);
            if (count > 255 && script[pos++] != 0x4d) return null;
            if ((script[pos++] & 255) != (count & 255)) return null;
            if (count > 255 && script[pos++] != count >>> 8) return null;
            System.arraycopy(script, pos, data, offset, count);
            pos += count;
        }
        return data;
    }

    public boolean matches(PqNetwork network, PqTransaction tx) {
        boolean frame = false, destination = false;
        for (PqTransaction.Output output : tx.outputs) {
            byte[] script = output.script();
            if (output.amount == 0) {
                if (payload(script) != null) frame = true;
            } else if (this == SPQ && script.length == 35 && script[0] == 0x53) {
                try {
                    PqAddress.fromScript(network, script);
                    destination = true;
                } catch (IllegalArgumentException ignored) {
                    // A separate output may be the real payment.
                }
            }
        }
        return frame && (this == SPR || destination);
    }
}
