package dev.dunno.emula;

/** A saved original is normal while a card is active. Only an orphaned snapshot needs recovery. */
enum NfcNotificationState {
    IDLE, SWITCHING, AUTO_PASS, AUTO_STANDARD, MANUAL_PASS, RECOVERY;

    static NfcNotificationState resolve(boolean busy, boolean automatic, boolean active, boolean pending) {
        if (busy) return SWITCHING;
        if (active) return automatic ? AUTO_PASS : MANUAL_PASS;
        if (pending) return RECOVERY;
        return automatic ? AUTO_STANDARD : IDLE;
    }
}
