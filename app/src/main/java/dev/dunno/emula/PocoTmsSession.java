package dev.dunno.emula;

import java.util.function.Consumer;

final class PocoTmsSession {
    interface Controller {
        PocoTmsConfig read() throws Exception;
        boolean enable(PocoTmsConfig card) throws Exception;
        boolean disable() throws Exception;
    }

    record Original(String firmware, PocoTmsConfig config, PocoTmsConfig requested, boolean disableAcknowledged) {}

    interface Journal {
        Original pending();
        void save(Original original);
        void clear();
    }

    private final String firmware;
    private final Journal journal;
    private final Controller controller;
    private final Consumer<String> log;

    PocoTmsSession(String firmware, Journal journal, Controller controller, Consumer<String> log) {
        this.firmware = firmware;
        this.journal = journal;
        this.controller = controller;
        this.log = log;
    }

    private PocoTmsConfig read(String stage) throws Exception {
        PocoTmsConfig config = controller.read();
        log.accept(stage + " · " + config.describe());
        return config;
    }

    void activate(PocoTmsConfig card) throws Exception {
        if (journal.pending() != null) throw new IllegalStateException("Restore the previous session first.");
        PocoTmsConfig before = read("Before activation");
        if (!before.isStockIdle()) throw new IllegalStateException("A different NFC-A profile is already configured.");
        journal.save(new Original(firmware, before, card, false));
        try {
            boolean accepted = controller.enable(card);
            log.accept("TMS enable · " + accepted);
            if (!accepted) throw new IllegalStateException("TMS did not acknowledge activation.");
            if (!read("After activation").equals(card)) {
                throw new IllegalStateException("Controller readback differs from the selected card.");
            }
        } catch (Exception activation) {
            log.accept("Activation failed · " + message(activation));
            try {
                restore();
            } catch (Exception rollback) {
                log.accept("Recovery failed · " + message(rollback));
                activation.addSuppressed(rollback);
            }
            throw activation;
        }
    }

    void restore() throws Exception {
        Original original = journal.pending();
        if (original == null) return;
        if (!firmware.equals(original.firmware()) || !original.config().isStockIdle()) {
            throw new IllegalStateException("Original firmware or profile differs. Recovery record retained.");
        }
        PocoTmsConfig current = read("Before Stop");
        if (original.disableAcknowledged() && current.equals(original.config())) {
            journal.clear();
            log.accept("Restored · original controller profile verified after acknowledged Stop");
            return;
        }
        if (!current.equals(original.config()) && !current.equals(original.requested())) {
            String reason = current.isStockIdle() ? "The idle UID representation differs from the original."
                    : "Another NFC-A profile is present.";
            throw new IllegalStateException(reason + " Stop skipped. Recovery record retained.");
        }
        // Even when the controller already looks idle after a restart, TMS may
        // still have a saved enable flag. Acknowledged disable clears that flag.
        boolean accepted = controller.disable();
        log.accept("TMS disable · " + accepted);
        if (!accepted) throw new IllegalStateException("TMS did not acknowledge Stop. Recovery record retained.");
        journal.save(new Original(original.firmware(), original.config(), original.requested(), true));
        if (!read("After Stop").equals(original.config())) {
            throw new IllegalStateException("Original readback still differs. Recovery record retained.");
        }
        journal.clear();
        log.accept("Restored · original controller profile verified");
    }

    static String message(Throwable error) {
        return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
    }
}
