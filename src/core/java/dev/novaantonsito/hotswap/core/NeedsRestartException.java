package dev.novaantonsito.hotswap.core;

/** Thrown while starting a mod that turned out to need something only available at startup. */
public final class NeedsRestartException extends Exception {
    private final Reason reason;

    public NeedsRestartException(Reason reason) {
        super(reason.toString());
        this.reason = reason;
    }

    public Reason reason() { return reason; }
}
