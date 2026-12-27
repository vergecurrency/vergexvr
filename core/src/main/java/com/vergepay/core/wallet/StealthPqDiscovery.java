// Copyright (c) 2026 The Verge developers. MIT license.
package com.vergepay.core.wallet;

import com.vergepay.core.pq.PqKeyChain;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** Serialize catch-up outside the wallet, header callback and transport executors. */
final class StealthPqDiscovery {
    private static final Logger log = LoggerFactory.getLogger(StealthPqDiscovery.class);
    private static final ScheduledExecutorService WORKER = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "StealthPQ-discovery");
        thread.setDaemon(true);
        return thread;
    });
    private final WalletPocketHD account;
    private ScheduledFuture<?> pending;
    private Thread running;
    private int generation;

    StealthPqDiscovery(WalletPocketHD account) { this.account = account; }

    void request() {
        PqKeyChain keys = account.pqKeyChain();
        if (keys == null || !keys.canDiscoverStealth() || !account.isStealthPqReady()) return;
        synchronized (this) {
            if (pending != null) pending.cancel(false);
            schedule(++generation, 0);
        }
    }

    synchronized void cancel() {
        generation++;
        if (pending != null) pending.cancel(false);
        pending = null;
        if (running != null) running.interrupt();
    }

    private void schedule(int token, int attempt) {
        int delay = attempt == 0 ? 0 : 5 << (attempt - 1);
        pending = WORKER.schedule(() -> run(token, attempt), delay, TimeUnit.SECONDS);
    }

    private void run(int token, int attempt) {
        synchronized (this) {
            if (token != generation) return;
            pending = null;
            running = Thread.currentThread();
        }
        try {
            PqKeyChain keys = account.pqKeyChain();
            if (keys == null || !keys.canDiscoverStealth() || !account.isStealthPqReady()) return;
            int tip = account.getLastBlockSeenHeight();
            int before = keys.stealthNoticeCount();
            try {
                account.stealthClient().discover(keys, tip);
                account.walletSaveLater();
                log.info("StealthPQ scanned through block {}, new destinations: {}", tip,
                        keys.stealthNoticeCount() - before);
            } finally {
                // Even a partial scan may have found verified destinations before an RPC failed.
                if (account.pqKeyChain() == keys && keys.stealthNoticeCount() > before) {
                    account.walletSaveNow();
                    account.subscribeToAddressesIfNeeded();
                }
            }
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
        } catch (Exception failure) {
            log.warn("StealthPQ discovery paused: {}", failure.getClass().getSimpleName());
            synchronized (this) {
                if (token == generation && attempt < 3) schedule(token, attempt + 1);
            }
        } finally {
            synchronized (this) { running = null; }
        }
    }
}
