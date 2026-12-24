// Copyright (c) 2026 The Verge developers. MIT license.
package com.vergepay.stratumj;

import com.vergepay.stratumj.messages.CallMessage;
import org.junit.jupiter.api.Test;

import java.io.DataOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class StratumClientTest {
    @Test void concurrentDiscoveryAndSubscriptionsWriteCompleteFrames() throws Exception {
        StratumClient client = new StratumClient("localhost", 51001);
        Set<Long> ids = new HashSet<>();
        client.toServer = new DataOutputStream(new OutputStream() {
            @Override public void write(int b) { fail("Expected one write per JSON line"); }
            @Override public synchronized void write(byte[] bytes, int off, int length) {
                String line = new String(bytes, off, length, StandardCharsets.UTF_8);
                assertEquals(line.length() - 1, line.indexOf('\n'));
                CallMessage message = CallMessage.fromJson(line);
                assertEquals("test · " + message.getMethod(), message.getParams().getString(0));
                assertTrue(ids.add(message.getId()));
            }
        });
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            for (int i = 0; i < 32; i++) {
                String method = i % 2 == 0 ? "blockchain.verge.stealthpq.get" : "blockchain.scripthash.subscribe";
                threads.submit(() -> client.call(new CallMessage(method, "test · " + method)).cancel(false));
            }
            threads.shutdown();
            assertTrue(threads.awaitTermination(5, TimeUnit.SECONDS));
            assertEquals(32, ids.size());
        } finally {
            threads.shutdownNow();
        }
    }
}
