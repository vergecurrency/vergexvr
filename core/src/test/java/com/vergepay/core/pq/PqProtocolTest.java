package com.vergepay.core.pq;

import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

public class PqProtocolTest {
    private JSONObject features(PqNetwork network) {
        JSONObject pq = new JSONObject().put("available", true).put("schema_version", 1)
                .put("network_id", network.id).put("genesis_hash", network.genesisHash)
                .put("atomic_units_per_coin", 1_000_000)
                .put("activation", new JSONObject().put("pq_spending_height", network.preparationHeight)
                        .put("pos_height", network.activationHeight))
                .put("addresses", new JSONObject().put("encoding", "bech32m").put("hrp", network.hrp)
                        .put("has_witness_version", false).put("key_id_bytes", 32))
                .put("headers", new JSONObject().put("pow_bytes", 80).put("pos_bytes", 112)
                        .put("pos_version_bit", 32768).put("pos_discriminator_nbits", 0))
                .put("transactions", new JSONObject().put("timestamp", true).put("segwit", false)
                        .put("pos_version", PqTransaction.POS_VERSION).put("pos_replay_marker", PqTransaction.REPLAY_MARKER)
                        .put("pos_sighash_flag", 0x40))
                .put("signing", new JSONObject().put("algorithm", "ML-DSA-44").put("backend_available", true)
                        .put("key_id_hash", "sha256d").put("key_id_domain", PqCrypto.KEY_ID_DOMAIN)
                        .put("transaction_context", PqCrypto.TRANSACTION_CONTEXT)
                        .put("pos_replay_domain", "VergePoS/TxSignature/v1").put("key_seed_bytes", 32)
                        .put("public_key_bytes", 1312).put("signature_bytes", 2420));
        return new JSONObject().put("genesis_hash", network.genesisHash).put("verge", pq);
    }

    @Test public void stealthIndexIsOptionalAndBoundToNetwork() {
        JSONObject response = features(PqNetwork.TEST);
        assertFalse(PqProtocol.supportsStealthPq(PqNetwork.TEST, response));
        JSONObject index = new JSONObject().put("version", 1).put("from_height", 1)
                .put("through_height", 9001).put("max_blocks", 4096).put("page_size", 64);
        response.getJSONObject("verge").put("stealthpq", index);
        assertTrue(PqProtocol.supportsStealthPq(PqNetwork.TEST, response));
        assertFalse(PqProtocol.supportsStealthPq(PqNetwork.MAIN, response));
        index.put("page_size", "64");
        assertFalse(PqProtocol.supportsStealthPq(PqNetwork.TEST, response));
        assertTrue(PqProtocol.supports(PqNetwork.TEST, response));
    }

    @Test public void profilesAreConfirmedNotNegotiatedByServer() {
        for (PqNetwork network : PqNetwork.values()) {
            assertTrue(PqProtocol.supports(network, features(network)));
            assertFalse(PqProtocol.supports(network, new JSONObject()));
            JSONObject bad = features(network);
            bad.getJSONObject("verge").getJSONObject("signing").put("algorithm", "another algorithm");
            assertFalse(PqProtocol.supports(network, bad));
            bad = features(network);
            bad.getJSONObject("verge").getJSONObject("activation").put("pos_height", network.activationHeight - 1);
            assertFalse(PqProtocol.supports(network, bad));
            bad = features(network);
            bad.getJSONObject("verge").put("network_id", Integer.toString(network.id));
            assertFalse(PqProtocol.supports(network, bad));
            bad = features(network);
            bad.put("genesis_hash", "00");
            assertFalse(PqProtocol.supports(network, bad));
        }
    }

    @Test public void historicalPowMarkerDoesNotBecomeAPosHeader() {
        for (int algorithm = 0; algorithm < 5; algorithm++) {
            byte[] header = new byte[80];
            header[1] = (byte) 0x80;
            header[0] = (byte) (algorithm << 1);
            header[75] = 0x1e;
            assertDoesNotThrow(() -> PqProtocol.checkHeader(header));
        }
        byte[] pos = new byte[112];
        pos[1] = (byte) 0x80;
        assertDoesNotThrow(() -> PqProtocol.checkHeader(pos));
        pos[76] = 1;
        assertThrows(IllegalArgumentException.class, () -> PqProtocol.checkHeader(pos));
        assertThrows(IllegalArgumentException.class, () -> PqProtocol.checkHeader(new byte[79]));
    }
}
