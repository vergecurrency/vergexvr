package com.vergepay.core.pq;

import com.lambdaworks.crypto.SCrypt;

import org.json.JSONArray;
import org.json.JSONObject;

import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Strict response validation. An inclusion proof does not prove the index is complete. */
public final class StealthPqIndex {
    static final int PAGE_SIZE = 64;
    public static final int MAX_BLOCKS = 4096;
    private static final long TX_NUMBER_LIMIT = 1L << 40;

    private StealthPqIndex() { }

    public static final class Query {
        public final StealthPqFrame kind;
        public final int start, end;
        public final long cursor;
        private final String anchor;
        private final int minimum;

        public Query(StealthPqFrame kind, int start, int end) {
            this(kind, start, end, 0, null, start);
        }

        private Query(StealthPqFrame kind, int start, int end, long cursor, String anchor, int minimum) {
            require(kind != null && start > 0 && start <= end && end - start < MAX_BLOCKS);
            this.kind = kind;
            this.start = start;
            this.end = end;
            this.cursor = cursor;
            this.anchor = anchor;
            this.minimum = minimum;
        }

        Page parse(PqNetwork network, JSONObject response) {
            require(start >= network.preparationHeight && response != null);
            require(kind.name().equals(response.opt("kind")) && PqProtocol.number(response, "start") == start
                    && PqProtocol.number(response, "end") == end);
            String hash = hash(response.opt("block_hash"));
            require(anchor == null || anchor.equals(hash));
            JSONArray rows = response.optJSONArray("transactions");
            require(rows != null && rows.length() <= PAGE_SIZE);
            Set<String> seen = new HashSet<>();
            List<Entry> entries = new ArrayList<>();
            int previous = minimum;
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                require(row != null);
                long height = PqProtocol.number(row, "height");
                String txid = hash(row.opt("tx_hash"));
                require(height >= previous && height <= end && seen.add(txid));
                previous = (int) height;
                entries.add(new Entry(network, kind, txid, previous, previous == end ? hash : null));
            }
            Query next = null;
            if (response.opt("next") != JSONObject.NULL) {
                long number = PqProtocol.number(response, "next");
                require(rows.length() == PAGE_SIZE && number > cursor && number < TX_NUMBER_LIMIT);
                next = new Query(kind, start, end, number, hash, previous);
            }
            require(cursor == 0 || !entries.isEmpty());
            return new Page(entries, hash, next);
        }
    }

    public static final class Page {
        public final List<Entry> entries;
        public final String blockHash;
        public final Query next;

        private Page(List<Entry> entries, String blockHash, Query next) {
            this.entries = Collections.unmodifiableList(entries);
            this.blockHash = blockHash;
            this.next = next;
        }
    }

    public static final class Entry {
        public final PqNetwork network;
        public final StealthPqFrame kind;
        public final String txId;
        public final int height;
        private final String anchor;

        private Entry(PqNetwork network, StealthPqFrame kind, String txId, int height, String anchor) {
            this.network = network;
            this.kind = kind;
            this.txId = txId;
            this.height = height;
            this.anchor = anchor;
        }

        /** The caller must still establish trust in the supplied block header. */
        PqTransaction verify(String rawHex, JSONObject proof, byte[] header) throws GeneralSecurityException {
            PqProtocol.checkHeader(header);
            if (anchor != null) require(anchor.equals(blockHash(header)));
            require(rawHex != null && rawHex.length() <= 2 * PqTransaction.MAX_BYTES);
            PqTransaction tx = PqTransaction.parse(PqCodec.unhex(rawHex));
            require(!tx.inputs.isEmpty() && txId.equals(tx.txId()) && kind.matches(network, tx));
            require(proof != null && PqProtocol.number(proof, "block_height") == height);
            long position = PqProtocol.number(proof, "pos");
            JSONArray branch = proof.optJSONArray("merkle");
            require(position >= 0 && branch != null && branch.length() <= 32);
            byte[] node = PqCodec.reverse(PqCodec.unhex(txId));
            byte[] pair = new byte[64];
            for (int i = 0; i < branch.length(); i++) {
                byte[] sibling = PqCodec.reverse(PqCodec.unhex(hash(branch.opt(i))));
                int offset = (int) (position & 1) * 32;
                System.arraycopy(node, 0, pair, offset, 32);
                System.arraycopy(sibling, 0, pair, 32 - offset, 32);
                node = PqCodec.hash256(pair);
                position >>>= 1;
            }
            require(position == 0 && Arrays.equals(node, Arrays.copyOfRange(header, 36, 68)));
            return tx;
        }
    }

    static String blockHash(byte[] header) throws GeneralSecurityException {
        PqProtocol.checkHeader(header);
        byte[] digest = header.length == 112 ? PqCodec.hash256(header)
                : SCrypt.scrypt(header, header, 1024, 1, 1, 32);
        return PqCodec.hex(PqCodec.reverse(digest));
    }

    private static String hash(Object value) {
        require(value instanceof String && ((String) value).length() == 64);
        String hex = (String) value;
        require(PqCodec.hex(PqCodec.unhex(hex)).equals(hex));
        return hex;
    }

    private static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException("Invalid or inconsistent StealthPQ response");
    }
}
