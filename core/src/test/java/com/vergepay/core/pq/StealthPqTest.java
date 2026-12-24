package com.vergepay.core.pq;

import com.google.common.io.BaseEncoding;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutionException;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import static com.vergepay.core.pq.StealthPqFrame.SPQ;
import static com.vergepay.core.pq.StealthPqFrame.SPR;
import static org.junit.jupiter.api.Assertions.*;

class StealthPqTest {
    // Verge Core wallet_tests.cpp, stealthpq_mainnet_activation_and_payment.
    private static final String FIRST = "vergespqmainkOmUAAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8gISIjJCUmJygpKissLS4vMDEyMzQ1Njc4OTo7PD0-P0BXegtr";
    private static final String EARLY = "vergespqmainj-mUAAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8gISIjJCUmJygpKissLS4vMDEyMzQ1Njc4OTo7PD0-P0AG8TDX";
    private static final PqNetwork TEST = PqNetwork.TEST;
    private static final String ZERO = PqCodec.hex(new byte[32]);

    @Test void coreActivationVector() {
        try (StealthPqRecipient r = StealthPqRecipient.decode(PqNetwork.MAIN, FIRST)) {
            assertEquals(9759120, r.height);
            assertFalse(r.toString().contains(FIRST));
        }
        assertThrows(IllegalArgumentException.class, () -> StealthPqRecipient.decode(TEST, FIRST));
        for (String bad : Arrays.asList(EARLY, FIRST.substring(0, 107) + "x", FIRST + "=", FIRST.toUpperCase())) {
            assertThrows(IllegalArgumentException.class, () -> StealthPqRecipient.decode(PqNetwork.MAIN, bad));
        }
    }

    @Test void canonicalFramesAndNativeDestination() {
        for (StealthPqFrame kind : StealthPqFrame.values()) {
            byte[] payload = new byte[kind.payloadSize];
            Arrays.fill(payload, (byte) 0xab);
            byte[] script = kind.script(payload);
            assertEquals(kind == SPR ? 4186 : 1101, script.length);
            assertEquals(kind == SPR ? "6a04535052014d0802" : "6a04535051014d0802",
                    PqCodec.hex(Arrays.copyOf(script, 9)));
            assertArrayEquals(payload, kind.payload(script));
            int tail = 6 + 523 * (kind == SPR ? 7 : 2);
            assertEquals(kind == SPR ? "4d0402" : "30", PqCodec.hex(
                    Arrays.copyOfRange(script, tail, tail + (kind == SPR ? 3 : 1))));
            script[tail]++;
            assertNull(kind.payload(script));
            assertNull(kind.payload(Arrays.copyOf(script, script.length - 1)));
        }
        byte[] key = new byte[32];
        key[0] = 1;
        PqTransaction.Output notice = new PqTransaction.Output(0, SPQ.script(new byte[1088]));
        byte[] dest = new PqAddress(TEST, key, false).script();
        assertTrue(SPQ.matches(TEST, tx(notice, new PqTransaction.Output(1, dest))));
        assertFalse(SPQ.matches(TEST, tx(notice, new PqTransaction.Output(0, dest))));
        assertFalse(SPQ.matches(TEST, tx(notice, new PqTransaction.Output(1, new PqAddress(TEST, key, true).script()))));
        assertFalse(SPQ.matches(TEST, tx(notice)));
    }

    private static PqTransaction tx(PqTransaction.Output... outputs) {
        return new PqTransaction(1, 42, Collections.singletonList(
                new PqTransaction.Input(new byte[32], 0, new byte[0], 0xffffffffL)), Arrays.asList(outputs), 0);
    }

    private static JSONObject page(String anchor, JSONArray entries) {
        return new JSONObject().put("kind", "SPR").put("start", 125).put("end", 125)
                .put("block_hash", anchor).put("transactions", entries).put("next", JSONObject.NULL);
    }

    private static JSONObject row(String txId) {
        return new JSONObject().put("tx_hash", txId).put("height", 125);
    }

    @Test void pagesStayBoundToTheRange() {
        StealthPqIndex.Query query = new StealthPqIndex.Query(SPR, 125, 125);
        assertThrows(IllegalArgumentException.class, () -> new StealthPqIndex.Query(SPQ, 1, 4097));
        assertThrows(IllegalArgumentException.class, () -> query.parse(PqNetwork.MAIN, page(ZERO, new JSONArray())));
        JSONObject res = page(ZERO, new JSONArray());
        assertNull(query.parse(TEST, res).next);
        res.remove("next");
        assertThrows(IllegalArgumentException.class, () -> query.parse(TEST, res));
        res.put("next", 130);
        assertThrows(IllegalArgumentException.class, () -> query.parse(TEST, res));
        for (int i = 0; i < 64; i++) res.getJSONArray("transactions").put(row(String.format("%064x", i)));
        StealthPqIndex.Query more = query.parse(TEST, res).next;
        assertEquals(130, more.cursor);
        assertThrows(IllegalArgumentException.class, () -> more.parse(TEST, res));
        JSONObject last = page(ZERO, new JSONArray().put(row(String.format("%064x", 64))));
        assertEquals(1, more.parse(TEST, last).entries.size());
        last.put("block_hash", String.format("%064x", 1));
        assertThrows(IllegalArgumentException.class, () -> more.parse(TEST, last));
        last.put("block_hash", ZERO).put("end", 126);
        assertThrows(IllegalArgumentException.class, () -> more.parse(TEST, last));
        last.put("end", 125).put("transactions", new JSONArray().put(row(ZERO)).put(row(ZERO)));
        assertThrows(IllegalArgumentException.class, () -> more.parse(TEST, last));
    }

    // Public synthetic fixture, never a real receiving profile.
    private static byte[] record(byte[] key, String domain) throws Exception {
        byte[] nonce = new byte[12];
        byte[] plain = new byte[4128];
        plain[2944] = 7;
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        cipher.updateAAD(domain.getBytes(StandardCharsets.US_ASCII));
        ByteArrayOutputStream record = new ByteArrayOutputStream();
        record.write(nonce);
        record.write(cipher.doFinal(plain));
        return SPR.script(record.toByteArray());
    }

    private static String code(byte[] key, byte[] script) throws Exception {
        String prefix = "vergetestspq";
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        bytes.write(prefix.getBytes(StandardCharsets.US_ASCII));
        PqCodec.uint32(bytes, 125);
        bytes.write(key);
        bytes.write(PqCodec.sha256(script));
        bytes.write(PqCodec.sha256(bytes.toByteArray()), 0, 4);
        return prefix + BaseEncoding.base64Url().omitPadding().encode(bytes.toByteArray(), 12, 72);
    }

    @Test void lookupChecksDestinationLocallyAfterProof() throws Exception {
        byte[] key = new byte[32];
        key[0] = 42;
        byte[] script = record(key, "Verge StealthPQ test registration");
        String code = code(key, script);
        PqTransaction tx = tx(new PqTransaction.Output(0, script));
        byte[] header = new byte[80];
        byte[] pair = new byte[64];
        System.arraycopy(PqCodec.hash256(tx.serialize()), 0, pair, 32, 32);
        System.arraycopy(PqCodec.hash256(pair), 0, header, 36, 32);
        JSONObject page = page(StealthPqIndex.blockHash(header), new JSONArray().put(row(tx.txId())));
        JSONObject proof = new JSONObject().put("block_height", 125).put("pos", 1)
                .put("merkle", new JSONArray().put(ZERO));
        List<String> calls = new ArrayList<>();
        StealthPqClient client = new StealthPqClient(TEST, call -> {
            assertFalse(call.toString().contains(code));
            calls.add(call.getMethod());
            switch (call.getMethod()) {
                case "blockchain.verge.stealthpq.get":
                    assertEquals("[\"SPR\",125,125,0]", call.getParams().toString());
                    return page;
                case "blockchain.transaction.get":
                    assertEquals(tx.txId(), call.getParams().getString(0));
                    return PqCodec.hex(tx.serialize());
                case "blockchain.transaction.get_merkle":
                    assertEquals(tx.txId(), call.getParams().getString(0));
                    assertEquals(125, call.getParams().getInt(1));
                    return proof;
                default: throw new AssertionError(call.getMethod());
            }
        }, Runnable::run);
        try (StealthPqRecipient recipient = StealthPqRecipient.decode(TEST, code)) {
            StealthPqRecipient.Profile profile = client.resolve(recipient, header).get();
            assertEquals(3, calls.size());
            assertEquals(7, profile.scanPublicKey()[0]);
            assertEquals(2944, profile.packedMaster().length);
            assertFalse(profile.prerelease);
            proof.put("pos", 0);
            assertThrows(ExecutionException.class, () -> client.resolve(recipient, header).get());
            proof.put("pos", 3);
            assertThrows(ExecutionException.class, () -> client.resolve(recipient, header).get());
            proof.put("pos", 1);
            header[0]++;
            assertThrows(ExecutionException.class, () -> client.resolve(recipient, header).get());
            header[0]--;
            page.put("transactions", new JSONArray().put(row(ZERO)));
            assertThrows(ExecutionException.class, () -> client.resolve(recipient, header).get());
        }
    }

    @Test void rejectsUnauthenticatedOrUnrelatedRegistration() throws Exception {
        byte[] key = new byte[32];
        key[0] = 1;
        byte[] script = record(key, "Verge test SPQ record v1");
        try (StealthPqRecipient recipient = StealthPqRecipient.decode(TEST, code(key, script))) {
            assertTrue(recipient.match(tx(new PqTransaction.Output(0, script))).prerelease);
            assertNull(recipient.match(tx(new PqTransaction.Output(1, script))));
            script[18]++;
            assertNull(recipient.match(tx(new PqTransaction.Output(0, script))));
        }
        try (StealthPqRecipient forged = StealthPqRecipient.decode(TEST, code(key, script))) {
            assertThrows(java.security.GeneralSecurityException.class,
                    () -> forged.match(tx(new PqTransaction.Output(0, script))));
        }
    }

    @Test void proofOfStakeHeaderUsesFullHeader() throws Exception {
        byte[] pos = new byte[112];
        pos[1] = (byte) 0x80;
        pos[111] = 1;
        assertEquals(PqCodec.hex(PqCodec.reverse(PqCodec.hash256(pos))), StealthPqIndex.blockHash(pos));
        pos[72] = 1;
        assertThrows(IllegalArgumentException.class, () -> StealthPqIndex.blockHash(pos));
    }
}
