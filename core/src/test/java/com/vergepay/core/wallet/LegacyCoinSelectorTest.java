package com.vergepay.core.wallet;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class LegacyCoinSelectorTest {
    @Test public void recognizesNativePqScripts() {
        byte[] single = pqScript((byte) 0x53);
        byte[] multisig = pqScript((byte) 0x54);

        assertTrue(LegacyCoinSelector.isPqScript(single));
        assertTrue(LegacyCoinSelector.isPqScript(multisig));
    }

    @Test public void rejectsLegacyAndMalformedScripts() {
        assertFalse(LegacyCoinSelector.isPqScript(new byte[] { 0x76, (byte) 0xa9, 0x14 }));
        byte[] wrongOpcode = pqScript((byte) 0x52);
        byte[] wrongLengthPush = pqScript((byte) 0x53);
        byte[] wrongCheck = pqScript((byte) 0x53);
        wrongLengthPush[1] = 31;
        wrongCheck[34] = (byte) 0xac;
        assertFalse(LegacyCoinSelector.isPqScript(wrongOpcode));
        assertFalse(LegacyCoinSelector.isPqScript(wrongLengthPush));
        assertFalse(LegacyCoinSelector.isPqScript(wrongCheck));
    }

    private static byte[] pqScript(byte prefix) {
        byte[] script = new byte[35];
        script[0] = prefix;
        script[1] = 32;
        script[34] = (byte) 0xb3;
        return script;
    }
}
