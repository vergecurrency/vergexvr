package com.vergepay.core.pq;

/** Full network/type/32-byte identity ownership, separate from legacy EC KeyBag. */
public interface PqKeyBag {
    boolean isPqAddressMine(PqAddress address);
}
