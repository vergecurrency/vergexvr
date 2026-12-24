package com.vergepay.core.pq;

import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.vergepay.stratumj.messages.CallMessage;

import org.json.JSONObject;

import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Executor;

/**
 * Read-only, connection-scoped discovery. Supply a background executor that is
 * independent of the transport, UI and connection scheduler. RPCs are bounded
 * by the transport; all parsing, proof checks and matching run on the worker.
 */
public final class StealthPqClient {
    public interface Rpc {
        Object request(CallMessage call) throws Exception;
    }

    private final PqNetwork network;
    private final Rpc rpc;
    private final Executor worker;

    public StealthPqClient(PqNetwork network, Rpc rpc, Executor worker) {
        if (network == null || rpc == null || worker == null) throw new IllegalArgumentException();
        this.network = network;
        this.rpc = rpc;
        this.worker = worker;
    }

    public ListenableFuture<StealthPqIndex.Page> page(StealthPqIndex.Query query) {
        return Futures.submit(() -> load(query), worker);
    }

    // Same-server headers check consistency, not independent consensus. Testnet only.
    private byte[] testHeader(int height) throws Exception {
        if (network != PqNetwork.TEST || height < network.preparationHeight) throw new IllegalArgumentException();
        Object value = rpc.request(new CallMessage("blockchain.block.header", height));
        if (!(value instanceof String)) throw new IOException("Missing block header");
        byte[] header = PqCodec.unhex((String) value);
        PqProtocol.checkHeader(header);
        return header;
    }

    /** Blocking operations for the wallet's background worker, never a network callback. */
    public StealthPqProfile.Payment preparePayment(String code, int tip) throws Exception {
        try (StealthPqRecipient recipient = StealthPqRecipient.decode(PqNetwork.TEST, code)) {
            if (recipient.height > tip) throw new IOException("Registration not yet confirmed");
            return StealthPqProfile.payment(resolve(recipient, testHeader(recipient.height)).get());
        }
    }

    public String scan(StealthPqProfile profile, PqKeyChain keys, int tip, int hint) throws Exception {
        if (network != PqNetwork.TEST || keys.network != network || tip < network.activationHeight) {
            throw new IllegalStateException("StealthPQ unavailable");
        }
        String code = null;
        int height = 0;
        // A local height is a hint only; verify it on every scan. Fall back to seed recovery.
        for (int end = hint > 0 && hint <= tip ? hint : tip; end > 0 && code == null;) {
            boolean hinted = hint > 0 && hint <= tip;
            int start = hinted ? end : Math.max(1, end - StealthPqIndex.MAX_BLOCKS + 1);
            StealthPqIndex.Query q = new StealthPqIndex.Query(StealthPqFrame.SPR, start, end);
            while (q != null && code == null) {
                StealthPqIndex.Page page = checkedPage(q);
                for (StealthPqIndex.Entry entry : page.entries) {
                    PqTransaction tx = fetch(entry, testHeader(entry.height));
                    code = profile.checkedCode(entry.height, tx);
                    if (code != null) {
                        height = entry.height;
                        break;
                    }
                }
                q = page.next;
            }
            end = hinted ? tip : start - 1;
            hint = 0;
        }
        if (code == null) return null;
        for (int start = height; start <= tip;) {
            int end = (int) Math.min(tip, (long) start + StealthPqIndex.MAX_BLOCKS - 1);
            StealthPqIndex.Query q = new StealthPqIndex.Query(StealthPqFrame.SPQ, start, end);
            while (q != null) {
                StealthPqIndex.Page page = checkedPage(q);
                for (StealthPqIndex.Entry entry : page.entries) {
                    keys.discoverStealth(profile, fetch(entry, testHeader(entry.height)));
                }
                q = page.next;
            }
            if (end == tip) break;
            start = end + 1;
        }
        return code;
    }

    private StealthPqIndex.Page checkedPage(StealthPqIndex.Query query) throws Exception {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        StealthPqIndex.Page page = load(query);
        if (!page.blockHash.equals(StealthPqIndex.blockHash(testHeader(query.end)))) {
            throw new IOException("StealthPQ index changed");
        }
        return page;
    }

    private StealthPqIndex.Page load(StealthPqIndex.Query query) throws Exception {
        if (query.start < network.preparationHeight) throw new IllegalArgumentException("Before PQ activation");
        Object result = rpc.request(new CallMessage("blockchain.verge.stealthpq.get",
                Arrays.asList(query.kind.name(), query.start, query.end, query.cursor)));
        if (!(result instanceof JSONObject)) throw new IOException("Missing StealthPQ index response");
        return query.parse(network, (JSONObject) result);
    }

    /** Header must be from the caller's trusted chain at entry.height. */
    public ListenableFuture<PqTransaction> transaction(StealthPqIndex.Entry entry, byte[] header) {
        byte[] snapshot = header.clone();
        return Futures.submit(() -> fetch(entry, snapshot), worker);
    }

    private PqTransaction fetch(StealthPqIndex.Entry entry, byte[] header) throws Exception {
        if (entry.network != network) throw new IllegalArgumentException("Wrong StealthPQ network");
        Object raw = rpc.request(new CallMessage("blockchain.transaction.get", entry.txId));
        Object proof = rpc.request(new CallMessage("blockchain.transaction.get_merkle",
                Arrays.asList(entry.txId, entry.height)));
        if (!(raw instanceof String) || !(proof instanceof JSONObject)) {
            throw new IOException("Missing StealthPQ transaction or proof");
        }
        return entry.verify((String) raw, (JSONObject) proof, header);
    }

    /**
     * A sender only needs the registration block, not a scan of the chain.
     * The caller must supply a trusted header at recipient.height and keep the
     * recipient open until completion. Never pass a receiving code to the RPC.
     */
    public ListenableFuture<StealthPqRecipient.Profile> resolve(StealthPqRecipient recipient, byte[] header) {
        byte[] snapshot = header.clone();
        return Futures.submit(() -> {
            if (recipient.network != network) throw new IllegalArgumentException("Wrong StealthPQ network");
            String anchor = StealthPqIndex.blockHash(snapshot);
            StealthPqIndex.Query query = new StealthPqIndex.Query(
                    StealthPqFrame.SPR, recipient.height, recipient.height);
            Set<String> seen = new HashSet<>();
            // Even ignoring all overhead, an 8 MB block cannot fit more records.
            int maxRecords = 8_000_000 / StealthPqFrame.SPR.payloadSize;
            while (query != null) {
                StealthPqIndex.Page page = load(query);
                if (!anchor.equals(page.blockHash)) throw new IOException("Registration block changed");
                for (StealthPqIndex.Entry entry : page.entries) {
                    if (seen.size() >= maxRecords || !seen.add(entry.txId)) {
                        throw new IOException("Inconsistent StealthPQ registration index");
                    }
                    StealthPqRecipient.Profile profile = recipient.match(fetch(entry, snapshot));
                    if (profile != null) return profile;
                }
                query = page.next;
            }
            throw new IOException("No matching StealthPQ registration found");
        }, worker);
    }
}
