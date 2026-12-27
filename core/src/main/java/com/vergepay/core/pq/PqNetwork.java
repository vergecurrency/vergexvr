package com.vergepay.core.pq;

import java.util.Arrays;

/** Pinned network identity; never selected from an untrusted server's parameters. */
public enum PqNetwork {
    MAIN(1, "verge.main", "vergeqx", "xvgpq",
            "00000fc63692467faeb20cdb3b53200dc601d75bdfa1001463304cc790d77278",
            9759120, 9780000),
    TEST(2, "verge.test", "vergeqxtest", "xvgtpq",
            "000005e0bb94e3a30a565d1a14ad95a189d47ca45c5bbbe48ee7a32eab8cb980",
            1, 5000),
    REGTEST(3, "verge.regtest", "vergeqxreg", "xvgrpq",
            "65b4e101cacf3e1e4f3a9237e3a74ffd1186e595d8b78fa8ea22c21ef5bf9347",
            1, Integer.MAX_VALUE);

    public final int id;
    public final String coinId;
    public final String hrp;
    public final String previousHrp;
    public final String genesisHash;
    public final int preparationHeight;
    public final int activationHeight;

    PqNetwork(int id, String coinId, String hrp, String previousHrp,
              String genesisHash, int preparationHeight, int activationHeight) {
        this.id = id;
        this.coinId = coinId;
        this.hrp = hrp;
        this.previousHrp = previousHrp;
        this.genesisHash = genesisHash;
        this.preparationHeight = preparationHeight;
        this.activationHeight = activationHeight;
    }

    public byte[] genesisBytes() {
        byte[] bytes = new byte[32];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) Integer.parseInt(genesisHash.substring(i * 2, i * 2 + 2), 16);
        }
        return bytes;
    }

    public boolean matchesGenesis(byte[] genesis) {
        return Arrays.equals(genesisBytes(), genesis);
    }

    public boolean supportsStealthPq() {
        return this == MAIN || this == TEST;
    }

    public boolean isStealthPqActive(int height) {
        return (this == MAIN && height >= preparationHeight)
                || (this == TEST && height >= activationHeight);
    }

    public static PqNetwork forCoinId(String coinId) {
        for (PqNetwork network : values()) {
            if (network.coinId.equals(coinId)) return network;
        }
        return null;
    }
}
