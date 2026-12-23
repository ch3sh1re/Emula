package dev.dunno.emula;

import static org.junit.Assert.*;
import org.junit.Test;

public class PocoTmsClientTest {
    @Test public void targetsMalachiteRegardlessOfRegion() {
        assertTrue(PocoTmsClient.targetsMalachite("Xiaomi", "malachite"));
        assertTrue(PocoTmsClient.targetsMalachite("POCO", "MALACHITE"));
        assertTrue(PocoTmsClient.targetsMalachite("Redmi", "malachite"));
        assertFalse(PocoTmsClient.targetsMalachite("Xiaomi", "lapis"));
        assertFalse(PocoTmsClient.targetsMalachite("Xiaomi", "sapphiren"));
        assertFalse(PocoTmsClient.targetsMalachite("OnePlus", "malachite"));
    }

    @Test public void lapisTrialRequiresReviewedHardwareAndPreservesExistingRaw() {
        for (String product : new String[]{"lapis_eea", "lapis_global", "lapis_unknown"}) {
            String firmware = "Redmi/" + product + "/lapis:16/id/version:user/release-keys";
            assertTrue(PocoTmsClient.lapis("Xiaomi", "25080RABDG", "lapis", "mt6878", 36));
            assertTrue(PocoTmsController.keepRaw(true, true, null, firmware));
            assertTrue(PocoTmsController.keepRaw(true, false, firmware, firmware));
            assertFalse(PocoTmsController.keepRaw(true, false, "other firmware", firmware));
            assertFalse(PocoTmsController.keepRaw(false, true, firmware, firmware));
        }
        assertFalse(PocoTmsClient.lapis("Xiaomi", "25080PCE1G", "lapis", "mt6878", 36));
        assertFalse(PocoTmsClient.lapis("Xiaomi", "25080RABDG", "lapis", "qcom", 36));
        assertFalse(PocoTmsClient.lapis("Xiaomi", "25080RABDG", "garnet", "mt6878", 36));
        assertFalse(PocoTmsClient.lapis("Xiaomi", "25080RABDG", "lapis", "mt6878", 35));
        assertFalse(PocoTmsClient.lapis("other", "25080RABDG", "lapis", "mt6878", 36));
    }

    public static final class Sdk {
        int reads;
        int configurations;
        boolean enabled;
        byte[] uid;

        public byte[] sendNciCommand(byte[] request) {
            assertArrayEquals(PocoTmsConfig.HEX.parseHex("2003050430313233"), request);
            reads++;
            return PocoTmsConfig.HEX.parseHex("4003110004300104310100320120330408000000");
        }

        public boolean setHceTypeAConfig(boolean enable, byte[] atqa, byte[] sak, byte[] newUid) {
            assertArrayEquals(new byte[]{0, 4}, atqa);
            assertArrayEquals(new byte[]{0x20}, sak);
            configurations++;
            enabled = enable;
            uid = newUid.clone();
            return true;
        }
    }

    @Test public void vendorSetterReceivesEveryByteOfTheSelectedCard() throws Exception {
        Sdk sdk = new Sdk();
        PocoTmsClient client = new PocoTmsClient(Sdk.class, sdk, "TMS-THN31-03");
        assertEquals("TMS-THN31-03", client.modelName());
        assertEquals(PocoTmsConfig.idle("08000000"), client.read());
        assertEquals(0, sdk.configurations);
        for (String uid : new String[] {"11223344", "04112233445566", "04112233445566778899"}) {
            byte[] expected = PocoTmsConfig.HEX.parseHex(uid);
            assertTrue(client.enable(PocoTmsConfig.forCard(expected)));
            assertTrue(sdk.enabled);
            assertArrayEquals(expected, sdk.uid);
        }
        assertTrue(client.disable());
        assertFalse(sdk.enabled);
        assertEquals(0, sdk.uid.length);
        assertEquals(1, sdk.reads);
        assertEquals(4, sdk.configurations);
    }
}
