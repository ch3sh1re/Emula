package dev.dunno.emula;

import java.util.UUID;

/** Owned by the phone NFC worker. Only immutable snapshots cross to the UI. */
final class PhoneAutoStop {
    static final int MAX_SECONDS = 99;
    private static final int MAX_DIGITS = Integer.toString(MAX_SECONDS).length();

    record Alarm(String id, long atElapsed) {
        boolean due(String token, long now) {
            return id.equals(token) && now >= atElapsed;
        }
    }

    interface Scheduler {
        int seconds();
        long elapsed();
        Alarm saved();
        void replace(Alarm previous, Alarm next);
    }

    private final Scheduler scheduler;
    private volatile Alarm pending;

    PhoneAutoStop(Scheduler scheduler) {
        this.scheduler = scheduler;
        if (scheduler != null) pending = scheduler.saved();
    }

    static boolean acceptsDigits(CharSequence source, int start, int end, int retained) {
        if (end - start > MAX_DIGITS - retained) return false;
        for (int i = start; i < end; i++) {
            if (!Character.isDigit(source.charAt(i))) return false;
        }
        return true;
    }

    static int parseSeconds(String value) {
        String text = value.trim();
        if (text.isEmpty()) return 0;
        if (!acceptsDigits(text, 0, text.length(), 0)) return -1;
        int seconds = Integer.parseInt(text);
        return seconds <= MAX_SECONDS ? seconds : -1;
    }

    Alarm pending() { return pending; }

    void activated() {
        if (scheduler == null) return;
        int seconds = scheduler.seconds();
        replace(seconds > 0 && seconds <= MAX_SECONDS
                ? new Alarm(UUID.randomUUID().toString(), scheduler.elapsed() + seconds * 1000L)
                : null);
    }

    void cancel() { replace(null); }

    private void replace(Alarm next) {
        Alarm old = pending;
        if (old == next) return;
        pending = next;
        scheduler.replace(old, next);
    }

    boolean due(String token) {
        Alarm current = pending;
        return current != null && current.due(token, scheduler.elapsed());
    }
}
