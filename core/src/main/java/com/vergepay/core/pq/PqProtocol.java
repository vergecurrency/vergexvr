package com.vergepay.core.pq;

import org.json.JSONObject;

/** Capability data confirms a locally pinned profile; it never negotiates cryptography. */
public final class PqProtocol {
    private PqProtocol() { }

    public static boolean supports(PqNetwork network, JSONObject features) {
        if (network == null || features == null) return false;
        try {
            if (!network.genesisHash.equals(features.getString("genesis_hash"))) return false;
            JSONObject pq = features.getJSONObject("verge");
            if (!Boolean.TRUE.equals(pq.get("available"))) return false;
            integer(pq, "schema_version", 1);
            integer(pq, "network_id", network.id);
            integer(pq, "atomic_units_per_coin", 1_000_000);
            if (!network.genesisHash.equals(pq.getString("genesis_hash"))) return false;
            JSONObject activation = pq.getJSONObject("activation");
            integer(activation, "pq_spending_height", network.preparationHeight);
            integer(activation, "pos_height", network.activationHeight);
            JSONObject addresses = pq.getJSONObject("addresses");
            if (!"bech32m".equals(addresses.getString("encoding"))
                    || !network.hrp.equals(addresses.getString("hrp"))
                    || !Boolean.FALSE.equals(addresses.get("has_witness_version"))) return false;
            integer(addresses, "key_id_bytes", 32);
            JSONObject headers = pq.getJSONObject("headers");
            integer(headers, "pow_bytes", 80);
            integer(headers, "pos_bytes", 112);
            integer(headers, "pos_version_bit", 32768);
            integer(headers, "pos_discriminator_nbits", 0);
            JSONObject transactions = pq.getJSONObject("transactions");
            if (!Boolean.TRUE.equals(transactions.get("timestamp"))
                    || !Boolean.FALSE.equals(transactions.get("segwit"))) return false;
            integer(transactions, "pos_version", PqTransaction.POS_VERSION);
            integer(transactions, "pos_replay_marker", PqTransaction.REPLAY_MARKER);
            integer(transactions, "pos_sighash_flag", 0x40);
            JSONObject signing = pq.getJSONObject("signing");
            if (!"ML-DSA-44".equals(signing.getString("algorithm"))
                    || !Boolean.TRUE.equals(signing.get("backend_available"))
                    || !"sha256d".equals(signing.getString("key_id_hash"))
                    || !PqCrypto.KEY_ID_DOMAIN.equals(signing.getString("key_id_domain"))
                    || !PqCrypto.TRANSACTION_CONTEXT.equals(signing.getString("transaction_context"))
                    || !"VergePoS/TxSignature/v1".equals(signing.getString("pos_replay_domain"))) return false;
            integer(signing, "key_seed_bytes", 32);
            integer(signing, "public_key_bytes", PqCrypto.PUBLIC_KEY_BYTES);
            integer(signing, "signature_bytes", PqCrypto.SIGNATURE_BYTES);
            return true;
        } catch (Exception invalid) {
            return false;
        }
    }

    public static boolean supportsStealthPq(PqNetwork network, JSONObject features) {
        if (!supports(network, features)) return false;
        try {
            JSONObject index = features.getJSONObject("verge").getJSONObject("stealthpq");
            integer(index, "version", 1);
            integer(index, "from_height", network.preparationHeight);
            integer(index, "max_blocks", StealthPqIndex.MAX_BLOCKS);
            integer(index, "page_size", StealthPqIndex.PAGE_SIZE);
            // The advertised tip is a snapshot, not a permanent limit on later scans.
            long tip = number(index, "through_height");
            return tip >= 0 && tip <= Integer.MAX_VALUE;
        } catch (Exception invalid) {
            return false;
        }
    }

    static long number(JSONObject object, String name) {
        Object value = object.opt(name);
        if (!(value instanceof Integer || value instanceof Long)) {
            throw new IllegalArgumentException("Expected integer PQ parameter");
        }
        return ((Number) value).longValue();
    }

    private static void integer(JSONObject object, String name, long expected) {
        if (number(object, name) != expected) {
            throw new IllegalArgumentException("Unsupported PQ parameter");
        }
    }

    public static void checkHeader(byte[] bytes) {
        if (bytes == null || bytes.length < 80) throw new IllegalArgumentException("Truncated Verge header");
        boolean pos = (bytes[1] & 0x80) != 0
                && bytes[72] == 0 && bytes[73] == 0 && bytes[74] == 0 && bytes[75] == 0;
        if (bytes.length != (pos ? 112 : 80)) throw new IllegalArgumentException("Incorrect Verge header length");
        if (pos && (bytes[76] != 0 || bytes[77] != 0 || bytes[78] != 0 || bytes[79] != 0)) {
            throw new IllegalArgumentException("Incorrect Verge PoS nonce");
        }
    }
}
