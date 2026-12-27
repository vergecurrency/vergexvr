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

    // Same-server headers check consistency, not independent consensus.
    private byte[] headerAt(int height) throws Exception {
        if (height < network.preparationHeight) throw new IllegalArgumentException();
        Object value = rpc.request(new CallMessage("blockchain.block.header", height));
        if (!(value instanceof String)) throw new IOException("Missing block header");
        byte[] header = PqCodec.unhex((String) value);
        PqProtocol.checkHeader(header);
        return header;
    }

    /** Blocking operations for the wallet's background worker, never a network callback. */
    public StealthPqProfile.Payment preparePayment(String code, int tip) throws Exception {
        if (!network.isStealthPqActive(tip)) throw new IllegalStateException("StealthPQ unavailable");
        try (StealthPqRecipient recipient = StealthPqRecipient.decode(network, code)) {
            if (recipient.height > tip) throw new IOException("Registration not yet confirmed");
            return StealthPqProfile.payment(resolve(recipient, headerAt(recipient.height)).get());
        }
    }

    private static final class Registration {
        final int height;
        final PqTransaction tx;

        Registration(int height, PqTransaction tx) {
            this.height = height;
            this.tx = tx;
        }
    }

    private Registration findRegistration(byte[] script, int from, int tip) throws Exception {
        for (int end = tip; end >= from;) {
            int start = Math.max(from, end - StealthPqIndex.MAX_BLOCKS + 1);
            StealthPqIndex.Query q = new StealthPqIndex.Query(StealthPqFrame.SPR, start, end);
            while (q != null) {
                StealthPqIndex.Page page = checkedPage(q);
                for (StealthPqIndex.Entry entry : page.entries) {
                    PqTransaction tx = fetch(entry, headerAt(entry.height));
                    for (PqTransaction.Output output : tx.outputs) {
                        if (output.amount == 0 && Arrays.equals(script, output.script())) {
                            return new Registration(entry.height, tx);
                        }
                    }
                }
                q = page.next;
            }
            end = start - 1;
        }
        return null;
    }

    /** Only the receive dialog requests a code. Recheck the registration and spend self-test. */
    public String receiveCode(StealthPqProfile profile, PqKeyChain keys, int tip) throws Exception {
        checkNetwork(keys, tip);
        if (profile.network != network) throw new IllegalArgumentException("Wrong StealthPQ network");
        PqKeyChain.StealthCheckpoint previous = keys.stealthCheckpoint();
        int hint = previous == null ? 0 : previous.registration;
        byte[] script = profile.registration();
        Registration match = hint > 0 && hint <= tip ? findRegistration(script, hint, hint) : null;
        if (match == null) match = findRegistration(script, network.preparationHeight, tip);
        if (match == null) {
            if (hint > 0 || keys.stealthNoticeCount() > 0) throw new IOException("Registration missing");
            return null;
        }
        String code = profile.checkedCode(match.height, match.tx);
        if (code == null) throw new IOException("Unverified registration");
        return code;
    }

    private void checkNetwork(PqKeyChain keys, int tip) {
        if (keys.network != network || !network.isStealthPqActive(tip)) {
            throw new IllegalStateException("StealthPQ unavailable");
        }
    }

    /** Read-only catch-up. No QR generation, signing or access to a wallet password. */
    public void discover(PqKeyChain keys, int tip) throws Exception {
        checkNetwork(keys, tip);
        if (!keys.canDiscoverStealth()) throw new IllegalStateException("StealthPQ discovery locked");
        PqKeyChain.StealthCheckpoint previous = keys.stealthCheckpoint();
        boolean resume = previous != null && previous.through <= tip
                && previous.hash.equals(StealthPqIndex.blockHash(headerAt(previous.through)));
        if (resume && previous.through == tip) return;

        String anchor = StealthPqIndex.blockHash(headerAt(tip));
        int start = resume ? previous.through + 1 : network.preparationHeight;
        int registration = resume ? previous.registration : 0;
        if (registration == 0) {
            byte[] script;
            try (StealthPqProfile profile = keys.discoveryProfile()) {
                script = profile.registration();
            }
            Registration found = findRegistration(script, start, tip);
            if (found != null) {
                start = registration = found.height;
            } else if (previous != null && previous.registration > 0 || keys.stealthNoticeCount() > 0) {
                throw new IOException("Registration missing");
            }
        }
        while (registration > 0 && start <= tip) {
            int end = (int) Math.min(tip, (long) start + StealthPqIndex.MAX_BLOCKS - 1);
            StealthPqIndex.Query q = new StealthPqIndex.Query(StealthPqFrame.SPQ, start, end);
            while (q != null) {
                StealthPqIndex.Page page = checkedPage(q);
                for (StealthPqIndex.Entry entry : page.entries) {
                    PqTransaction tx = fetch(entry, headerAt(entry.height));
                    try (StealthPqProfile profile = keys.discoveryProfile()) {
                        keys.discoverStealth(profile, tx);
                    }
                }
                q = page.next;
            }
            if (end == tip) break;
            start = end + 1;
        }
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        if (!anchor.equals(StealthPqIndex.blockHash(headerAt(tip)))) {
            throw new IOException("StealthPQ tip changed during scan");
        }
        keys.checkpointStealth(new PqKeyChain.StealthCheckpoint(registration, tip, anchor));
    }

    private StealthPqIndex.Page checkedPage(StealthPqIndex.Query query) throws Exception {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        StealthPqIndex.Page page = load(query);
        if (!page.blockHash.equals(StealthPqIndex.blockHash(headerAt(query.end)))) {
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
