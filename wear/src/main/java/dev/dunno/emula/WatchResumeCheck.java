package dev.dunno.emula;

import java.util.Arrays;
import java.util.Map;

/** An observation of one live session. It never replaces the durable Stop record. */
final class WatchResumeCheck {
    enum Status { MATCH, UID_CHANGED, PROFILE_CHANGED, UNVERIFIED }

    final long revision;
    final Status status;
    final String detail;

    WatchResumeCheck(long revision, Status status, String detail) {
        this.revision = revision;
        this.status = status;
        this.detail = detail;
    }

    static boolean eligible(String maker, String firmware, WatchNfcSession.Pending pending) {
        // Never put a diagnostic round-trip ahead of a timed Stop.
        return "samsung".equalsIgnoreCase(maker) && pending != null && pending.active
                && pending.path == WatchNfcSession.Path.OEM
                && WatchActivationPolicy.knownFirmware(firmware) && firmware.equals(pending.firmware)
                && pending.timerId.isEmpty() && pending.stopAtElapsed == 0;
    }

    static int[] parameters() { return new int[] {0x30, 0x31, 0x32, 0x33, 0x58, 0x85}; }

    static Status compare(byte[] uid, Map<Integer, byte[]> initial, Map<Integer, byte[]> now) {
        byte[] currentUid = now.get(0x33);
        if (currentUid == null || !UidCodec.isSupportedLength(currentUid.length)) return Status.UNVERIFIED;
        if (!Arrays.equals(uid, currentUid)) return Status.UID_CHANGED;
        // A firmware may already have adjusted the requested SAK or other fields
        // during activation. Compare against what the controller actually returned.
        if (initial == null || !Arrays.equals(initial.get(0x33), uid)) return Status.UNVERIFIED;
        boolean complete = true;
        for (int id : parameters()) {
            if (id == 0x33) continue;
            byte[] before = initial.get(id);
            byte[] after = now.get(id);
            if (before == null || after == null || before.length != 1 || after.length != 1) complete = false;
            else if (!Arrays.equals(before, after)) return Status.PROFILE_CHANGED;
        }
        return complete ? Status.MATCH : Status.UNVERIFIED;
    }
}
