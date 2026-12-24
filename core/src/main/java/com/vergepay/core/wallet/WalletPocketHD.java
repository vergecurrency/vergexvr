/**
 * Copyright 2013 Google Inc.
 * Copyright 2014 Andreas Schildbach
 * Copyright 2014 John L. Jegutanis
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.vergepay.core.wallet;

import static com.vergepay.core.Preconditions.checkArgument;
import static com.vergepay.core.Preconditions.checkNotNull;
import static com.vergepay.core.util.BitAddressUtils.getHash160;
import static org.bitcoinj.wallet.KeyChain.KeyPurpose.CHANGE;
import static org.bitcoinj.wallet.KeyChain.KeyPurpose.RECEIVE_FUNDS;
import static org.bitcoinj.wallet.KeyChain.KeyPurpose.REFUND;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.collect.ImmutableList;
import com.vergepay.core.coins.CoinType;
import com.vergepay.core.exceptions.Bip44KeyLookAheadExceededException;
import com.vergepay.core.network.BlockHeader;
import com.vergepay.core.protos.Protos;
import com.vergepay.core.util.KeyUtils;
import com.vergepay.core.wallet.families.bitcoin.BitAddress;

import org.bitcoinj.core.ECKey;
import org.bitcoinj.core.NetworkParameters;
import org.bitcoinj.crypto.ChildNumber;
import org.bitcoinj.crypto.DeterministicKey;
import org.bitcoinj.crypto.KeyCrypter;
import org.bitcoinj.script.Script;
import org.bitcoinj.wallet.RedeemData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongycastle.crypto.params.KeyParameter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.annotation.Nullable;

/**
 * @author John L. Jegutanis
 *
 *
 */
public class WalletPocketHD extends BitWalletBase {
    private static final Logger log = LoggerFactory.getLogger(WalletPocketHD.class);
    private static final Comparator<DeterministicKey> HD_KEY_COMPARATOR =
            new Comparator<DeterministicKey>() {
                @Override
                public int compare(final DeterministicKey k1, final DeterministicKey k2) {
                    int key1Num = k1.getChildNumber().num();
                    int key2Num = k2.getChildNumber().num();
                    // In reality Integer.compare(key2Num, key1Num) but is not available on older devices
                    return (key2Num < key1Num) ? -1 : ((key2Num == key1Num) ? 0 : 1);
                }
            };
    @VisibleForTesting
    protected SimpleHDKeyChain keys;
    private volatile com.vergepay.core.pq.PqKeyChain pqKeys;
    private final StealthPqDiscovery stealthDiscovery = new StealthPqDiscovery(this);

    @Override public void onNewBlock(BlockHeader header) {
        super.onNewBlock(header);
        // Also receives the initial header after connect, reconnect or pull-to-refresh.
        stealthDiscovery.request();
    }

    @Override public void onDisconnect() {
        super.onDisconnect();
        stealthDiscovery.cancel();
    }

    @Override public void refresh() {
        stealthDiscovery.cancel();
        super.refresh();
    }

    public boolean hasPqKeys() {
        lock.lock();
        try { return pqKeys != null; } finally { lock.unlock(); }
    }

    com.vergepay.core.pq.PqKeyChain pqKeyChain() { return pqKeys; }

    void detachPqKeys() {
        stealthDiscovery.cancel();
        lock.lock();
        try { if (pqKeys != null) pqKeys.destroy(); pqKeys = null; } finally { lock.unlock(); }
    }

    void openPqDiscovery(@Nullable KeyParameter key) {
        lock.lock();
        try { if (pqKeys != null) pqKeys.openDiscovery(key == null ? null : key.getKey(), 300_000); }
        finally { lock.unlock(); }
        stealthDiscovery.request();
    }

    public void closePqDiscovery() {
        stealthDiscovery.cancel();
        lock.lock();
        try { if (pqKeys != null) pqKeys.closeDiscovery(); } finally { lock.unlock(); }
    }

    void attachPqKeys(com.vergepay.core.pq.PqKeyChain chain) {
        lock.lock();
        try {
            if (pqKeys != null || chain.network != com.vergepay.core.pq.PqNetwork.forCoinId(type.getId())
                    || chain.account != getAccountIndex() || chain.isEncrypted() != isEncrypted()) {
                throw new IllegalArgumentException("Invalid PQ account state");
            }
            pqKeys = chain;
        } finally { lock.unlock(); }
    }

    public boolean isPqAvailable() {
        com.vergepay.core.pq.PqNetwork network = com.vergepay.core.pq.PqNetwork.forCoinId(type.getId());
        return network != null && getLastBlockSeenHeight() >= 0
                && (long) getLastBlockSeenHeight() + 1 >= network.preparationHeight && isPqServerReady();
    }

    /** Returns confirmed/mature legacy funds available for a one-step migration to PQ. */
    public org.bitcoinj.core.Coin getLegacySpendableBalance() {
        lock.lock();
        try {
            List<com.vergepay.core.wallet.families.bitcoin.OutPointOutput> candidates = new ArrayList<>();
            for (com.vergepay.core.wallet.families.bitcoin.OutPointOutput output
                    : getUnspentOutputs(false).values()) {
                if (output.isMature()) candidates.add(output);
            }
            return new LegacyCoinSelector().select(NetworkParameters.MAX_MONEY, candidates).valueGathered;
        } finally {
            lock.unlock();
        }
    }

    public BitAddress getLegacyReceiveAddress() { return currentAddress(RECEIVE_FUNDS); }

    public BitAddress getCurrentPqReceiveAddress() {
        lock.lock();
        try {
            if (pqKeys == null) throw new IllegalStateException("PQ recovery keys are unavailable");
            return BitAddress.fromPq(type, pqKeys.current(0));
        } finally { lock.unlock(); }
    }

    public BitAddress getPqReceiveAddress(@Nullable KeyParameter aesKey, boolean fresh) {
        BitAddress address;
        lock.lock();
        try {
            if (pqKeys == null || !isPqAvailable()) throw new IllegalStateException("PQ receiving is not available on this connection");
            byte[] key = aesKey == null ? null : aesKey.getKey();
            pqKeys.openDiscovery(key, 300_000);
            address = BitAddress.fromPq(type, fresh ? pqKeys.issue(0, key) : pqKeys.validatedCurrent(0, key));
        } finally { lock.unlock(); }
        checkNotNull(getWallet()).savePqNow();
        subscribeToAddressesIfNeeded();
        stealthDiscovery.request();
        return address;
    }

    BitAddress preparePqSigning(@Nullable KeyParameter aesKey) {
        BitAddress change;
        lock.lock();
        try {
            if (pqKeys == null) return null;
            byte[] key = aesKey == null ? null : aesKey.getKey();
            pqKeys.openDiscovery(key, 300_000);
            change = BitAddress.fromPq(type, pqKeys.validatedCurrent(1, key));
        } finally { lock.unlock(); }
        checkNotNull(getWallet()).savePqNow();
        stealthDiscovery.request();
        return change;
    }

    byte[] signPqInput(com.vergepay.core.pq.PqTransaction transaction, int index, byte[] script,
                       long amount, @Nullable KeyParameter aesKey, boolean postPos) {
        lock.lock();
        try {
            if (pqKeys == null) throw new IllegalStateException("PQ recovery keys are unavailable");
            return pqKeys.signInput(transaction, index, script, amount, aesKey == null ? null : aesKey.getKey(), postPos);
        } finally { lock.unlock(); }
    }

    void checkPqUnlock(KeyParameter aesKey) {
        lock.lock();
        try { if (pqKeys != null) pqKeys.validateUnlock(aesKey.getKey()); }
        finally { lock.unlock(); }
    }

    @Override public boolean isPqAddressMine(com.vergepay.core.pq.PqAddress address) {
        lock.lock();
        try { return pqKeys != null && pqKeys.owns(address); } finally { lock.unlock(); }
    }

    public WalletPocketHD(DeterministicKey rootKey, CoinType coinType,
                          @Nullable KeyCrypter keyCrypter, @Nullable KeyParameter key) {
        this(new SimpleHDKeyChain(rootKey, keyCrypter, key), coinType);
    }

    WalletPocketHD(SimpleHDKeyChain keys, CoinType coinType) {
        this(KeyUtils.getPublicKeyId(coinType, keys.getRootKey().getPubKey()), keys, coinType);
    }

    ////////////////////////////////////////////////////////////////////////////////////////////////
    //
    // Region vending transactions and other internal state
    //
    ////////////////////////////////////////////////////////////////////////////////////////////////

    WalletPocketHD(String id, SimpleHDKeyChain keys, CoinType coinType) {
        super(checkNotNull(coinType), id);
        this.keys = checkNotNull(keys);
    }

    ////////////////////////////////////////////////////////////////////////////////////////////////
    //
    // Serialization support
    //
    ////////////////////////////////////////////////////////////////////////////////////////////////

    /**
     * Get the BIP44 index of this account
     */
    public int getAccountIndex() {
        lock.lock();
        try {
            return keys.getAccountIndex();
        } finally {
            lock.unlock();
        }
    }

    List<Protos.Key> serializeKeychainToProtobuf() {
        lock.lock();
        try {
            return keys.toProtobuf();
        } finally {
            lock.unlock();
        }
    }

    ////////////////////////////////////////////////////////////////////////////////////////////////
    //
    // Encryption support
    //
    ////////////////////////////////////////////////////////////////////////////////////////////////

    @VisibleForTesting
    Protos.WalletPocket toProtobuf() {
        lock.lock();
        try {
            return WalletPocketProtobufSerializer.toProtobuf(this);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public boolean isEncryptable() {
        return true;
    }

    @Override
    public boolean isEncrypted() {
        lock.lock();
        try {
            return keys.isEncrypted();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Get the wallet pocket's KeyCrypter, or null if the wallet pocket is not encrypted.
     * (Used in encrypting/ decrypting an ECKey).
     */
    @Nullable
    @Override
    public KeyCrypter getKeyCrypter() {
        lock.lock();
        try {
            return keys.getKeyCrypter();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Encrypt the keys in the group using the KeyCrypter and the AES key. A good default KeyCrypter to use is
     * {@link org.bitcoinj.crypto.KeyCrypterScrypt}.
     *
     * @throws org.bitcoinj.crypto.KeyCrypterException Thrown if the wallet encryption fails for some reason,
     *         leaving the group unchanged.
     */
    @Override
    public void encrypt(KeyCrypter keyCrypter, KeyParameter aesKey) {
        checkNotNull(keyCrypter);
        checkNotNull(aesKey);

        lock.lock();
        try {
            SimpleHDKeyChain encryptedKeys = this.keys.toEncrypted(keyCrypter, aesKey);
            if (pqKeys != null) pqKeys.encrypt(aesKey.getKey());
            this.keys = encryptedKeys;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Decrypt the keys in the group using the previously given key crypter and the AES key. A good default
     * KeyCrypter to use is {@link org.bitcoinj.crypto.KeyCrypterScrypt}.
     *
     * @throws org.bitcoinj.crypto.KeyCrypterException Thrown if the wallet decryption fails for some reason, leaving the group unchanged.
     */
    @Override
    public void decrypt(KeyParameter aesKey) {
        checkNotNull(aesKey);

        lock.lock();
        try {
            SimpleHDKeyChain decryptedKeys = this.keys.toDecrypted(aesKey);
            if (pqKeys != null) pqKeys.decrypt(aesKey.getKey());
            this.keys = decryptedKeys;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public String getPublicKeySerialized() {
        // Change the path of the key to match the BIP32 paths i.e. 0H/<account index>H
        DeterministicKey key = keys.getWatchingKey();
        ImmutableList<ChildNumber> path = ImmutableList.of(key.getChildNumber());
        key = new DeterministicKey(path, key.getChainCode(), key.getPubKeyPoint(), null, null);
        return key.serializePubB58();
    }

    @Override
    public boolean isWatchedScript(Script script) {
        // Not supported
        return false;
    }

    @Override
    public boolean isPayToScriptHashMine(byte[] payToScriptHash) {
        // Not supported
        return false;
    }

    /**
     * Locates a keypair from the basicKeyChain given the hash of the public key. This is needed
     * when finding out which key we need to use to redeem a transaction output.
     *
     * @return ECKey object or null if no such key was found.
     */
    @Nullable
    @Override
    public ECKey findKeyFromPubHash(byte[] pubkeyHash) {
        lock.lock();
        try {
            return keys.findKeyFromPubHash(pubkeyHash);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Locates a keypair from the basicKeyChain given the raw public key bytes.
     * @return ECKey or null if no such key was found.
     */
    @Nullable
    @Override
    public ECKey findKeyFromPubKey(byte[] pubkey) {
        lock.lock();
        try {
            return keys.findKeyFromPubKey(pubkey);
        } finally {
            lock.unlock();
        }
    }

    @Nullable
    @Override
    public RedeemData findRedeemDataFromScriptHash(byte[] bytes) {
        return null;
    }

    @Override
    public byte[] getPublicKey() {
        lock.lock();
        try {
            return keys.getRootKey().getPubKey();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public BitAddress getChangeAddress() {
        lock.lock();
        try { if (pqKeys != null && isPqAvailable()) return BitAddress.fromPq(type, pqKeys.current(1)); }
        finally { lock.unlock(); }
        return currentAddress(CHANGE);
    }

    @Override
    public BitAddress getReceiveAddress() {
        lock.lock();
        try { if (pqKeys != null && isPqAvailable()) return BitAddress.fromPq(type, pqKeys.current(0)); }
        finally { lock.unlock(); }
        return currentAddress(RECEIVE_FUNDS);
    }

    public BitAddress getRefundAddress() {
        return currentAddress(REFUND);
    }

    @Override
    public boolean hasUsedAddresses() {
        return getNumberIssuedReceiveAddresses() != 0;
    }

    @Override
    public boolean canCreateNewAddresses() {
        return true;
    }

    @Override
    public BitAddress getReceiveAddress(boolean isManualAddressManagement) {
        if (hasPqKeys()) return getReceiveAddress();
        return getAddress(RECEIVE_FUNDS, isManualAddressManagement);
    }

    @Override
    public BitAddress getRefundAddress(boolean isManualAddressManagement) {
        return getAddress(REFUND, isManualAddressManagement);
    }

    /**
     * Get the last used receiving address
     */
    @Nullable
    public BitAddress getLastUsedAddress(SimpleHDKeyChain.KeyPurpose purpose) {
        lock.lock();
        try {
            DeterministicKey lastUsedKey = keys.getLastIssuedKey(purpose);
            if (lastUsedKey != null) {
                return BitAddress.from(type, lastUsedKey);
            } else {
                return null;
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Returns true is it is possible to create new fresh receive addresses, false otherwise
     */
    public boolean canCreateFreshReceiveAddress() {
        lock.lock();
        try {
            DeterministicKey currentUnusedKey = keys.getCurrentUnusedKey(RECEIVE_FUNDS);
            int maximumKeyIndex = SimpleHDKeyChain.LOOKAHEAD - 1;

            // If there are used keys
            if (!addressesStatus.isEmpty()) {
                int lastUsedKeyIndex = 0;
                // Find the last used key index
                for (Map.Entry<AbstractAddress, String> entry : addressesStatus.entrySet()) {
                    if (entry.getValue() == null) continue;
                    if (entry.getKey() instanceof BitAddress && ((BitAddress) entry.getKey()).isPq()) continue;
                    DeterministicKey usedKey = keys.findKeyFromPubHash(getHash160(entry.getKey()));
                    if (usedKey != null && keys.isExternal(usedKey) && usedKey.getChildNumber().num() > lastUsedKeyIndex) {
                        lastUsedKeyIndex = usedKey.getChildNumber().num();
                    }
                }
                maximumKeyIndex = lastUsedKeyIndex + SimpleHDKeyChain.LOOKAHEAD;
            }

            log.info("Maximum key index for new key is {}", maximumKeyIndex);

            // If we exceeded the BIP44 look ahead threshold
            return currentUnusedKey.getChildNumber().num() < maximumKeyIndex;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Get a fresh address by marking the current receive address as used. It will throw
     * {@link Bip44KeyLookAheadExceededException} if we requested too many addresses that
     * exceed the BIP44 look ahead threshold.
     */
    public BitAddress getFreshReceiveAddress() throws Bip44KeyLookAheadExceededException {
        lock.lock();
        try {
            if (!canCreateFreshReceiveAddress()) {
                throw new Bip44KeyLookAheadExceededException();
            }
            keys.getKey(RECEIVE_FUNDS);
            return currentAddress(RECEIVE_FUNDS);
        } finally {
            lock.unlock();
            walletSaveNow();
        }
    }

    public BitAddress getFreshReceiveAddress(boolean isManualAddressManagement)
            throws Bip44KeyLookAheadExceededException {
        lock.lock();
        try {
            BitAddress newAddress = null;
            BitAddress freshAddress = getFreshReceiveAddress();
            if (isManualAddressManagement) {
                newAddress = getLastUsedAddress(RECEIVE_FUNDS);
            }
            if (newAddress == null) {
                newAddress = freshAddress;
            }
            return newAddress;
        } finally {
            lock.unlock();
            walletSaveNow();
        }
    }

    /**
     * Returns the number of issued receiving keys
     */
    public int getNumberIssuedReceiveAddresses() {
        lock.lock();
        try {
            return keys.getNumIssuedExternalKeys();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Returns a list of addresses that have been issued.
     * The list is sorted in descending chronological order: older in the end
     */
    public List<AbstractAddress> getIssuedReceiveAddresses() {
        lock.lock();
        try {
            ArrayList<DeterministicKey> issuedKeys = keys.getIssuedExternalKeys();
            ArrayList<AbstractAddress> receiveAddresses = new ArrayList<>();
            if (pqKeys != null) {
                for (com.vergepay.core.pq.PqAddress address : pqKeys.issuedAddresses()) {
                    receiveAddresses.add(BitAddress.fromPq(type, address));
                }
            }

            Collections.sort(issuedKeys, HD_KEY_COMPARATOR);

            for (ECKey key : issuedKeys) {
                receiveAddresses.add(BitAddress.from(type, key));
            }
            return receiveAddresses;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Get the currently used receiving and change addresses
     */
    public Set<AbstractAddress> getUsedAddresses() {
        lock.lock();
        try {
            HashSet<AbstractAddress> usedAddresses = new HashSet<>();

            for (Map.Entry<AbstractAddress, String> entry : addressesStatus.entrySet()) {
                if (entry.getValue() != null) {
                    usedAddresses.add(entry.getKey());
                }
            }

            return usedAddresses;
        } finally {
            lock.unlock();
        }
    }

    public BitAddress getAddress(SimpleHDKeyChain.KeyPurpose purpose,
                                 boolean isManualAddressManagement) {
        BitAddress receiveAddress = null;
        if (isManualAddressManagement) {
            receiveAddress = getLastUsedAddress(purpose);
        }

        if (receiveAddress == null) {
            receiveAddress = currentAddress(purpose);
        }
        return receiveAddress;
    }

    /**
     * Get the currently latest unused address by purpose.
     */
    @VisibleForTesting
    BitAddress currentAddress(SimpleHDKeyChain.KeyPurpose purpose) {
        lock.lock();
        try {
            return BitAddress.from(type, keys.getCurrentUnusedKey(purpose));
        } finally {
            lock.unlock();
            subscribeToAddressesIfNeeded();
        }
    }

    /**
     * Used to force keys creation, could take long time to complete so use it in a background
     * thread.
     */
    @VisibleForTesting
    public void maybeInitializeAllKeys() {
        lock.lock();
        try {
            keys.maybeLookAhead();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public String getPublicKeyMnemonic() {
        throw new RuntimeException("Not implemented");
    }

    @Override
    public List<AbstractAddress> getActiveAddresses() {
        lock.lock();
        try {
            LinkedHashSet<AbstractAddress> activeAddresses = new LinkedHashSet<>();
            if (pqKeys != null) {
                for (com.vergepay.core.pq.PqAddress address : pqKeys.addresses()) {
                    activeAddresses.add(BitAddress.fromPq(type, address));
                }
            }
            for (ECKey key : keys.getKeys(false)) {
                activeAddresses.add(BitAddress.from(type, (DeterministicKey) key));
            }
            activeAddresses.add(BitAddress.from(type, keys.getCurrentUnusedKey(RECEIVE_FUNDS)));
            activeAddresses.add(BitAddress.from(type, keys.getCurrentUnusedKey(CHANGE)));
            return ImmutableList.copyOf(activeAddresses);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void markAddressAsUsed(AbstractAddress address) {
        checkArgument(address.getType().equals(type), "Wrong address type");
        if (address instanceof BitAddress) {
            markAddressAsUsed((BitAddress) address);
        } else {
            throw new IllegalArgumentException("Wrong address class");
        }

    }

    public void markAddressAsUsed(BitAddress address) {
        if (address.isPq()) {
            lock.lock();
            try {
                if (pqKeys != null && pqKeys.markUsed(address.getPqAddress())) walletSaveLater();
            } finally { lock.unlock(); }
            return;
        }
        keys.markPubHashAsUsed(address.getHash160());
    }

    @Override
    public String toString() {
        return WalletPocketHD.class.getSimpleName() + " " + id.substring(0, 4) + " " + type;
    }
}
