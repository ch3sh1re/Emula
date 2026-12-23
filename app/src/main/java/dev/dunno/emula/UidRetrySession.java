package dev.dunno.emula;

import android.content.SharedPreferences;

import java.util.UUID;

/** Stored atomically with the original snapshot. Only the opaque ID travels in a Stop intent. */
final class UidRetrySession {
    private static final String ID = "uid_retry_id";
    private static final String TARGET = "uid_retry_target";
    final String id;
    final byte[] target;

    UidRetrySession(byte[] target) {
        this(UUID.randomUUID().toString(), target);
    }

    private UidRetrySession(String id, byte[] target) {
        if (id == null || id.isBlank() || target == null || !UidCodec.isSupportedLength(target.length)) {
            throw new IllegalStateException("Incomplete UID retry record");
        }
        this.id = id;
        this.target = target.clone();
    }

    static String pendingId(SharedPreferences legacy) {
        return legacy.getBoolean("pending_restore", false) && legacy.getBoolean("uid_only_session", false)
                && legacy.getBoolean("pending_unverified", false) ? legacy.getString(ID, null) : null;
    }

    static UidRetrySession load(SharedPreferences legacy) {
        // Older UID snapshots and model-specific transactions used neither key.
        if (!legacy.contains(ID) && !legacy.contains(TARGET)) return null;
        return new UidRetrySession(pendingId(legacy), UidCodec.parse(legacy.getString(TARGET, "").split(" ")));
    }

    static void store(SharedPreferences.Editor edit, UidRetrySession retry) {
        AristotleUidRecovery.clearCheckpoint(edit);
        if (retry == null) edit.remove(ID).remove(TARGET);
        else edit.putString(ID, retry.id).putString(TARGET, Hex.bytes(retry.target));
    }

    static boolean attemptedSet(RawOperationReport report) {
        return report != null && report.requests.stream().anyMatch(r -> "SET_CONFIG".equals(r.command));
    }
}
