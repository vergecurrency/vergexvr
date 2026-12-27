package com.vergepay.core.pq;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Test-only bridge for Core to verify Java keys and signatures; fixed PUBLIC test seed. */
public final class PqInteropFixture {
    public static void main(String[] args) throws Exception {
        ByteArrayOutputStream input = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int read;
        while ((read = System.in.read(buffer)) != -1) {
            if (input.size() + read > 2_100_000) throw new IllegalArgumentException("Oversized fixture request");
            input.write(buffer, 0, read);
        }
        JSONObject request = new JSONObject(new String(input.toByteArray(), StandardCharsets.UTF_8));
        int networkId = request.getInt("network_id");
        if (networkId < 1 || networkId > 3) throw new IllegalArgumentException("Invalid test network");
        PqNetwork network = PqNetwork.values()[networkId - 1];
        byte[] publicBip39Seed = PqCodec.unhex("035895f2f481b1b0f01fcf8c289c794660b289981a78f8106447707fdd9666ca06da5a9a565181599b79f53b844d8a71dd9f439c52a3d7b3e8a79c906ac845fa");
        byte[] account = PqDerivation.accountSeed(publicBip39Seed, network, 0);
        byte[] seed = PqDerivation.keySeed(account, 0, 0);
        try {
            byte[] publicKey = PqCrypto.publicKey(seed);
            PqAddress address = new PqAddress(network, PqCrypto.keyId(publicKey), false);
            JSONObject result = new JSONObject();
            result.put("address", address.toString());
            result.put("script", PqCodec.hex(address.script()));
            result.put("public_key", PqCodec.hex(publicKey));
            if (request.has("features")) {
                result.put("capabilities_supported", PqProtocol.supports(network, request.getJSONObject("features")));
            }
            if (request.has("raw_tx")) {
                PqTransaction transaction = PqTransaction.parse(PqCodec.unhex(request.getString("raw_tx")));
                int index = request.optInt("input_index", 0);
                boolean postPos = request.getBoolean("post_pos");
                byte[] digest = transaction.pqSignatureHash(index, address.script(), request.getLong("amount"),
                        network, request.getInt("activation_height"), postPos);
                byte[] signature = PqCrypto.signHash(seed, digest);
                if (!PqCrypto.verifyHash(publicKey, digest, signature)) throw new IllegalStateException("Signing self-check failed");
                PqTransaction signed = transaction.withInputScript(index,
                        PqCrypto.scriptSig(signature, publicKey, postPos ? 0x41 : 1));
                result.put("digest", PqCodec.hex(digest));
                result.put("raw_tx", PqCodec.hex(signed.serialize()));
                result.put("txid", signed.txId());
            }
            System.out.println("PQ_INTEROP_RESULT " + result);
        } finally {
            Arrays.fill(seed, (byte) 0);
            Arrays.fill(account, (byte) 0);
            Arrays.fill(publicBip39Seed, (byte) 0);
        }
    }
}
