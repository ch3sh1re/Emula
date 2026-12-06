package dev.dunno.emula;

import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;

record PocoTmsConfig(int bitFrame, int platform, int selectInfo, String uid) {
    static final HexFormat HEX = HexFormat.of().withUpperCase();
    // Recorded before activation on the POCO X7. The result of Stop must be checked per session.
    static final PocoTmsConfig THN31_03_BASELINE = new PocoTmsConfig(4, 0, 0x20, "01020304");
    static PocoTmsConfig forCard(byte[] uid) {
        if (uid == null || !UidCodec.isSupportedLength(uid.length)) {
            throw new IllegalArgumentException("Expected a 4-, 7- or 10-byte UID.");
        }
        PocoTmsConfig config = new PocoTmsConfig(4, 0, 0x20, HEX.formatHex(uid));
        if (config.isStockIdle()) throw new IllegalArgumentException("This UID is the controller's random UID marker.");
        return config;
    }

    static PocoTmsConfig idle(String uid) {
        // The vendor disable command resets NFCID1 to its default. Controllers may
        // report that default as an empty value or the NFC-A random UID marker.
        if (!"".equals(uid) && !"08000000".equals(uid)) {
            throw new IllegalStateException("Unknown original UID. Recovery record retained.");
        }
        return new PocoTmsConfig(4, 0, 0x20, uid);
    }

    boolean isStockIdle() {
        return bitFrame == 4 && platform == 0 && selectInfo == 0x20
                && (uid.isEmpty() || uid.equals("08000000"));
    }

    String describe() {
        String identity;
        if (equals(THN31_03_BASELINE)) identity = "observed UID 01:02:03:04";
        else if (uid.isEmpty()) identity = "empty UID";
        else if (uid.equals("08000000")) identity = "08 00 00 00 marker";
        else if (uid.equals("00000000")) identity = "four zero bytes";
        else if (uid.length() == 8 && uid.startsWith("08")) identity = "4-byte UID with 08 prefix";
        else identity = "other " + uid.length() / 2 + "-byte UID";
        return String.format(Locale.ROOT, "%02X %02X %02X, %s", bitFrame, platform, selectInfo, identity);
    }

    static PocoTmsConfig readResponse(byte[] frame) {
        if (frame == null || frame.length < 4 || frame[0] != 0x40 || frame[1] != 0x03
                || (frame[2] & 0xff) != frame.length - 3) {
            throw new IllegalStateException("Missing or incomplete TMS GET_CONFIG response.");
        }
        if (frame[3] != 0) {
            throw new IllegalStateException(String.format(Locale.ROOT,
                    "TMS GET_CONFIG status 0x%02X.", frame[3] & 0xff));
        }
        if (frame.length < 5 || frame[4] != 4) {
            throw new IllegalStateException("Expected four NFC-A parameters.");
        }
        byte[][] fields = new byte[4][];
        int at = 5;
        for (int i = 0; i < fields.length; i++) {
            if (at + 2 > frame.length) throw invalidFields();
            int field = (frame[at++] & 0xff) - 0x30;
            int size = frame[at++] & 0xff;
            if (field < 0 || field >= fields.length || fields[field] != null || at + size > frame.length) {
                throw invalidFields();
            }
            if (field < 3 && size != 1) throw invalidFields();
            if (field == 3 && size != 0 && size != 4 && size != 7 && size != 10) throw invalidFields();
            fields[field] = Arrays.copyOfRange(frame, at, at + size);
            at += size;
        }
        if (at != frame.length) throw invalidFields();
        return new PocoTmsConfig(fields[0][0] & 0xff, fields[1][0] & 0xff,
                fields[2][0] & 0xff, HEX.formatHex(fields[3]));
    }

    private static IllegalStateException invalidFields() {
        return new IllegalStateException("Malformed NFC-A parameters in TMS GET_CONFIG.");
    }
}
