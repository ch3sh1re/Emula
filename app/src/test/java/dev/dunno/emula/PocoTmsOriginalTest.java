package dev.dunno.emula;

import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import org.junit.Test;

public class PocoTmsOriginalTest {
    private static final PocoTmsConfig CARD = PocoTmsConfig.forCard(new byte[]{1, 2, 3, 5});

    private static PocoTmsSession.Original decode(byte[] record) throws IOException {
        return PocoTmsSession.Original.readFrom(new DataInputStream(new ByteArrayInputStream(record)));
    }

    @Test public void oldRecordsRecoverTheirExactOriginalAndChosenUid() throws IOException {
        for (int version : new int[]{1, 2}) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeByte(version);
            out.writeUTF("old-firmware");
            out.writeUTF("08000000");
            if (version == 2) out.writeUTF("01020304");
            out.writeBoolean(true);
            PocoTmsSession.Original record = decode(bytes.toByteArray());
            assertEquals("old-firmware", record.firmware());
            assertEquals(PocoTmsConfig.idle("08000000"), record.config());
            assertEquals(version == 1 ? "454D554C" : "01020304", record.requested().uid());
            assertTrue(record.disableAcknowledged());
        }
    }

    @Test public void roundTripsAllFourFieldsAndRetainsAcknowledgementAfterReopen() throws IOException {
        for (boolean stopped : new boolean[]{true, false}) {
            PocoTmsSession.Original record = new PocoTmsSession.Original("firmware", PocoTmsConfig.THN31_03_BASELINE, CARD, stopped);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            record.writeTo(new DataOutputStream(bytes));
            byte[] data = bytes.toByteArray();
            assertEquals(record, decode(data));
            assertThrows(IOException.class, () -> decode(Arrays.copyOf(data, data.length - 1)));
            assertThrows(IOException.class, () -> decode(Arrays.copyOf(data, data.length + 1)));
        }
        PocoTmsConfig unknown = new PocoTmsConfig(4, 1, 0x20, "01020304");
        ByteArrayOutputStream invalid = new ByteArrayOutputStream();
        new PocoTmsSession.Original("firmware", unknown, CARD, false).writeTo(new DataOutputStream(invalid));
        assertThrows(IOException.class, () -> decode(invalid.toByteArray()));
    }
}
