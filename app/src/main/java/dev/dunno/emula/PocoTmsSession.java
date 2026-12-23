package dev.dunno.emula;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.function.Consumer;

final class PocoTmsSession {
    static final class UnrecognizedBaseline extends IllegalStateException {
        UnrecognizedBaseline() {
            super("Activation stopped before writing because Emula could not recognize the current NFC-A settings as idle.");
        }
    }

    static final class TrialConsentRequired extends IllegalStateException {
        TrialConsentRequired() { super("Open Emula to confirm the TMS NFC-A profile trial."); }
    }

    interface Controller {
        String modelName();
        PocoTmsConfig read() throws Exception;
        boolean enable(PocoTmsConfig card) throws Exception;
        boolean disable() throws Exception;
    }

    record Original(String firmware, PocoTmsConfig config, PocoTmsConfig requested, boolean disableAcknowledged) {
        static Original readFrom(DataInputStream in) throws IOException {
            int version = in.readUnsignedByte();
            if (version < 1 || version > 3) throw new IOException("Unknown recovery version");
            String firmware = in.readUTF();
            PocoTmsConfig config;
            if (version < 3) {
                config = PocoTmsConfig.idle(in.readUTF());
            } else {
                config = new PocoTmsConfig(in.readUnsignedByte(), in.readUnsignedByte(),
                        in.readUnsignedByte(), in.readUTF());
                if (!config.isStockIdle() && !config.equals(PocoTmsConfig.THN31_03_BASELINE)) {
                    throw new IOException("Unrecognized recovery profile");
                }
            }
            // Version 1 was written by the diagnostic card in Phone 1.0.44.
            String uid = version == 1 ? "454D554C" : in.readUTF();
            PocoTmsConfig requested = PocoTmsConfig.forCard(PocoTmsConfig.HEX.parseHex(uid));
            int acknowledged = in.readUnsignedByte();
            if (acknowledged > 1 || in.read() != -1 || requested.equals(config)) {
                throw new IOException("Invalid recovery record");
            }
            return new Original(firmware, config, requested, acknowledged == 1);
        }

        void writeTo(DataOutputStream out) throws IOException {
            out.writeByte(3);
            out.writeUTF(firmware);
            out.writeByte(config.bitFrame());
            out.writeByte(config.platform());
            out.writeByte(config.selectInfo());
            out.writeUTF(config.uid());
            out.writeUTF(requested.uid());
            out.writeBoolean(disableAcknowledged);
        }
    }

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

    private boolean isObservedProfile(PocoTmsConfig config) {
        return config.equals(PocoTmsConfig.THN31_03_BASELINE) && "TMS-THN31-03".equals(controller.modelName());
    }

    private PocoTmsConfig repeatBaseline(PocoTmsConfig before) {
        try {
            PocoTmsConfig repeat = controller.read();
            log.accept("TMS baseline repeat · " + repeat.describe() + ", UID "
                    + (before.uid().equals(repeat.uid()) ? "unchanged" : "changed"));
            return repeat;
        } catch (Exception | LinkageError unavailable) {
            if (unavailable instanceof InterruptedException) Thread.currentThread().interrupt();
            log.accept("TMS baseline repeat · unavailable · " + message(unavailable));
            return null;
        }
    }

    void activate(PocoTmsConfig card, boolean trialApproved) throws Exception {
        activate(card, trialApproved, false);
    }

    void activate(PocoTmsConfig card, boolean trialApproved, boolean requireTrial) throws Exception {
        if (journal.pending() != null) throw new IllegalStateException("Restore the previous session first.");
        PocoTmsConfig before = read("Before activation");
        if (requireTrial || !before.isStockIdle()) {
            log.accept("TMS baseline · selected UID " + (before.uid().equals(card.uid()) ? "matches" : "differs"));
            PocoTmsConfig repeat = repeatBaseline(before);
            if (!before.equals(repeat) || (!before.isStockIdle() && !isObservedProfile(before))) {
                throw new UnrecognizedBaseline();
            }
            if (before.equals(card)) {
                throw new IllegalStateException("The selected UID already matches the initial TMS profile. Choose a different card.");
            }
            if (!trialApproved) throw new TrialConsentRequired();
            log.accept(before.isStockIdle() ? "TMS baseline · idle profile trial"
                    : "TMS baseline · observed THN31-03 profile trial");
        }
        journal.save(new Original(firmware, before, card, false));
        try {
            boolean accepted = controller.enable(card);
            log.accept("TMS enable · " + accepted);
            if (!accepted) throw new IllegalStateException("TMS did not acknowledge activation.");
            if (!read("After activation").equals(card)) {
                throw new IllegalStateException("Controller readback differs from the selected card.");
            }
        } catch (Exception | LinkageError activation) {
            log.accept("Activation failed · " + message(activation));
            try {
                restore();
            } catch (Exception | LinkageError rollback) {
                log.accept("Recovery failed · " + message(rollback));
                activation.addSuppressed(rollback);
            }
            throw activation;
        }
    }

    void restore() throws Exception {
        Original original = journal.pending();
        if (original == null) return;
        boolean observedOriginal = isObservedProfile(original.config());
        if (!firmware.equals(original.firmware()) || (!original.config().isStockIdle() && !observedOriginal)) {
            throw new IllegalStateException("Original firmware or profile differs. Recovery record retained.");
        }
        PocoTmsConfig current = read("Before Stop");
        if (original.disableAcknowledged() && current.equals(original.config())) {
            journal.clear();
            log.accept("Restored · original controller profile verified after acknowledged Stop");
            return;
        }
        if (observedOriginal && original.disableAcknowledged() && !current.equals(original.requested())) {
            throw new IllegalStateException("TMS already acknowledged Stop. Original readback still differs. Recovery record retained.");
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
