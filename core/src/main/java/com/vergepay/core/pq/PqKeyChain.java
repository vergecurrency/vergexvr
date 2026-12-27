package com.vergepay.core.pq;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Account-scoped PQ root plus bounded public lookahead; callers persist before issuing addresses. */
public final class PqKeyChain {
    private static final int MAGIC = 0x56505131;
    private static final int MAX_KEYS = 100_000;
    private static final int MAX_STORAGE_BYTES = 6_500_000;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final ScheduledExecutorService DISCOVERY_TIMER = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "pq-discovery-expiry");
        thread.setDaemon(true);
        return thread;
    });
    public final PqNetwork network;
    public final int account;
    private byte[] root;
    private byte[] nonce = new byte[0];
    private boolean encrypted;
    private final List<List<byte[]>> ids = Arrays.asList(new ArrayList<>(), new ArrayList<>());
    private final Map<String, int[]> paths = new HashMap<>();
    private final Map<String, byte[]> notices = new java.util.LinkedHashMap<>();
    private StealthCheckpoint stealthCheckpoint;
    private static final int NOTICE_SIZE = 32 + StealthPqFrame.SPQ.payloadSize;
    private static final int MAX_NOTICES = 4096;
    private final int[] issued = {0, 0};
    private final int[] used = {-1, -1};
    private byte[] discoveryRoot;
    private long discoveryDeadline;
    private ScheduledFuture<?> discoveryExpiry;
    private long discoveryGeneration;

    private PqKeyChain(PqNetwork network, int account, byte[] root) {
        if (network == null || account < 0 || root == null || root.length != 64) {
            throw new IllegalArgumentException("Invalid PQ root");
        }
        this.network = network;
        this.account = account;
        this.root = root.clone();
    }

    public static PqKeyChain fromBip39(byte[] bip39Seed, PqNetwork network, int account) {
        byte[] root = PqDerivation.accountSeed(bip39Seed, network, account);
        try {
            PqKeyChain chain = new PqKeyChain(network, account, root);
            chain.extendLookahead(null);
            return chain;
        } finally { Arrays.fill(root, (byte) 0); }
    }

    public synchronized boolean isEncrypted() { return encrypted; }

    public synchronized List<PqAddress> addresses() {
        List<PqAddress> result = new ArrayList<>();
        // The wallet subscribes two at a time. Check known payments, newest first,
        // before walking both branches of unused lookahead addresses.
        for (String id : notices.keySet()) result.add(new PqAddress(network, PqCodec.unhex(id), false));
        java.util.Collections.reverse(result);
        for (int branch = 0; branch < 2; branch++) {
            for (byte[] id : ids.get(branch)) result.add(new PqAddress(network, id, false));
        }
        return result;
    }

    public synchronized List<PqAddress> issuedAddresses() {
        List<PqAddress> result = new ArrayList<>();
        for (int index = issued[0] - 1; index >= 0; index--) result.add(address(0, index));
        return result;
    }

    public synchronized boolean owns(PqAddress address) {
        return address != null && address.network == network && !address.multisig
                && (paths.containsKey(PqCodec.hex(address.id())) || notices.containsKey(PqCodec.hex(address.id())));
    }

    public synchronized boolean markUsed(PqAddress address) {
        if (!owns(address)) return false;
        int[] path = paths.get(PqCodec.hex(address.id()));
        if (path == null || path[1] <= used[path[0]]) return false;
        used[path[0]] = path[1];
        issued[path[0]] = Math.max(issued[path[0]], path[1] + 1);
        if (!encrypted) extendLookahead(null);
        else if (discoveryRoot != null && System.nanoTime() < discoveryDeadline) extendPublic(discoveryRoot);
        else closeDiscovery();
        return true;
    }

    /** Explicit short-lived unlock for sequential recovery; never serialized or used as a signing cache. */
    public synchronized void openDiscovery(byte[] unlockKey, long milliseconds) {
        if (milliseconds < 1 || milliseconds > 300_000) throw new IllegalArgumentException("Invalid PQ discovery duration");
        byte[] clear = unlock(unlockKey);
        try {
            for (int branch = 0; branch < 2; branch++) checkId(clear, branch, 0);
            extendPublic(clear);
            closeDiscovery();
            discoveryRoot = clear.clone();
            discoveryDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(milliseconds);
            final long generation = discoveryGeneration;
            discoveryExpiry = DISCOVERY_TIMER.schedule(() -> {
                synchronized (PqKeyChain.this) {
                    if (generation == discoveryGeneration) closeDiscovery();
                }
            }, milliseconds, TimeUnit.MILLISECONDS);
        } finally { Arrays.fill(clear, (byte) 0); }
    }

    public synchronized void closeDiscovery() {
        discoveryGeneration++;
        if (discoveryRoot != null) Arrays.fill(discoveryRoot, (byte) 0);
        discoveryRoot = null;
        discoveryDeadline = 0;
        if (discoveryExpiry != null) discoveryExpiry.cancel(false);
        discoveryExpiry = null;
    }

    public synchronized PqAddress current(int branch) {
        branch(branch);
        return address(branch, Math.max(Math.max(0, issued[branch] - 1), used[branch] + 1));
    }

    public synchronized PqAddress issue(int branch, byte[] unlockKey) {
        branch(branch);
        int index = Math.max(issued[branch], used[branch] + 1);
        if (index > used[branch] + PqDerivation.GAP_LIMIT) {
            throw new IllegalStateException("PQ address recovery gap limit reached");
        }
        extendLookahead(unlockKey);
        byte[] clear = unlock(unlockKey);
        try {
            checkId(clear, branch, index);
            issued[branch] = index + 1;
            return address(branch, index);
        } finally { Arrays.fill(clear, (byte) 0); }
    }

    public synchronized PqAddress validatedCurrent(int branch, byte[] unlockKey) {
        branch(branch);
        PqAddress address = current(branch);
        int[] path = paths.get(PqCodec.hex(address.id()));
        byte[] clear = unlock(unlockKey);
        try { checkId(clear, path[0], path[1]); return address; }
        finally { Arrays.fill(clear, (byte) 0); }
    }

    public synchronized void extendLookahead(byte[] unlockKey) {
        byte[] clear = unlock(unlockKey);
        try { extendPublic(clear); }
        finally { Arrays.fill(clear, (byte) 0); }
    }

    private void extendPublic(byte[] clear) {
            for (int branch = 0; branch < 2; branch++) {
                int target = Math.max(issued[branch], used[branch] + 1) + PqDerivation.GAP_LIMIT;
                if (target > MAX_KEYS) throw new IllegalStateException("PQ account key limit reached");
                while (ids.get(branch).size() < target) {
                    int index = ids.get(branch).size();
                    byte[] id = deriveId(clear, branch, index);
                    String identity = PqCodec.hex(id);
                    if (paths.containsKey(identity)) throw new IllegalStateException("Duplicate PQ key");
                    ids.get(branch).add(id);
                    paths.put(identity, new int[] {branch, index});
                }
            }
    }

    public synchronized StealthPqProfile openStealth(byte[] unlockKey) {
        if (!network.supportsStealthPq()) throw new IllegalStateException("StealthPQ unavailable");
        byte[] clear = unlock(unlockKey);
        try {
            checkId(clear, 0, 0);
            return new StealthPqProfile(network, clear);
        } finally { Arrays.fill(clear, (byte) 0); }
    }

    public synchronized boolean canDiscoverStealth() {
        return network.supportsStealthPq() && (!encrypted ||
                (discoveryRoot != null && System.nanoTime() < discoveryDeadline));
    }

    // Construct a profile only for local matching, never hold it over an RPC.
    synchronized StealthPqProfile discoveryProfile() {
        if (!canDiscoverStealth()) throw new IllegalStateException("StealthPQ discovery locked");
        return encrypted ? new StealthPqProfile(network, discoveryRoot) : openStealth(null);
    }

    public synchronized int stealthNoticeCount() { return notices.size(); }

    static final class StealthCheckpoint {
        final int registration, through;
        final String hash;

        StealthCheckpoint(int registration, int through, String hash) {
            this.registration = registration;
            this.through = through;
            this.hash = hash;
        }
    }

    synchronized StealthCheckpoint stealthCheckpoint() { return stealthCheckpoint; }

    synchronized void checkpointStealth(StealthCheckpoint checkpoint) {
        if (!canDiscoverStealth()) throw new IllegalStateException("StealthPQ discovery locked");
        stealthCheckpoint = checkpoint;
    }

    // Optional cache only. Bind it to this account and the saved destination count.
    private byte[] checkpointChecksum(byte[] data) {
        return PqCodec.hash256(ByteBuffer.allocate(76).put(ids.get(0).get(0))
                .putInt(notices.size()).put(data, 0, 40).array());
    }

    public synchronized byte[] serializeStealthCheckpoint() {
        if (stealthCheckpoint == null) return new byte[0];
        ByteBuffer data = ByteBuffer.allocate(72).putInt(stealthCheckpoint.registration)
                .putInt(stealthCheckpoint.through).put(PqCodec.unhex(stealthCheckpoint.hash));
        return data.put(checkpointChecksum(data.array())).array();
    }

    public synchronized void restoreStealthCheckpoint(byte[] data) {
        if (!network.supportsStealthPq() || data.length != 72 ||
                !Arrays.equals(checkpointChecksum(data), Arrays.copyOfRange(data, 40, 72))) return;
        ByteBuffer input = ByteBuffer.wrap(data);
        int registration = input.getInt(), through = input.getInt();
        if ((registration != 0 && registration < network.preparationHeight)
                || registration > through || !network.isStealthPqActive(through)) return;
        stealthCheckpoint = new StealthCheckpoint(registration, through,
                PqCodec.hex(Arrays.copyOfRange(data, 8, 40)));
    }

    public synchronized int discoverStealth(StealthPqProfile profile, PqTransaction tx) {
        if (!network.supportsStealthPq() || profile.network != network) throw new IllegalArgumentException();
        int found = 0;
        for (PqTransaction.Output notice : tx.outputs) {
            if (notice.amount != 0) continue;
            byte[] ciphertext = StealthPqFrame.SPQ.payload(notice.script());
            if (ciphertext == null) continue;
            byte[] id = PqCrypto.keyId(profile.publicKey(ciphertext));
            PqAddress destination = new PqAddress(network, id, false);
            if (owns(destination)) continue;
            for (PqTransaction.Output output : tx.outputs) {
                if (output.amount > 0 && Arrays.equals(output.script(), destination.script())) {
                    if (notices.size() >= MAX_NOTICES) throw new IllegalStateException("StealthPQ cache full");
                    notices.put(PqCodec.hex(id), ciphertext);
                    found++;
                    break;
                }
            }
        }
        return found;
    }

    public synchronized byte[] serializeNotices() {
        ByteBuffer data = ByteBuffer.allocate(notices.size() * NOTICE_SIZE);
        for (Map.Entry<String, byte[]> entry : notices.entrySet()) {
            data.put(PqCodec.unhex(entry.getKey())).put(entry.getValue());
        }
        return data.array();
    }

    public synchronized void restoreNotices(byte[] bytes) {
        if (!network.supportsStealthPq() || !notices.isEmpty() || bytes.length % NOTICE_SIZE != 0
                || bytes.length > MAX_NOTICES * NOTICE_SIZE) throw new IllegalArgumentException("Invalid StealthPQ cache");
        ByteBuffer data = ByteBuffer.wrap(bytes);
        while (data.hasRemaining()) {
            byte[] id = new byte[32], ciphertext = new byte[StealthPqFrame.SPQ.payloadSize];
            data.get(id).get(ciphertext);
            if (owns(new PqAddress(network, id, false))) throw new IllegalArgumentException("Duplicate key");
            notices.put(PqCodec.hex(id), ciphertext);
        }
    }

    public synchronized byte[] signInput(PqTransaction transaction, int input, byte[] script,
                                          long amount, byte[] unlockKey, boolean postPos) {
        PqAddress address = PqAddress.fromScript(network, script);
        if (!owns(address)) throw new IllegalArgumentException("PQ input is not owned by this account");
        int[] path = paths.get(PqCodec.hex(address.id()));
        if (path == null) {
            try (StealthPqProfile profile = openStealth(unlockKey)) {
                return profile.sign(notices.get(PqCodec.hex(address.id())), address.id(),
                        transaction.pqSignatureHash(input, script, amount, network, network.activationHeight, postPos), postPos);
            }
        }
        byte[] clear = unlock(unlockKey);
        byte[] seed = null;
        try {
            seed = PqDerivation.keySeed(clear, path[0], path[1]);
            byte[] publicKey = PqCrypto.publicKey(seed);
            if (!MessageDigest.isEqual(address.id(), PqCrypto.keyId(publicKey))) {
                throw new IllegalStateException("PQ key metadata does not match the recovery root");
            }
            byte[] digest = transaction.pqSignatureHash(input, script, amount,
                    network, network.activationHeight, postPos);
            byte[] signature = PqCrypto.signHash(seed, digest);
            if (!PqCrypto.verifyHash(publicKey, digest, signature)) throw new IllegalStateException("PQ signing self-check failed");
            return PqCrypto.scriptSig(signature, publicKey, postPos ? 0x41 : 1);
        } finally {
            Arrays.fill(clear, (byte) 0);
            if (seed != null) Arrays.fill(seed, (byte) 0);
        }
    }

    public synchronized void validateUnlock(byte[] key) {
        byte[] clear = unlock(key);
        try {
            for (int branch = 0; branch < 2; branch++) checkId(clear, branch, 0);
        } finally { Arrays.fill(clear, (byte) 0); }
    }

    public synchronized void encrypt(byte[] key) {
        if (encrypted) throw new IllegalStateException("PQ root is already encrypted");
        byte[] nextNonce = new byte[12];
        RANDOM.nextBytes(nextNonce);
        byte[] ciphertext = crypt(Cipher.ENCRYPT_MODE, key, nextNonce, root);
        closeDiscovery();
        Arrays.fill(root, (byte) 0);
        root = ciphertext;
        nonce = nextNonce;
        encrypted = true;
    }

    public synchronized void decrypt(byte[] key) {
        if (!encrypted) throw new IllegalStateException("PQ root is not encrypted");
        byte[] clear = unlock(key);
        try {
            for (int branch = 0; branch < 2; branch++) checkId(clear, branch, 0);
            root = clear.clone();
            nonce = new byte[0];
            encrypted = false;
        } finally { Arrays.fill(clear, (byte) 0); }
    }

    public synchronized void destroy() {
        closeDiscovery();
        Arrays.fill(root, (byte) 0);
    }

    private byte[] unlock(byte[] key) {
        return encrypted ? crypt(Cipher.DECRYPT_MODE, key, nonce, root) : root.clone();
    }

    private byte[] crypt(int mode, byte[] key, byte[] iv, byte[] input) {
        if (key == null || key.length != 32) throw new IllegalStateException("Unlock the wallet to use PQ keys");
        byte[] derived = PqDerivation.hmac(PqDerivation.ascii("Verge/PQWallet/StorageKey/v1"), key);
        byte[] aes = Arrays.copyOf(derived, 32);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, new SecretKeySpec(aes, "AES"), new GCMParameterSpec(128, iv));
            cipher.updateAAD(ByteBuffer.allocate(40).putInt(network.id).put(network.genesisBytes()).putInt(account).array());
            cipher.updateAAD(PqDerivation.ascii(PqDerivation.PROFILE));
            byte[] result = cipher.doFinal(input);
            if (result.length != (mode == Cipher.DECRYPT_MODE ? 64 : 80)) {
                throw new IllegalStateException("Invalid PQ root length");
            }
            return result;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("PQ root authentication failed", e);
        } finally {
            Arrays.fill(derived, (byte) 0);
            Arrays.fill(aes, (byte) 0);
        }
    }

    private void checkId(byte[] clear, int branch, int index) {
        if (!MessageDigest.isEqual(deriveId(clear, branch, index), address(branch, index).id())) {
            throw new IllegalStateException("PQ key metadata does not match the recovery root");
        }
    }

    private byte[] deriveId(byte[] clear, int branch, int index) {
        byte[] seed = PqDerivation.keySeed(clear, branch, index);
        try { return PqCrypto.keyId(PqCrypto.publicKey(seed)); }
        finally { Arrays.fill(seed, (byte) 0); }
    }

    private PqAddress address(int branch, int index) {
        if (index >= ids.get(branch).size()) throw new IllegalStateException("Unlock wallet to extend PQ address discovery");
        return new PqAddress(network, ids.get(branch).get(index), false);
    }

    private static void branch(int branch) {
        if (branch != 0 && branch != 1) throw new IllegalArgumentException("Invalid PQ branch");
    }

    public synchronized byte[] serialize() {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream data = new DataOutputStream(bytes);
            data.writeInt(MAGIC);
            data.writeInt(network.id);
            data.writeInt(account);
            data.writeBoolean(encrypted);
            data.writeByte(nonce.length);
            data.write(nonce);
            data.writeByte(root.length);
            data.write(root);
            for (int branch = 0; branch < 2; branch++) {
                data.writeInt(issued[branch]);
                data.writeInt(used[branch]);
                data.writeInt(ids.get(branch).size());
                for (byte[] id : ids.get(branch)) data.write(id);
            }
            data.flush();
            byte[] body = bytes.toByteArray();
            data.write(PqCodec.hash256(body));
            return bytes.toByteArray();
        } catch (IOException impossible) { throw new IllegalStateException(impossible); }
    }

    public static PqKeyChain parse(byte[] stored, PqNetwork expectedNetwork, int expectedAccount) {
        if (stored == null || stored.length < 140 || stored.length > MAX_STORAGE_BYTES) {
            throw new IllegalArgumentException("Invalid PQ wallet metadata size");
        }
        byte[] body = Arrays.copyOf(stored, stored.length - 32);
        try {
            if (!MessageDigest.isEqual(PqCodec.hash256(body), Arrays.copyOfRange(stored, body.length, stored.length))) {
                throw new IllegalArgumentException("Damaged PQ wallet metadata");
            }
            DataInputStream data = new DataInputStream(new ByteArrayInputStream(body));
            if (data.readInt() != MAGIC || expectedNetwork == null || data.readInt() != expectedNetwork.id
                    || expectedAccount < 0 || data.readInt() != expectedAccount) {
                throw new IllegalArgumentException("Unsupported PQ wallet profile or network");
            }
            int encrypted = data.readUnsignedByte();
            int ivSize = data.readUnsignedByte();
            if (encrypted > 1 || ivSize != (encrypted == 1 ? 12 : 0)) throw new IllegalArgumentException("Invalid PQ root encoding");
            byte[] iv = new byte[ivSize];
            data.readFully(iv);
            int rootSize = data.readUnsignedByte();
            if (rootSize != (encrypted == 1 ? 80 : 64)) throw new IllegalArgumentException("Invalid PQ root size");
            byte[] root = new byte[rootSize];
            data.readFully(root);
            PqKeyChain chain = new PqKeyChain(expectedNetwork, expectedAccount, new byte[64]);
            chain.root = root;
            chain.nonce = iv;
            chain.encrypted = encrypted == 1;
            for (int branch = 0; branch < 2; branch++) {
                int issued = data.readInt(), used = data.readInt(), count = data.readInt();
                if (count < PqDerivation.GAP_LIMIT || count > MAX_KEYS || count > data.available() / 32
                        || issued < 0 || issued > count || used < -1 || used >= count || issued < used + 1) {
                    throw new IllegalArgumentException("Invalid PQ key range");
                }
                chain.issued[branch] = issued;
                chain.used[branch] = used;
                for (int index = 0; index < count; index++) {
                    byte[] id = new byte[32];
                    data.readFully(id);
                    new PqAddress(expectedNetwork, id, false);
                    if (chain.paths.put(PqCodec.hex(id), new int[] {branch, index}) != null) {
                        throw new IllegalArgumentException("Duplicate PQ identifier");
                    }
                    chain.ids.get(branch).add(id);
                }
            }
            if (data.available() != 0) throw new IllegalArgumentException("Trailing PQ wallet metadata");
            return chain;
        } catch (IOException e) { throw new IllegalArgumentException("Truncated PQ wallet metadata", e); }
        finally { Arrays.fill(body, (byte) 0); }
    }
}
