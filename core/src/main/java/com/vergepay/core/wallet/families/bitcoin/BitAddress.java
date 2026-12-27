package com.vergepay.core.wallet.families.bitcoin;

import com.vergepay.core.coins.CoinType;
import com.vergepay.core.exceptions.AddressMalformedException;
import com.vergepay.core.wallet.AbstractAddress;

import org.bitcoinj.core.Address;
import org.bitcoinj.core.AddressFormatException;
import org.bitcoinj.core.ECKey;
import org.bitcoinj.core.WrongNetworkException;
import org.bitcoinj.script.Script;
import org.bitcoinj.script.ScriptBuilder;
import com.vergepay.core.pq.PqAddress;
import com.vergepay.core.pq.PqNetwork;

import java.nio.ByteBuffer;
import java.util.Locale;

/**
 * @author John L. Jegutanis
 */
public class BitAddress implements AbstractAddress {
    private final CoinType type;
    private final Address legacy;
    private final PqAddress pq;

    BitAddress(Address address) throws WrongNetworkException {
        this.type = (CoinType) address.getParameters();
        this.legacy = address;
        this.pq = null;
    }

    BitAddress(CoinType type, byte[] hash160) {
        this.type = type;
        this.legacy = new Address(type, hash160);
        this.pq = null;
    }

    BitAddress(CoinType type, int version, byte[] hash160) throws WrongNetworkException {
        this(new Address(type, version, hash160));
    }

    BitAddress(CoinType type, String address) throws AddressFormatException {
        this.type = type;
        PqNetwork network = PqNetwork.forCoinId(type.getId());
        String normalized = address.toLowerCase(Locale.US);
        boolean looksPq = false;
        for (PqNetwork candidate : PqNetwork.values()) {
            looksPq |= normalized.startsWith(candidate.hrp + "1")
                    || normalized.startsWith(candidate.previousHrp + "1");
        }
        if (looksPq) {
            try {
                this.pq = PqAddress.decode(network, address);
            } catch (IllegalArgumentException e) {
                throw new AddressFormatException(e.getMessage());
            }
            this.legacy = null;
        } else {
            this.legacy = new Address(type, address);
            this.pq = null;
        }
    }

    private BitAddress(CoinType type, PqAddress pq) {
        if (PqNetwork.forCoinId(type.getId()) != pq.network) throw new IllegalArgumentException("Wrong PQ network");
        this.type = type;
        this.legacy = null;
        this.pq = pq;
    }

    public static BitAddress fromPq(CoinType type, PqAddress pq) { return new BitAddress(type, pq); }
    public boolean isPq() { return pq != null; }
    public PqAddress getPqAddress() {
        if (pq == null) throw new IllegalStateException("Not a PQ address");
        return pq;
    }
    public Address toLegacyAddress() {
        if (legacy == null) throw new IllegalStateException("PQ addresses have no legacy hash160");
        return legacy;
    }
    public byte[] getHash160() { return toLegacyAddress().getHash160(); }
    public int getVersion() { return toLegacyAddress().getVersion(); }
    public CoinType getParameters() { return type; }
    public boolean isP2SHAddress() { return legacy != null && legacy.isP2SHAddress(); }
    public Script getOutputScript() {
        return pq != null ? new Script(pq.script()) : ScriptBuilder.createOutputScript(legacy);
    }

    public static BitAddress from(CoinType type, String address) throws AddressMalformedException {
        try {
            return new BitAddress(type, address);
        } catch (AddressFormatException e) {
            throw new AddressMalformedException(e);
        }
    }

    public static BitAddress from(CoinType type, int version, byte[] hash160)
            throws AddressMalformedException {
        try {
            return new BitAddress(type, version, hash160);
        } catch (WrongNetworkException e) {
            throw new AddressMalformedException(e);
        }
    }

    public static BitAddress from(CoinType type, byte[] publicKeyHash160)
            throws AddressMalformedException {
        try {
            return new BitAddress(type, type.getAddressHeader(), publicKeyHash160);
        } catch (WrongNetworkException e) {
            throw new AddressMalformedException(e);
        }
    }

    public static BitAddress from(CoinType type, Script script) throws AddressMalformedException {
        PqNetwork network = PqNetwork.forCoinId(type.getId());
        byte[] bytes = script.getProgram();
        if (network != null && bytes.length == 35 && (bytes[0] == 0x53 || bytes[0] == 0x54)) {
            try {
                return fromPq(type, PqAddress.fromScript(network, bytes));
            } catch (IllegalArgumentException e) {
                throw new AddressMalformedException(e);
            }
        }
        try {
            return new BitAddress(script.getToAddress(type));
        } catch (WrongNetworkException e) {
            throw new AddressMalformedException(e);
        }
    }

    public static BitAddress from(CoinType type, ECKey key) {
        return new BitAddress(type, key.getPubKeyHash());
    }

    public static BitAddress from(AbstractAddress address) throws AddressMalformedException {
        try {
            if (address instanceof BitAddress) {
                return (BitAddress) address;
            } else if (address instanceof Address) {
                return new BitAddress((Address) address);
            } else {
                return new BitAddress(address.getType(), address.toString());
            }
        } catch (AddressFormatException e) {
            throw new AddressMalformedException(e);
        }
    }

    public static BitAddress from(Address address) throws AddressMalformedException {
        try {
            return new BitAddress(address);
        } catch (WrongNetworkException e) {
            throw new AddressMalformedException(e);
        }
    }

    @Override
    public CoinType getType() {
        return type;
    }

    @Override
    public long getId() {
        // List-row identifier only; ownership and equality always use the complete key ID.
        return ByteBuffer.wrap(pq != null ? pq.id() : getHash160()).getLong();
    }

    @Override public String toString() { return pq != null ? pq.toString() : legacy.toString(); }
    @Override public boolean equals(Object other) {
        if (!(other instanceof BitAddress)) return false;
        BitAddress address = (BitAddress) other;
        return type.equals(address.type) && (pq != null ? pq.equals(address.pq)
                : address.pq == null && legacy.equals(address.legacy));
    }
    @Override public int hashCode() { return 31 * type.hashCode() + (pq != null ? pq.hashCode() : legacy.hashCode()); }
}
